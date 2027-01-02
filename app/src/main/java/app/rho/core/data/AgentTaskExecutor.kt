package app.rho.core.data

import app.rho.core.model.AgentScheduleCalculator
import app.rho.core.model.AgentSettings
import app.rho.core.model.AgentTask
import app.rho.core.model.AgentTaskKind
import app.rho.core.model.AgentTaskRunLog
import app.rho.core.model.AgentTaskRunStatus
import app.rho.core.model.BuiltInToolDefinitions
import app.rho.core.model.BuiltInToolId
import app.rho.core.model.ChatMessage
import app.rho.core.model.ContentBlock
import app.rho.core.model.Conversation
import app.rho.core.model.CoreJson
import app.rho.core.model.MessageRole
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProactiveMessageMeta
import app.rho.core.model.ProviderConfig
import app.rho.core.model.TokenUsage
import app.rho.core.model.ToolCallStatus
import app.rho.core.model.UsageEvent
import app.rho.core.model.bool
import app.rho.core.model.str
import app.rho.core.protocol.cli.CliExecutionEnv
import app.rho.core.protocol.cli.HeadlessBackgroundExecution
import app.rho.core.protocol.llm.LlmStreamEvent
import app.rho.core.protocol.agent.ProbeDryRunResult
import app.rho.core.protocol.tools.QuickJsBridgeContext
import app.rho.core.protocol.tools.QuickJsRunner
import app.rho.core.protocol.agent.RhoAgentPrompt
import app.rho.core.protocol.llm.ToolCallInvocation
import app.rho.core.protocol.llm.ToolLoopExchange
import app.rho.core.protocol.llm.TransientStreamRetryPolicy
import app.rho.core.protocol.cli.VirtualCliToolDefinition
import app.rho.core.protocol.connectors.web.WebCliRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.IOException
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.ZoneId
import java.util.UUID

data class ProactiveNotificationEvent(
    val title: String,
    val body: String,
    val taskId: String? = null,
    val isError: Boolean = false,
)

data class AgentTaskExecutionOutcome(
    val status: AgentTaskRunStatus,
    val summary: String,
    val error: String? = null,
    val isTransientNetworkError: Boolean = false,
    val proactiveMessage: ChatMessage? = null,
    val notification: ProactiveNotificationEvent? = null,
)

/**
 * Two-stage execution engine for `rho agent` background tasks and proactive check-ins:
 * - Stage 1 (Watcher): executes QuickJS probe script with zero LLM tokens via existing Virtual CLI & workspace.
 * - Stage 2 (LLM): runs a bounded, headless (non-interactive) tool loop and appends a proactive message
 *   into `rho agent`'s conversation timeline.
 */
