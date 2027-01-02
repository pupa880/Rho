package app.rho.core.data

import app.rho.core.model.AgentScheduleCalculator
import app.rho.core.model.AgentTask
import app.rho.core.model.AgentTaskKind
import app.rho.core.model.AgentTaskRunLog
import app.rho.core.model.AgentTaskRunStatus
import app.rho.core.model.AgentTaskSchedule
import app.rho.core.model.ChatMessage
import app.rho.core.model.Conversation
import app.rho.core.model.MessageRole
import app.rho.core.model.ProactiveMessageMeta
import app.rho.core.protocol.agent.ProbeDryRunResult
import app.rho.core.protocol.agent.RhoAgentPrompt
import app.rho.core.protocol.cli.HeadlessBackgroundExecution
import app.rho.core.protocol.tools.QuickJsRunner
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.ZoneId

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
    private val probeRunner = AgentProbeRunner(
        repository = repository,
        quickJsRunner = quickJsRunner,
        nowProvider = nowProvider,
    )
    private val headlessLoopRunner = AgentHeadlessLoopRunner(
        repository = repository,
        nowProvider = nowProvider,
    )

    suspend fun dryRunProbe(
        script: String,
        stateJson: String?,
    ): ProbeDryRunResult = probeRunner.dryRunProbe(script = script, stateJson = stateJson)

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
                    task.schedule is AgentTaskSchedule.Once
                val nextRun = if (isOneShot) null else {
                    AgentScheduleCalculator.computeNextRunAfterCompletion(task.schedule, startedAt, zone)
                }
                repository.agentStore.upsertAgentTask(
                    task.copy(
                        enabled = if (isOneShot) false else task.enabled,
                        pausedReason = if (isOneShot) "离线错过触发时间已自动跳过" else task.pausedReason,
                        nextRunAtMs = nextRun,
                        lastStatus = AgentTaskRunStatus.SKIPPED_OFFLINE_EXPIRED,
                        lastSummary = "因设备离线错过原定时段过久，已跳过并推进至下个周期",
                        updatedAt = startedAt,
                    )
                )
                repository.agentStore.appendAgentTaskRunLog(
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
                        task.schedule is AgentTaskSchedule.Once
                    val nextRun = if (isOneShot) null else {
                        AgentScheduleCalculator.computeNextRunAfterCompletion(task.schedule, finishedAt, zone)
                    }
                    repository.agentStore.upsertAgentTask(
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
                    repository.agentStore.appendAgentTaskRunLog(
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
            val modelPair = repository.agentStore.resolveAgentBackgroundModel()
                ?: return@withContext recordTaskFailure(workingTask, startedAt, zone, "未配置可用的提供商或模型")

            val userPrompt = RhoAgentPrompt.buildTaskExecutionUserPrompt(
                task = workingTask,
                probePayload = probePayload,
                nowMs = startedAt,
                zoneId = zone,
            )

            val loopResult = headlessLoopRunner.runHeadlessAgentLoop(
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
                            workingTask.schedule is AgentTaskSchedule.Once
                        val nextRun = if (isOneShot) {
                            null
                        } else {
                            AgentScheduleCalculator.computeNextRunAfterCompletion(workingTask.schedule, finishedAt, zone)
                        }
                        val preview = replyMsg?.finalReplyText.orEmpty().replace(Regex("\\s+"), " ").trim().take(120)
                        repository.agentStore.upsertAgentTask(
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
                        repository.agentStore.appendAgentTaskRunLog(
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
            val modelPair = repository.agentStore.resolveAgentBackgroundModel()
                ?: return@withContext AgentTaskExecutionOutcome(
                    status = AgentTaskRunStatus.ERROR,
                    summary = "未配置可用模型",
                    error = "未配置可用的提供商或模型",
                )

            val conv = repository.agentStore.ensureRhoAgentConversation()
            val recentSummary = buildRecentContextExcerpt(conv)
            val prompt = RhoAgentPrompt.buildCheckInUserPrompt(
                nowMs = startedAt,
                zoneId = zone,
                recentContextSummary = recentSummary,
            )

            val loopResult = headlessLoopRunner.runHeadlessAgentLoop(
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
            repository.agentStore.updateAgentSettings { it.copy(lastCheckInAtMs = finishedAt) }

            loopResult.fold(
                onSuccess = { loopOutcome ->
                    if (loopOutcome.hitToolRoundLimit) {
                        val limitErr = "主动巡检达到最大工具调用轮次上限（${loopOutcome.maxToolRounds} 轮）"
                        repository.agentStore.appendAgentTaskRunLog(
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
                        repository.agentStore.appendAgentTaskRunLog(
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
                        repository.agentStore.appendAgentTaskRunLog(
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
                    repository.agentStore.appendAgentTaskRunLog(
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
        repository.agentStore.upsertAgentTask(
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
        repository.agentStore.appendAgentTaskRunLog(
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

        internal fun looksLikeNetworkFailure(message: String?): Boolean =
            AgentHeadlessLoopRunner.looksLikeNetworkFailure(message)

        internal fun isNoActionReply(raw: String): Boolean =
            AgentHeadlessLoopRunner.isNoActionReply(raw)

        internal fun parseProbeOutput(
            rawOutput: String,
            durationMs: Long,
            externalCalls: Int,
        ): ProbeDryRunResult = AgentProbeRunner.parseProbeOutput(
            rawOutput = rawOutput,
            durationMs = durationMs,
            externalCalls = externalCalls,
        )
    }
}