class AgentTaskExecutor(
    private val repository: RhoRepository,
    private val quickJsRunner: QuickJsRunner = QuickJsRunner(),
    private val nowProvider: () -> Long = { System.currentTimeMillis() },
    private val zoneId: () -> ZoneId = { ZoneId.systemDefault() },
) {
    private val executionMutex = Mutex()

    suspend fun dryRunProbe(
        script: String,
        stateJson: String?,
    ): ProbeDryRunResult = withContext(HeadlessBackgroundExecution.ReadOnly) {
        val conv = repository.ensureRhoAgentConversation()
        val enabledTools = conv.enabledTools + BuiltInToolId.WORKSPACE
        val enabledConnectors = conv.enabledConnectors
        val workspaceFs = repository.workspaceFsFor(Conversation.RHO_AGENT_ID)
        val activeWeb = repository.activeWebProvider()
        val httpEnabled = BuiltInToolId.CURL in enabledTools
        val webRuntime = WebCliRuntime(
            webToolClient = repository.webToolClientForAgent(),
            activeProvider = activeWeb,
            defaultUserAgent = repository.settings.value.defaultUserAgent,
            searchEnabled = BuiltInToolId.WEB_SEARCH in enabledTools,
            fetchEnabled = BuiltInToolId.WEB_FETCH in enabledTools,
            imageSearchEnabled = BuiltInToolId.WEB_IMAGE_SEARCH in enabledTools,
            workspaceFs = workspaceFs,
            usageSource = UsageEvent.SOURCE_AGENT_TASK,
            onWebUsageRecorded = { kind, wp, source ->
                repository.recordWebUsage(
                    kind = kind,
                    provider = wp,
                    conversationId = Conversation.RHO_AGENT_ID,
                    conversationTitle = Conversation.RHO_AGENT_TITLE,
                    source = source,
                )
            },
        )
        val bridge = QuickJsBridgeContext(
            cliExecutor = { cmd ->
                repository.cliRouter.execute(
                    rawCommand = cmd,
                    env = CliExecutionEnv(
                        enabledConnectors = enabledConnectors,
                        contextFor = repository::connectorContextFor,
                        workspaceFs = workspaceFs,
                        httpEnabled = httpEnabled,
                        httpConfig = repository.settings.value.curlConfig,
                        defaultUserAgent = repository.settings.value.defaultUserAgent,
                        webRuntime = webRuntime,
                        secretResolver = repository::resolveAgentSecret,
                    ),
                )
            },
            workspaceFs = workspaceFs,
            cliEnabled = true,
        )

        val safeStateLiteral = stateJson?.trim()
            ?.takeIf { it.isNotEmpty() && CoreJson.parseElementOrNull(it) != null }
            ?: "null"
        val nowMs = nowProvider()
        val wrapped = buildString {
            appendLine("const STATE = $safeStateLiteral;")
            appendLine("const NOW_MS = $nowMs;")
            appendLine(script)
        }

        val probeTimeoutSec = repository.agentSettings.value.normalized().probeTimeoutSeconds
        val res = quickJsRunner.execute(
            code = wrapped,
            config = repository.settings.value.quickJsConfig.normalized(),
            requestedTimeoutSeconds = probeTimeoutSec,
            bridge = bridge,
        )
        if (res.isError) {
            return@withContext ProbeDryRunResult(
                ok = false,
                durationMs = res.durationMs,
                externalCalls = res.externalCalls,
                error = res.output.take(1000),
                rawOutput = res.output,
            )
        }
        parseProbeOutput(res.output, res.durationMs, res.externalCalls)
    }

    suspend fun executeTask(
        taskId: String,
        manualTrigger: Boolean = false,
    ): AgentTaskExecutionOutcome = executionMutex.withLock {
        val startedAt = nowProvider()
        val zone = zoneId()
        val task = repository.agentTasks.value.firstOrNull { it.id == taskId }
            ?: return@withLock AgentTaskExecutionOutcome(
                status = AgentTaskRunStatus.ERROR,
                summary = "任务不存在",
                error = "Task $taskId not found",
            )
        if (!manualTrigger && (!task.enabled || (task.nextRunAtMs != null && task.nextRunAtMs > startedAt))) {
            return@withLock AgentTaskExecutionOutcome(
                status = AgentTaskRunStatus.NO_ACTION,
                summary = "任务尚未到期或已由并发调度完成",
            )
        }
        val headlessCtx = HeadlessBackgroundExecution(allowedScopes = task.allowedBackgroundScopes)
        withContext(headlessCtx) {
            // Offline missed-window guard: skip stale timed schedules missed by > 4h and advance cleanly.
            if (!manualTrigger &&
                AgentScheduleCalculator.isMissedScheduleExpired(task.schedule, task.nextRunAtMs, startedAt)
            ) {
                val isOneShot = task.kind == AgentTaskKind.ONE_SHOT ||
                    task.schedule is app.rho.core.model.AgentTaskSchedule.Once
                val nextRun = if (isOneShot) null else {
                    AgentScheduleCalculator.computeNextRunAfterCompletion(task.schedule, startedAt, zone)
                }
                repository.upsertAgentTask(
                    task.copy(
                        enabled = if (isOneShot) false else task.enabled,
                        pausedReason = if (isOneShot) "离线错过触发时间已自动跳过" else task.pausedReason,
                        nextRunAtMs = nextRun,
                        lastStatus = AgentTaskRunStatus.SKIPPED_OFFLINE_EXPIRED,
                        lastSummary = "因设备离线错过原定时段过久，已跳过并推进至下个周期",
                        updatedAt = startedAt,
                    )
                )
                repository.appendAgentTaskRunLog(
                    AgentTaskRunLog(
                        taskId = task.id,
                        taskName = task.name,
                        startedAtMs = startedAt,
                        durationMs = 1L,
                        status = AgentTaskRunStatus.SKIPPED_OFFLINE_EXPIRED,
                        summary = "离线超时跳过，已顺延下个周期",
                    )
                )
                return@withContext AgentTaskExecutionOutcome(
                    status = AgentTaskRunStatus.SKIPPED_OFFLINE_EXPIRED,
                    summary = "离线超时跳过，已推进至下个周期",
                )
            }

            var workingTask = task
            var probePayload: String? = null

            // Stage 1: Zero-LLM probe script (runs whenever configured, orthogonal to task kind)
            val script = task.probeScript?.trim().orEmpty()
            if (task.kind == AgentTaskKind.WATCHER && script.isEmpty()) {
                return@withContext recordTaskFailure(task, startedAt, zone, "监控任务缺少探测脚本")
            }
            if (script.isNotEmpty()) {
                val probe = dryRunProbe(script, task.stateJson)
                if (!probe.ok) {
                    val transient = looksLikeNetworkFailure(probe.error)
                    return@withContext recordTaskFailure(task, startedAt, zone, probe.error ?: "探测脚本执行失败", isTransientNetwork = transient)
                }
                val nextState = probe.nextStateJson ?: task.stateJson
                if (!probe.triggered) {
                    val finishedAt = nowProvider()
                    val isOneShot = task.kind == AgentTaskKind.ONE_SHOT ||
                        task.schedule is app.rho.core.model.AgentTaskSchedule.Once
                    val nextRun = if (isOneShot) null else {
                        AgentScheduleCalculator.computeNextRunAfterCompletion(task.schedule, finishedAt, zone)
                    }
                    repository.upsertAgentTask(
                        task.copy(
                            enabled = if (isOneShot) false else task.enabled,
                            stateJson = nextState,
                            consecutiveFailures = 0,
                            lastCheckedAtMs = finishedAt,
                            nextRunAtMs = nextRun,
                            lastStatus = AgentTaskRunStatus.OK_NO_CHANGE,
                            lastSummary = "检查完成，无更新（${probe.durationMs}ms）",
                            lastError = null,
                            updatedAt = finishedAt,
                        )
                    )
                    repository.appendAgentTaskRunLog(
                        AgentTaskRunLog(
                            taskId = task.id,
                            taskName = task.name,
                            startedAtMs = startedAt,
                            durationMs = (finishedAt - startedAt).coerceAtLeast(1L),
                            status = AgentTaskRunStatus.OK_NO_CHANGE,
                            summary = "无更新（0 token）",
                        )
                    )
                    return@withContext AgentTaskExecutionOutcome(
                        status = AgentTaskRunStatus.OK_NO_CHANGE,
                        summary = "检查完成，无更新",
                    )
                }
                workingTask = task.copy(stateJson = nextState)
                probePayload = probe.payload
            }

            // Stage 2: Wake LLM to summarize / act and send proactive message
            val modelPair = repository.resolveAgentBackgroundModel()
                ?: return@withContext recordTaskFailure(workingTask, startedAt, zone, "未配置可用的提供商或模型")

            val userPrompt = RhoAgentPrompt.buildTaskExecutionUserPrompt(
                task = workingTask,
                probePayload = probePayload,
                nowMs = startedAt,
                zoneId = zone,
            )

            val loopResult = runHeadlessAgentLoop(
                provider = modelPair.first,
                model = modelPair.second,
                triggerPrompt = userPrompt,
                proactiveMeta = ProactiveMessageMeta(
                    kind = workingTask.kind.cliName,
                    taskId = workingTask.id,
                    label = "${workingTask.kind.label} · ${workingTask.name}",
                ),
            )

            loopResult.fold(
                onSuccess = { loopOutcome ->
                    if (loopOutcome.hitToolRoundLimit) {
                        val limitErr = "已达到后台任务最大工具调用轮次上限（${loopOutcome.maxToolRounds} 轮），任务未完成"
                        val failureOutcome = recordTaskFailure(workingTask, startedAt, zone, limitErr)
                        val notif = failureOutcome.notification ?: ProactiveNotificationEvent(
                            title = "rho agent · ${workingTask.name} 未完成",
                            body = limitErr,
                            taskId = workingTask.id,
                            isError = true,
                        )
                        failureOutcome.copy(
                            proactiveMessage = loopOutcome.message,
                            notification = notif,
                        )
                    } else {
                        val replyMsg = loopOutcome.message
                        val finishedAt = nowProvider()
                        val isOneShot = workingTask.kind == AgentTaskKind.ONE_SHOT ||
                            workingTask.schedule is app.rho.core.model.AgentTaskSchedule.Once
                        val nextRun = if (isOneShot) {
                            null
                        } else {
                            AgentScheduleCalculator.computeNextRunAfterCompletion(workingTask.schedule, finishedAt, zone)
                        }
                        val preview = replyMsg?.finalReplyText.orEmpty().replace(Regex("\\s+"), " ").trim().take(120)
                        repository.upsertAgentTask(
                            workingTask.copy(
                                enabled = if (isOneShot) false else workingTask.enabled,
                                pausedReason = if (isOneShot) "一次性任务已完成" else null,
                                consecutiveFailures = 0,
                                lastCheckedAtMs = finishedAt,
                                lastTriggeredAtMs = finishedAt,
                                nextRunAtMs = nextRun,
                                lastStatus = AgentTaskRunStatus.TRIGGERED,
                                lastSummary = preview.ifEmpty { "已发送主动提醒" },
                                lastError = null,
                                updatedAt = finishedAt,
                            )
                        )
                        repository.appendAgentTaskRunLog(
                            AgentTaskRunLog(
                                taskId = workingTask.id,
                                taskName = workingTask.name,
                                startedAtMs = startedAt,
                                durationMs = (finishedAt - startedAt).coerceAtLeast(1L),
                                status = AgentTaskRunStatus.TRIGGERED,
                                summary = preview.ifEmpty { "已发送主动提醒" },
                            )
                        )
                        val notification = ProactiveNotificationEvent(
                            title = "rho agent · ${workingTask.name}",
                            body = preview.ifEmpty { "有一条新的定时提醒，点击查看" },
                            taskId = workingTask.id,
                        )
                        AgentTaskExecutionOutcome(
                            status = AgentTaskRunStatus.TRIGGERED,
                            summary = preview.ifEmpty { "已发送主动提醒" },
                            proactiveMessage = replyMsg,
                            notification = notification,
                        )
                    }
                },
                onFailure = { err ->
                    val transient = err is IOException || looksLikeNetworkFailure(err.message)
                    recordTaskFailure(workingTask, startedAt, zone, err.message ?: "后台任务执行失败", isTransientNetwork = transient)
                },
            )
        }
    }

    suspend fun executeCheckIn(
        manualTrigger: Boolean = false,
    ): AgentTaskExecutionOutcome = executionMutex.withLock {
        withContext(HeadlessBackgroundExecution.ReadOnly) {
            val startedAt = nowProvider()
            val zone = zoneId()
            val settings = repository.agentSettings.value.normalized()
            if (!manualTrigger && (!settings.checkInEnabled || !AgentScheduleCalculator.isCheckInDue(settings, startedAt, zone))) {
                return@withContext AgentTaskExecutionOutcome(
                    status = AgentTaskRunStatus.NO_ACTION,
                    summary = if (!settings.checkInEnabled) "主动巡检已关闭" else "巡检尚未到期或已由并发调度完成",
                )
            }
            val modelPair = repository.resolveAgentBackgroundModel()
                ?: return@withContext AgentTaskExecutionOutcome(
                    status = AgentTaskRunStatus.ERROR,
                    summary = "未配置可用模型",
                    error = "未配置可用的提供商或模型",
                )

            val conv = repository.ensureRhoAgentConversation()
            val recentSummary = buildRecentContextExcerpt(conv)
            val prompt = RhoAgentPrompt.buildCheckInUserPrompt(
                nowMs = startedAt,
                zoneId = zone,
                recentContextSummary = recentSummary,
            )

            val loopResult = runHeadlessAgentLoop(
                provider = modelPair.first,
                model = modelPair.second,
                triggerPrompt = prompt,
                proactiveMeta = ProactiveMessageMeta(
                    kind = "checkin",
                    taskId = null,
                    label = "主动跟进",
                ),
                suppressIfNoAction = true,
            )

            val finishedAt = nowProvider()
            repository.updateAgentSettings { it.copy(lastCheckInAtMs = finishedAt) }

            loopResult.fold(
                onSuccess = { loopOutcome ->
                    if (loopOutcome.hitToolRoundLimit) {
                        val limitErr = "主动巡检达到最大工具调用轮次上限（${loopOutcome.maxToolRounds} 轮）"
                        repository.appendAgentTaskRunLog(
                            AgentTaskRunLog(
                                taskId = CHECK_IN_LOG_TASK_ID,
                                taskName = "主动关怀巡检",
                                startedAtMs = startedAt,
                                durationMs = (finishedAt - startedAt).coerceAtLeast(1L),
                                status = AgentTaskRunStatus.ERROR,
                                error = limitErr,
                            )
                        )
                        AgentTaskExecutionOutcome(
                            status = AgentTaskRunStatus.ERROR,
                            summary = limitErr,
                            error = limitErr,
                            proactiveMessage = loopOutcome.message,
                        )
                    } else if (loopOutcome.message == null) {
                        repository.appendAgentTaskRunLog(
                            AgentTaskRunLog(
                                taskId = CHECK_IN_LOG_TASK_ID,
                                taskName = "主动关怀巡检",
                                startedAtMs = startedAt,
                                durationMs = (finishedAt - startedAt).coerceAtLeast(1L),
                                status = AgentTaskRunStatus.NO_ACTION,
                                summary = "暂无需要主动打扰的事项",
                            )
                        )
                        AgentTaskExecutionOutcome(
                            status = AgentTaskRunStatus.NO_ACTION,
                            summary = "巡检完成：暂无需要打扰的事项",
                        )
                    } else {
                        val replyMsg = loopOutcome.message
                        val preview = replyMsg.finalReplyText.replace(Regex("\\s+"), " ").trim().take(120)
                        repository.appendAgentTaskRunLog(
                            AgentTaskRunLog(
                                taskId = CHECK_IN_LOG_TASK_ID,
                                taskName = "主动关怀巡检",
                                startedAtMs = startedAt,
                                durationMs = (finishedAt - startedAt).coerceAtLeast(1L),
                                status = AgentTaskRunStatus.TRIGGERED,
                                summary = preview,
                            )
                        )
                        AgentTaskExecutionOutcome(
                            status = AgentTaskRunStatus.TRIGGERED,
                            summary = preview,
                            proactiveMessage = replyMsg,
                            notification = ProactiveNotificationEvent(
                                title = Conversation.RHO_AGENT_TITLE,
                                body = preview.ifEmpty { "rho agent 发来一条新消息" },
                            ),
                        )
                    }
                },
                onFailure = { err ->
                    repository.appendAgentTaskRunLog(
                        AgentTaskRunLog(
                            taskId = CHECK_IN_LOG_TASK_ID,
                            taskName = "主动关怀巡检",
                            startedAtMs = startedAt,
                            durationMs = (finishedAt - startedAt).coerceAtLeast(1L),
                            status = AgentTaskRunStatus.ERROR,
                            error = err.message ?: "巡检失败",
                        )
                    )
                    AgentTaskExecutionOutcome(
                        status = AgentTaskRunStatus.ERROR,
                        summary = "巡检失败：${err.message}",
                        error = err.message,
                    )
                },
            )
        }
    }

    /** Executes all due enabled tasks and check-in (if due), returning emitted notifications and whether retry is advised. */
    suspend fun runDueWork(): Pair<List<ProactiveNotificationEvent>, Boolean> {
        val now = nowProvider()
        val zone = zoneId()
        val dueTaskIds = repository.agentTasks.value
            .filter { it.enabled && (it.nextRunAtMs == null || it.nextRunAtMs <= now) }
            .sortedBy { it.nextRunAtMs ?: 0L }
            .map { it.id }

        val notifications = mutableListOf<ProactiveNotificationEvent>()
        var shouldRetry = false
        for (id in dueTaskIds) {
            val outcome = executeTask(id, manualTrigger = false)
            outcome.notification?.let(notifications::add)
            if (outcome.isTransientNetworkError) shouldRetry = true
        }

        val settings = repository.agentSettings.value.normalized()
        if (AgentScheduleCalculator.isCheckInDue(settings, now, zone)) {
            val checkInOutcome = executeCheckIn(manualTrigger = false)
            checkInOutcome.notification?.let(notifications::add)
            if (checkInOutcome.isTransientNetworkError) shouldRetry = true
        }
        return notifications to shouldRetry
    }

    private fun recordTaskFailure(
        task: AgentTask,
        startedAt: Long,
        zone: ZoneId,
        errorMessage: String,
        isTransientNetwork: Boolean = false,
    ): AgentTaskExecutionOutcome {
        val finishedAt = nowProvider()
        // Transient offline/network failures must not trip auto-pause; WorkManager retries once network returns.
        val effectiveMaxFailures = if (task.maxFailuresBeforePause != AgentTask.DEFAULT_MAX_FAILURES) {
            task.maxFailuresBeforePause
        } else {
            repository.agentSettings.value.normalized().maxFailuresBeforePause
        }
        val failures = if (isTransientNetwork) task.consecutiveFailures else task.consecutiveFailures + 1
        val autoPaused = !isTransientNetwork && failures >= effectiveMaxFailures
        val nextRun = when {
            autoPaused -> null
            isTransientNetwork -> task.nextRunAtMs ?: finishedAt
            else -> {
                val backoffMs = (failures * 15L).coerceAtMost(60L) * 60_000L
                maxOf(
                    finishedAt + backoffMs,
                    AgentScheduleCalculator.computeNextRunAfterCompletion(task.schedule, finishedAt, zone) ?: (finishedAt + backoffMs),
                )
            }
        }
        repository.upsertAgentTask(
            task.copy(
                enabled = !autoPaused && task.enabled,
                pausedReason = if (autoPaused) "连续失败 $failures 次已自动暂停" else task.pausedReason,
                consecutiveFailures = failures,
                lastCheckedAtMs = finishedAt,
                nextRunAtMs = nextRun,
                lastStatus = AgentTaskRunStatus.ERROR,
                lastError = if (isTransientNetwork) "网络暂不可用，恢复联网后将自动重试" else errorMessage.take(400),
                updatedAt = finishedAt,
            )
        )
        repository.appendAgentTaskRunLog(
            AgentTaskRunLog(
                taskId = task.id,
                taskName = task.name,
                startedAtMs = startedAt,
                durationMs = (finishedAt - startedAt).coerceAtLeast(1L),
                status = AgentTaskRunStatus.ERROR,
                error = errorMessage.take(400),
            )
        )
        val notification = if (autoPaused) {
            ProactiveNotificationEvent(
                title = "rho agent · 任务已自动暂停",
                body = "「${task.name}」连续失败 $failures 次：${errorMessage.take(80)}",
                taskId = task.id,
                isError = true,
            )
        } else {
            null
        }
        return AgentTaskExecutionOutcome(
            status = AgentTaskRunStatus.ERROR,
            summary = if (isTransientNetwork) "网络不可用，待联网重试" else "执行失败：$errorMessage",
            error = errorMessage,
            isTransientNetworkError = isTransientNetwork,
            notification = notification,
        )
    }

    private data class HeadlessLoopOutcome(
        val message: ChatMessage?,
        val hitToolRoundLimit: Boolean = false,
        val maxToolRounds: Int = 0,
    )

    private suspend fun runHeadlessAgentLoop(
        provider: ProviderConfig,
        model: ModelConfig,
        triggerPrompt: String,
        proactiveMeta: ProactiveMessageMeta,
        suppressIfNoAction: Boolean = false,
    ): Result<HeadlessLoopOutcome> = runCatching {
        val agentCfg = repository.agentSettings.value.normalized()
        withContext(Dispatchers.IO) {
            withTimeout(agentCfg.taskTimeoutSeconds * 1_000L) {
            val conv = repository.ensureRhoAgentConversation()
            val activeWeb = repository.activeWebProvider()
            val supportsTools = repository.effectiveSupportsTools(provider, model)
            val enabledTools = if (supportsTools) (conv.enabledTools + BuiltInToolId.WORKSPACE) else emptySet()
            val enabledConnectors = if (supportsTools) conv.enabledConnectors else emptySet()
            val workspaceEnabled = supportsTools && BuiltInToolId.WORKSPACE in enabledTools
            val httpEnabled = supportsTools && BuiltInToolId.CURL in enabledTools
            val webEnabled = supportsTools && activeWeb != null && activeWeb.isConfigured && (
                (BuiltInToolId.WEB_SEARCH in enabledTools && activeWeb.supportsSearch) ||
                    (BuiltInToolId.WEB_FETCH in enabledTools && activeWeb.supportsFetch) ||
                    (BuiltInToolId.WEB_IMAGE_SEARCH in enabledTools && activeWeb.supportsImageSearch)
                )
            val readImageEnabled = supportsTools && model.capabilities.supportsVision && BuiltInToolId.READ_IMAGE in enabledTools

            val tools = if (supportsTools) {
                buildList {
                    addAll(
                        BuiltInToolDefinitions.forEnabledTools(
                            enabledTools = enabledTools,
                            activeProvider = activeWeb,
                            quickJsConfig = repository.settings.value.quickJsConfig,
                            curlConfig = repository.settings.value.curlConfig,
                            enabledConnectors = enabledConnectors,
                            supportsVision = model.capabilities.supportsVision,
                        )
                    )
                    if (workspaceEnabled || httpEnabled || webEnabled || enabledConnectors.isNotEmpty()) {
                        add(
                            VirtualCliToolDefinition.runCommand(
                                workspaceEnabled = workspaceEnabled,
                                httpEnabled = httpEnabled,
                                webEnabled = webEnabled,
                                enabledConnectors = enabledConnectors,
                            )
                        )
                    }
                }
            } else {
                emptyList()
            }

            val systemPrompt = repository.composeEffectiveSystemPrompt(
                conversationSystemPrompt = conv.systemPrompt,
                enabledTools = enabledTools,
                enabledConnectors = enabledConnectors,
                includeToolsPrompts = supportsTools,
                isRhoAgent = true,
            )

            val requestMessages = listOf(ChatMessage.user(triggerPrompt))
            val blocks = mutableListOf<ContentBlock>()
            val toolExchanges = mutableListOf<ToolLoopExchange>()
            var totalUsage: TokenUsage? = null
            val allowedToolNames = tools.map { it.name }.toSet()
            val startMs = nowProvider()
            var finishedNaturally = false

            for (round in 0 until agentCfg.maxTaskToolRounds) {
                val roundText = StringBuilder()
                val roundReasoning = StringBuilder()
                val toolOrder = mutableListOf<String>()
                val toolNames = mutableMapOf<String, String>()
                val toolArgs = mutableMapOf<String, StringBuilder>()
                var roundError: String? = null
                var roundUsage: TokenUsage? = null

                TransientStreamRetryPolicy.streamWithRetry {
                    repository.streamReply(
                        conversation = conv,
                        provider = provider,
                        model = model,
                        messages = requestMessages,
                        options = StreamReplyOptions(
                            tools = tools,
                            toolExchanges = toolExchanges.toList(),
                            systemPromptOverride = systemPrompt,
                            forceStateless = true,
                            workspaceEnabled = workspaceEnabled,
                            readImageEnabled = readImageEnabled,
                        ),
                    )
                }.collect { event ->
                    when (event) {
                        is LlmStreamEvent.TextDelta -> roundText.append(event.text)
                        is LlmStreamEvent.ReasoningDelta -> roundReasoning.append(event.text)
                        is LlmStreamEvent.ToolCallDelta -> {
                            val id = event.id
                            if (id !in toolNames) {
                                toolOrder.add(id)
                                toolNames[id] = event.name.orEmpty()
                                toolArgs[id] = StringBuilder()
                            } else if (!event.name.isNullOrBlank()) {
                                toolNames[id] = event.name
                            }
                            toolArgs[id]?.append(event.argumentsDelta)
                        }
                        is LlmStreamEvent.UsageReported -> {
                            roundUsage = event.usage
                        }
                        is LlmStreamEvent.Error -> {
                            roundError = event.message
                        }
                        else -> Unit
                    }
                }

                roundUsage?.let {
                    totalUsage = TokenUsage.merge(totalUsage, it)
                    repository.recordLlmUsage(
                        conversationId = Conversation.RHO_AGENT_ID,
                        conversationTitle = Conversation.RHO_AGENT_TITLE,
                        provider = provider,
                        model = model,
                        usage = it,
                        source = UsageEvent.SOURCE_AGENT_TASK,
                    )
                }

                if (roundError != null && roundText.isEmpty() && toolOrder.isEmpty()) {
                    error(roundError)
                }

                if (roundReasoning.isNotEmpty()) {
                    blocks.add(ContentBlock.ThinkingBlock(text = roundReasoning.toString(), isStreaming = false))
                }
                if (roundText.isNotEmpty()) {
                    blocks.add(ContentBlock.TextBlock(text = roundText.toString()))
                }

                if (toolOrder.isEmpty()) {
                    finishedNaturally = true
                    break
                }

                val invocations = toolOrder.map { callId ->
                    ToolCallInvocation(
                        id = callId,
                        name = toolNames[callId].orEmpty(),
                        arguments = toolArgs[callId]?.toString().orEmpty(),
                    )
                }

                val executed = coroutineScope {
                    invocations.map { inv ->
                        async {
                            val t0 = nowProvider()
                            val res = if (inv.name !in allowedToolNames) {
                                ExecutedToolResult(
                                    protocolResult = app.rho.core.protocol.llm.ToolCallExecutionResult(
                                        callId = inv.id,
                                        name = inv.name,
                                        output = "ERR [PERMISSION_DENIED]: Tool \"${inv.name}\" is not enabled.",
                                    ),
                                    isError = true,
                                    displayResult = "工具未启用：${inv.name}",
                                )
                            } else {
                                repository.executeBuiltInTool(
                                    invocation = inv,
                                    enabledTools = enabledTools,
                                    enabledConnectors = enabledConnectors,
                                    conversationId = Conversation.RHO_AGENT_ID,
                                    conversationTitle = Conversation.RHO_AGENT_TITLE,
                                )
                            }
                            val elapsed = (nowProvider() - t0).coerceAtLeast(1L)
                            Triple(inv, res, elapsed)
                        }
                    }.awaitAll()
                }

                for ((inv, res, elapsed) in executed) {
                    blocks.add(
                        ContentBlock.ToolCallBlock(
                            id = inv.id,
                            name = inv.name,
                            arguments = inv.arguments,
                            result = res.displayResult,
                            protocolOutput = res.protocolResult.output,
                            images = res.persistedImages,
                            durationMs = elapsed,
                            status = if (res.isError) ToolCallStatus.ERROR else ToolCallStatus.DONE,
                        )
                    )
                }

                toolExchanges.add(
                    ToolLoopExchange(
                        assistantText = roundText.toString(),
                        reasoningContent = roundReasoning.toString().takeIf { it.isNotEmpty() },
                        calls = invocations,
                        results = executed.map { it.second.protocolResult },
                    )
                )
            }

            val hitToolRoundLimit = !finishedNaturally
            if (hitToolRoundLimit) {
                val limitErr = "已达到后台任务最大工具调用轮次上限（${agentCfg.maxTaskToolRounds} 轮），任务未完成"
                val latestConv = repository.ensureRhoAgentConversation()
                val parentId = latestConv.activeMessages().lastOrNull()?.id
                val now = nowProvider()
                val message = ChatMessage(
                    id = UUID.randomUUID().toString(),
                    parentId = parentId,
                    role = MessageRole.ASSISTANT,
                    blocks = blocks.toList(),
                    providerId = provider.id,
                    modelId = model.id,
                    proactiveMeta = proactiveMeta,
                    usage = totalUsage,
                    durationMs = (now - startMs).coerceAtLeast(1L),
                    errorMessage = limitErr,
                    createdAt = now,
                )
                repository.appendProactiveAgentMessage(message)
                return@withTimeout HeadlessLoopOutcome(
                    message = message,
                    hitToolRoundLimit = true,
                    maxToolRounds = agentCfg.maxTaskToolRounds,
                )
            }

            val finalText = blocks.filterIsInstance<ContentBlock.TextBlock>()
                .lastOrNull { it.text.isNotBlank() }
                ?.text
                ?.trim()
                .orEmpty()

            if (finalText.isEmpty()) {
                error("模型未返回有效内容")
            }

            if (suppressIfNoAction && isNoActionReply(finalText)) {
                return@withTimeout HeadlessLoopOutcome(message = null)
            }

            val latestConv = repository.ensureRhoAgentConversation()
            val parentId = latestConv.activeMessages().lastOrNull()?.id
            val now = nowProvider()
            val message = ChatMessage(
                id = UUID.randomUUID().toString(),
                parentId = parentId,
                role = MessageRole.ASSISTANT,
                blocks = blocks.toList(),
                providerId = provider.id,
                modelId = model.id,
                proactiveMeta = proactiveMeta,
                usage = totalUsage,
                durationMs = (now - startMs).coerceAtLeast(1L),
                createdAt = now,
            )
            repository.appendProactiveAgentMessage(message)
            HeadlessLoopOutcome(message = message)
        }
        }
    }

    private fun buildRecentContextExcerpt(conv: Conversation): String {
        val active = Conversation.contextMessagesForRequest(conv.activeMessages())
        val recent = active.takeLast(6)
        if (recent.isEmpty()) return ""
        return buildString {
            for (msg in recent) {
                val role = when (msg.role) {
                    MessageRole.USER -> "User"
                    MessageRole.ASSISTANT -> msg.proactiveMeta?.let { "Assistant (${it.label})" } ?: "Assistant"
                    MessageRole.SYSTEM -> "Summary"
                }
                val text = (if (msg.role == MessageRole.ASSISTANT) msg.finalReplyText else msg.plainText)
                    .trim()
                    .take(400)
                if (text.isNotEmpty()) appendLine("[$role]: $text")
            }
        }.trimEnd()
    }

    companion object {
        const val CHECK_IN_LOG_TASK_ID: String = "__checkin__"

        internal fun looksLikeNetworkFailure(message: String?): Boolean {
            if (message.isNullOrBlank()) return false
            val lower = message.lowercase()
            return "unable to resolve host" in lower ||
                "unknownhost" in lower ||
                "failed to connect" in lower ||
                "network is unreachable" in lower ||
                "no route to host" in lower ||
                "connection reset" in lower ||
                "sockettimeout" in lower ||
                "网络请求失败" in lower
        }

        internal fun isNoActionReply(raw: String): Boolean {
            val cleaned = raw.trim().trim('`', '"', '\'', '.', '!', '。', '！')
            return cleaned.equals(RhoAgentPrompt.NO_ACTION_SENTINEL, ignoreCase = true)
        }

        internal fun parseProbeOutput(
            rawOutput: String,
            durationMs: Long,
            externalCalls: Int,
        ): ProbeDryRunResult {
            val trimmed = rawOutput.trim()
            val jsonCandidate = extractTrailingJsonObject(trimmed)
            val obj = jsonCandidate?.let { CoreJson.parseObjectOrNull(it) }
                ?: return ProbeDryRunResult(
                    ok = false,
                    durationMs = durationMs,
                    externalCalls = externalCalls,
                    error = "Probe script must return a JSON object `{ triggered: boolean, payload?, state? }`. Got: ${trimmed.take(240)}",
                    rawOutput = rawOutput,
                )
            val triggered = obj.bool("triggered")
                ?: return ProbeDryRunResult(
                    ok = false,
                    durationMs = durationMs,
                    externalCalls = externalCalls,
                    error = "Probe result is missing boolean `triggered` field.",
                    rawOutput = rawOutput,
                )
            val payload = when (val p = obj["payload"]) {
                null, is JsonNull -> null
                is JsonPrimitive -> p.content
                else -> p.toString()
            }
            val nextStateJson = when (val s = obj["state"]) {
                null, is JsonNull -> null
                else -> s.toString()
            }
            return ProbeDryRunResult(
                ok = true,
                triggered = triggered,
                payload = payload,
                nextStateJson = nextStateJson,
                durationMs = durationMs,
                externalCalls = externalCalls,
                rawOutput = rawOutput,
            )
        }

        private fun extractTrailingJsonObject(raw: String): String? {
            if (raw.startsWith("{") && raw.endsWith("}")) return raw
            // When console.log precedes return value, QuickJsRunner separates them by "\n\n".
            val lastSection = raw.substringAfterLast("\n\n").trim()
            if (lastSection.startsWith("{") && lastSection.endsWith("}")) return lastSection
            val firstBrace = raw.indexOf('{')
            val lastBrace = raw.lastIndexOf('}')
            if (firstBrace >= 0 && lastBrace > firstBrace) {
                return raw.substring(firstBrace, lastBrace + 1)
            }
            return null
        }
    }
}
