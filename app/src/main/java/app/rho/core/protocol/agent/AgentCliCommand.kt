package app.rho.core.protocol.agent

import app.rho.core.model.AgentBackgroundScope
import app.rho.core.model.AgentScheduleCalculator
import app.rho.core.model.AgentSettings
import app.rho.core.model.AgentTask
import app.rho.core.model.AgentTaskKind
import app.rho.core.model.AgentTaskSchedule
import app.rho.core.model.CoreJson
import app.rho.shell.core.CliErrorCode as ShellErrorCode
import app.rho.shell.core.CommandAttachment
import app.rho.shell.core.CommandCategory
import app.rho.shell.core.CommandResult
import app.rho.shell.core.CommandSpec
import app.rho.shell.core.commandSpec
import kotlin.coroutines.coroutineContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import app.rho.core.protocol.cli.CliErrorCode
import app.rho.core.protocol.cli.CliResult
import app.rho.core.protocol.cli.ParsedCliArgs
import app.rho.core.protocol.cli.VirtualCliRouter
import app.rho.core.protocol.cli.isCliHelpInvocation
import app.rho.core.protocol.tools.ActiveQuickJsExecution
import app.rho.core.protocol.workspace.WorkspaceFs

data class ProbeDryRunResult(
    val ok: Boolean,
    val triggered: Boolean = false,
    val payload: String? = null,
    val nextStateJson: String? = null,
    val durationMs: Long = 0L,
    val externalCalls: Int = 0,
    val error: String? = null,
    val rawOutput: String = "",
)

/**
 * Runtime contract injected into [VirtualCliRouter] exclusively for `rho agent` conversations
 * to manage scheduled/watcher tasks and inspect check-in configuration.
 */
interface AgentCliRuntime {
    fun listTasks(): List<AgentTask>
    fun getTask(id: String): AgentTask?
    fun createTask(task: AgentTask): AgentTask
    fun updateTask(task: AgentTask): AgentTask
    fun deleteTask(id: String): Boolean
    fun getAgentSettings(): AgentSettings
    suspend fun dryRunProbe(script: String, stateJson: String?): ProbeDryRunResult
    /** Requests explicit foreground user approval for pre-authorizing low-risk background write scopes on a task. */
    suspend fun requestBackgroundScopeApproval(taskName: String, scopes: Set<AgentBackgroundScope>): Boolean = false
}

@Serializable
private data class AgentCheckInStatusDto(
    val enabled: Boolean,
    val times: List<String>,
    val lastCheckInAt: String? = null,
    val nextCheckInAt: String? = null,
)

@Serializable
private data class ProbeDryRunDto(
    val ok: Boolean,
    val triggered: Boolean,
    val payload: String? = null,
    val nextStateJson: String? = null,
    val durationMs: Long,
    val externalCalls: Int,
    val error: String? = null,
)

internal fun agentCliCommand(
    runtime: AgentCliRuntime,
    workspaceFs: WorkspaceFs?,
    nowProvider: () -> Long = { System.currentTimeMillis() },
    zoneId: () -> ZoneId = { ZoneId.systemDefault() },
): CommandSpec = commandSpec(
    name = "agent",
    category = CommandCategory.CONNECTOR,
    summary = "Manage rho agent scheduled/watcher tasks, dry-run watcher probe scripts, and inspect check-in settings.",
    usage = "Run `agent -h` for subcommands and probe script contract.",
    handlesOwnHelp = true,
) { ctx ->
    val result = executeAgentCli(ctx.args, runtime, workspaceFs, nowProvider, zoneId)
    val meta = buildList<CommandAttachment> {
        result.displaySummary?.let { add(CommandAttachment.Meta(VirtualCliRouter.META_DISPLAY_SUMMARY, it)) }
        result.errorCode?.let { add(CommandAttachment.Meta(VirtualCliRouter.META_RHO_ERROR_CODE, it.code)) }
    }
    if (result.isError) {
        CommandResult(
            stdout = "",
            stderr = if (result.output.endsWith('\n')) result.output else "${result.output}\n",
            exitCode = 1,
            errorCode = VirtualCliRouter.mapToShellErrorCode(result.errorCode),
            attachments = meta,
        )
    } else {
        CommandResult.ok(result.output, attachments = meta)
    }
}

private val AGENT_TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

private suspend fun executeAgentCli(
    args: List<String>,
    runtime: AgentCliRuntime,
    workspaceFs: WorkspaceFs?,
    nowProvider: () -> Long,
    zoneId: () -> ZoneId,
): CliResult {
    if (isCliHelpInvocation(args)) {
        return CliResult.ok(AGENT_ROOT_HELP, displaySummary = "查看 agent 命令帮助")
    }
    return when (args.first().lowercase()) {
        "task", "tasks" -> handleTask(args.drop(1), runtime, workspaceFs, nowProvider, zoneId)
        "checkin", "check-in" -> handleCheckIn(args.drop(1), runtime, nowProvider, zoneId)
        else -> CliResult.error(
            CliErrorCode.UNKNOWN_COMMAND,
            "Unknown agent subcommand \"${args.first()}\". Run `agent -h` for usage.",
        )
    }
}

private suspend fun handleTask(
    args: List<String>,
    runtime: AgentCliRuntime,
    workspaceFs: WorkspaceFs?,
    nowProvider: () -> Long,
    zoneId: () -> ZoneId,
): CliResult {
    if (isCliHelpInvocation(args)) {
        return CliResult.ok(AGENT_TASK_HELP, displaySummary = "查看 agent task 帮助")
    }
    val action = args.first().lowercase()
    val rest = args.drop(1)
    return when (action) {
        "list", "ls" -> handleTaskList(rest, runtime, zoneId())
        "get", "show" -> handleTaskGet(rest, runtime, zoneId())
        "create", "add" -> handleTaskCreate(rest, runtime, workspaceFs, nowProvider(), zoneId())
        "update", "edit" -> handleTaskUpdate(rest, runtime, workspaceFs, nowProvider(), zoneId())
        "pause" -> handleTaskToggle(rest, runtime, enable = false, nowProvider(), zoneId())
        "resume", "enable" -> handleTaskToggle(rest, runtime, enable = true, nowProvider(), zoneId())
        "delete", "rm", "remove" -> handleTaskDelete(rest, runtime)
        "test" -> handleTaskTest(rest, runtime)
        "probe" -> handleTaskProbe(rest, runtime, workspaceFs)
        else -> CliResult.error(
            CliErrorCode.UNKNOWN_COMMAND,
            "Unknown task subcommand \"$action\". Run `agent task -h` for usage.",
        )
    }
}

private fun handleTaskList(args: List<String>, runtime: AgentCliRuntime, zone: ZoneId): CliResult {
    val parsed = ParsedCliArgs.parse(args, emptySet()).getOrElse {
        return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid arguments")
    }
    if (parsed.wantsHelp) return CliResult.ok(AGENT_TASK_HELP)
    val tasks = runtime.listTasks()
    if (parsed.wantsJson) {
        return CliResult.ok(CoreJson.Default.encodeToString(tasks), displaySummary = "列出 ${tasks.size} 个任务")
    }
    if (tasks.isEmpty()) {
        return CliResult.ok("No scheduled or watcher tasks configured.", displaySummary = "暂无定时任务")
    }
    val text = buildString {
        appendLine("Tasks (${tasks.size}):")
        for (t in tasks) {
            val stateLabel = if (t.enabled) "enabled" else "paused"
            val sched = AgentScheduleCalculator.formatScheduleLabel(t.schedule, zone)
            val next = t.nextRunAtMs?.let { formatTs(it, zone) } ?: "-"
            val status = t.lastStatus?.name?.lowercase() ?: "never"
            appendLine("- [${t.id}] ${t.name} | ${t.kind.cliName} | $stateLabel | $sched | next=$next | last=$status")
            if (!t.lastError.isNullOrBlank()) {
                appendLine("  last_error: ${t.lastError.take(160)}")
            }
        }
    }.trimEnd()
    return CliResult.ok(text, displaySummary = "列出 ${tasks.size} 个任务")
}

private fun handleTaskGet(args: List<String>, runtime: AgentCliRuntime, zone: ZoneId): CliResult {
    val parsed = ParsedCliArgs.parse(args, emptySet()).getOrElse {
        return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid arguments")
    }
    if (parsed.wantsHelp) return CliResult.ok(AGENT_TASK_HELP)
    val id = parsed.positionals.firstOrNull()?.trim().orEmpty()
    if (id.isEmpty()) return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing task ID. Usage: agent task get <id>")
    val task = runtime.getTask(id) ?: return CliResult.error(CliErrorCode.NOT_FOUND, "Task \"$id\" not found.")
    if (parsed.wantsJson) {
        return CliResult.ok(CoreJson.Default.encodeToString(task), displaySummary = "查看任务 ${task.name}")
    }
    val text = buildString {
        appendLine("ID: ${task.id}")
        appendLine("Name: ${task.name}")
        appendLine("Kind: ${task.kind.cliName}")
        appendLine("Enabled: ${task.enabled}")
        task.pausedReason?.let { appendLine("Paused reason: $it") }
        appendLine("Schedule: ${AgentScheduleCalculator.formatScheduleLabel(task.schedule, zone)}")
        appendLine("Next run: ${task.nextRunAtMs?.let { formatTs(it, zone) } ?: "-"}")
        appendLine("Last checked: ${task.lastCheckedAtMs?.let { formatTs(it, zone) } ?: "-"}")
        appendLine("Last triggered: ${task.lastTriggeredAtMs?.let { formatTs(it, zone) } ?: "-"}")
        appendLine("Last status: ${task.lastStatus?.name?.lowercase() ?: "-"}")
        task.lastSummary?.let { appendLine("Last summary: $it") }
        task.lastError?.let { appendLine("Last error: $it") }
        appendLine("Prompt: ${task.prompt}")
        if (!task.stateJson.isNullOrBlank()) {
            appendLine("State JSON: ${task.stateJson}")
        }
        if (!task.probeScript.isNullOrBlank()) {
            appendLine("Probe script (${task.probeScript.length} chars):")
            appendLine(task.probeScript)
        }
    }.trimEnd()
    return CliResult.ok(text, displaySummary = "查看任务 ${task.name}")
}

private suspend fun handleTaskCreate(
    args: List<String>,
    runtime: AgentCliRuntime,
    workspaceFs: WorkspaceFs?,
    nowMs: Long,
    zone: ZoneId,
): CliResult {
    val parsed = ParsedCliArgs.parse(
        args = args,
        valueFlags = setOf(
            "name", "kind", "prompt", "interval-min", "interval",
            "at", "daily", "weekly", "probe-js", "probe-file", "state-json", "allow-bg",
        ),
        booleanFlags = setOf("help", "h", "json", "disabled"),
    ).getOrElse {
        return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid arguments")
    }
    if (parsed.wantsHelp) return CliResult.ok(AGENT_TASK_HELP)

    val name = parsed.stringFlag("name")?.trim().orEmpty()
    if (name.isEmpty()) return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing required --name.")
    val prompt = parsed.stringFlag("prompt")?.trim().orEmpty()
    if (prompt.isEmpty()) return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing required --prompt.")

    val probeScript = resolveProbeScript(parsed, workspaceFs).getOrElse {
        return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Failed to read probe script")
    }
    val rawKind = parsed.stringFlag("kind")
    val kind = if (rawKind != null) {
        AgentTaskKind.fromCliName(rawKind)
            ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Invalid --kind \"$rawKind\". Use watcher, scheduled, or once.")
    } else if (!probeScript.isNullOrBlank()) {
        AgentTaskKind.WATCHER
    } else if (parsed.stringFlag("at") != null) {
        AgentTaskKind.ONE_SHOT
    } else {
        AgentTaskKind.SCHEDULED_PROMPT
    }

    if (kind == AgentTaskKind.WATCHER && probeScript.isNullOrBlank()) {
        return CliResult.error(CliErrorCode.INVALID_ARGS, "Watcher tasks require --probe-js or --probe-file.")
    }

    val schedule = parseScheduleFlags(parsed, kind, nowMs, zone).getOrElse {
        return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid schedule")
    }

    val stateJson = parsed.stringFlag("state-json")?.trim()?.takeIf { it.isNotEmpty() }
    if (stateJson != null && CoreJson.parseElementOrNull(stateJson) == null) {
        return CliResult.error(CliErrorCode.INVALID_ARGS, "--state-json must be valid JSON.")
    }

    val requestedScopes = parseBackgroundScopes(parsed.stringFlag("allow-bg")).getOrElse {
        return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid --allow-bg")
    }
    if (requestedScopes.isNotEmpty()) {
        val approved = runtime.requestBackgroundScopeApproval(name.take(64), requestedScopes)
        if (!approved) {
            return CliResult.error(
                CliErrorCode.PERMISSION_DENIED,
                "User declined background write authorization (${requestedScopes.joinToString(",") { it.cliName }}).",
            )
        }
    }

    val enabled = "disabled" !in parsed.booleanFlags
    val nextRun = if (enabled) AgentScheduleCalculator.computeInitialNextRunMs(schedule, nowMs, zone) else null
    val task = AgentTask(
        name = name.take(64),
        kind = kind,
        enabled = enabled,
        schedule = schedule,
        probeScript = probeScript,
        stateJson = stateJson,
        prompt = prompt,
        allowedBackgroundScopes = requestedScopes,
        nextRunAtMs = nextRun,
        createdAt = nowMs,
        updatedAt = nowMs,
    )
    val saved = runtime.createTask(task)
    val out = if (parsed.wantsJson) {
        CoreJson.Default.encodeToString(saved)
    } else {
        "Created task [${saved.id}] \"${saved.name}\" (${saved.kind.cliName}, ${AgentScheduleCalculator.formatScheduleLabel(saved.schedule, zone)}, next=${saved.nextRunAtMs?.let { formatTs(it, zone) } ?: "-"})."
    }
    return CliResult.ok(out, displaySummary = "已创建任务：${saved.name}")
}

private fun handleTaskUpdate(
    args: List<String>,
    runtime: AgentCliRuntime,
    workspaceFs: WorkspaceFs?,
    nowMs: Long,
    zone: ZoneId,
): CliResult {
    val parsed = ParsedCliArgs.parse(
        args = args,
        valueFlags = setOf(
            "name", "prompt", "interval-min", "interval",
            "at", "daily", "weekly", "probe-js", "probe-file", "state-json",
        ),
        booleanFlags = setOf("help", "h", "json", "enable", "disable"),
    ).getOrElse {
        return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid arguments")
    }
    if (parsed.wantsHelp) return CliResult.ok(AGENT_TASK_HELP)
    val id = parsed.positionals.firstOrNull()?.trim().orEmpty()
    if (id.isEmpty()) return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing task ID. Usage: agent task update <id> [flags]")
    val existing = runtime.getTask(id) ?: return CliResult.error(CliErrorCode.NOT_FOUND, "Task \"$id\" not found.")

    val nextName = parsed.stringFlag("name")?.trim()?.takeIf { it.isNotEmpty() }?.take(64) ?: existing.name
    val nextPrompt = parsed.stringFlag("prompt")?.trim()?.takeIf { it.isNotEmpty() } ?: existing.prompt
    val hasScheduleFlag = parsed.stringFlag("interval-min", "interval", "at", "daily", "weekly") != null
    val nextSchedule = if (hasScheduleFlag) {
        parseScheduleFlags(parsed, existing.kind, nowMs, zone).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid schedule")
        }
    } else {
        existing.schedule
    }
    val nextProbe = if (parsed.stringFlag("probe-js", "probe-file") != null) {
        resolveProbeScript(parsed, workspaceFs).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Failed to read probe script")
        }
    } else {
        existing.probeScript
    }
    val nextState = parsed.stringFlag("state-json")?.trim()?.also {
        if (it.isNotEmpty() && CoreJson.parseElementOrNull(it) == null) {
            return CliResult.error(CliErrorCode.INVALID_ARGS, "--state-json must be valid JSON.")
        }
    } ?: existing.stateJson
    val nextEnabled = when {
        "enable" in parsed.booleanFlags -> true
        "disable" in parsed.booleanFlags -> false
        else -> existing.enabled
    }
    val nextRun = when {
        !nextEnabled -> null
        hasScheduleFlag || !existing.enabled -> AgentScheduleCalculator.computeInitialNextRunMs(nextSchedule, nowMs, zone)
        else -> existing.nextRunAtMs ?: AgentScheduleCalculator.computeInitialNextRunMs(nextSchedule, nowMs, zone)
    }

    val updated = runtime.updateTask(
        existing.copy(
            name = nextName,
            prompt = nextPrompt,
            schedule = nextSchedule,
            probeScript = nextProbe,
            stateJson = nextState,
            enabled = nextEnabled,
            pausedReason = if (nextEnabled) null else existing.pausedReason,
            consecutiveFailures = if (nextEnabled) 0 else existing.consecutiveFailures,
            nextRunAtMs = nextRun,
            updatedAt = nowMs,
        )
    )
    val out = if (parsed.wantsJson) {
        CoreJson.Default.encodeToString(updated)
    } else {
        "Updated task [${updated.id}] \"${updated.name}\" (enabled=${updated.enabled}, ${AgentScheduleCalculator.formatScheduleLabel(updated.schedule, zone)})."
    }
    return CliResult.ok(out, displaySummary = "已更新任务：${updated.name}")
}

private fun handleTaskToggle(
    args: List<String>,
    runtime: AgentCliRuntime,
    enable: Boolean,
    nowMs: Long,
    zone: ZoneId,
): CliResult {
    val parsed = ParsedCliArgs.parse(args, emptySet()).getOrElse {
        return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid arguments")
    }
    val id = parsed.positionals.firstOrNull()?.trim().orEmpty()
    if (id.isEmpty()) return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing task ID.")
    val existing = runtime.getTask(id) ?: return CliResult.error(CliErrorCode.NOT_FOUND, "Task \"$id\" not found.")
    val nextRun = if (enable) AgentScheduleCalculator.computeInitialNextRunMs(existing.schedule, nowMs, zone) else null
    val updated = runtime.updateTask(
        existing.copy(
            enabled = enable,
            pausedReason = if (enable) null else "Manually paused",
            consecutiveFailures = if (enable) 0 else existing.consecutiveFailures,
            nextRunAtMs = nextRun,
            updatedAt = nowMs,
        )
    )
    val verb = if (enable) "Resumed" else "Paused"
    val cnVerb = if (enable) "已恢复任务" else "已暂停任务"
    return CliResult.ok("$verb task [${updated.id}] \"${updated.name}\".", displaySummary = "$cnVerb：${updated.name}")
}

private fun handleTaskDelete(args: List<String>, runtime: AgentCliRuntime): CliResult {
    val parsed = ParsedCliArgs.parse(args, emptySet()).getOrElse {
        return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid arguments")
    }
    val id = parsed.positionals.firstOrNull()?.trim().orEmpty()
    if (id.isEmpty()) return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing task ID.")
    val existing = runtime.getTask(id) ?: return CliResult.error(CliErrorCode.NOT_FOUND, "Task \"$id\" not found.")
    runtime.deleteTask(id)
    return CliResult.ok("Deleted task [$id] \"${existing.name}\".", displaySummary = "已删除任务：${existing.name}")
}

private suspend fun handleTaskTest(args: List<String>, runtime: AgentCliRuntime): CliResult {
    val parsed = ParsedCliArgs.parse(args, emptySet()).getOrElse {
        return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid arguments")
    }
    val id = parsed.positionals.firstOrNull()?.trim().orEmpty()
    if (id.isEmpty()) return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing task ID.")
    val task = runtime.getTask(id) ?: return CliResult.error(CliErrorCode.NOT_FOUND, "Task \"$id\" not found.")
    if (task.probeScript.isNullOrBlank()) {
        return CliResult.ok(
            "Task [${task.id}] \"${task.name}\" (${task.kind.cliName}) has no probe script; prompt (${task.prompt.length} chars) is ready for scheduled execution.",
            displaySummary = "任务配置有效",
        )
    }
    if (coroutineContext[ActiveQuickJsExecution.Key] != null) {
        return CliResult.error(
            CliErrorCode.UNSUPPORTED,
            "Nested QuickJS execution is not supported: cannot run `agent task test` from inside a QuickJS script. Invoke `agent task test` directly at the top level.",
            displaySummary = "不支持在脚本内嵌套试跑探针",
        )
    }
    val res = runtime.dryRunProbe(task.probeScript, task.stateJson)
    return formatProbeResult(res, parsed.wantsJson)
}

private suspend fun handleTaskProbe(
    args: List<String>,
    runtime: AgentCliRuntime,
    workspaceFs: WorkspaceFs?,
): CliResult {
    val parsed = ParsedCliArgs.parse(
        args = args,
        valueFlags = setOf("probe-js", "probe-file", "state-json"),
    ).getOrElse {
        return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid arguments")
    }
    if (parsed.wantsHelp) return CliResult.ok(AGENT_TASK_HELP)
    val script = resolveProbeScript(parsed, workspaceFs).getOrElse {
        return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Failed to read probe script")
    }
    if (script.isNullOrBlank()) {
        return CliResult.error(CliErrorCode.INVALID_ARGS, "Provide --probe-js or --probe-file.")
    }
    if (coroutineContext[ActiveQuickJsExecution.Key] != null) {
        return CliResult.error(
            CliErrorCode.UNSUPPORTED,
            "Nested QuickJS execution is not supported: cannot run `agent task probe` from inside a QuickJS script. Invoke `agent task probe` directly at the top level.",
            displaySummary = "不支持在脚本内嵌套试跑探针",
        )
    }
    val stateJson = parsed.stringFlag("state-json")?.trim()?.takeIf { it.isNotEmpty() }
    val res = runtime.dryRunProbe(script, stateJson)
    return formatProbeResult(res, parsed.wantsJson)
}

private fun formatProbeResult(res: ProbeDryRunResult, wantsJson: Boolean): CliResult {
    if (wantsJson) {
        val dto = ProbeDryRunDto(
            ok = res.ok,
            triggered = res.triggered,
            payload = res.payload,
            nextStateJson = res.nextStateJson,
            durationMs = res.durationMs,
            externalCalls = res.externalCalls,
            error = res.error,
        )
        val encoded = CoreJson.Default.encodeToString(dto)
        return if (res.ok) {
            CliResult.ok(encoded, displaySummary = if (res.triggered) "探测命中" else "探测无更新")
        } else {
            CliResult.error(CliErrorCode.UPSTREAM_ERROR, encoded, displaySummary = "探测脚本报错")
        }
    }
    if (!res.ok) {
        return CliResult.error(
            CliErrorCode.UPSTREAM_ERROR,
            "Probe failed (${res.durationMs}ms, ${res.externalCalls} cli calls): ${res.error ?: res.rawOutput}",
            displaySummary = "探测脚本报错",
        )
    }
    val out = buildString {
        appendLine("Probe OK (${res.durationMs}ms, ${res.externalCalls} cli calls)")
        appendLine("triggered: ${res.triggered}")
        if (!res.payload.isNullOrBlank()) {
            appendLine("payload: ${res.payload.take(2000)}")
        }
        if (!res.nextStateJson.isNullOrBlank()) {
            appendLine("state: ${res.nextStateJson.take(1000)}")
        }
    }.trimEnd()
    return CliResult.ok(out, displaySummary = if (res.triggered) "探测命中" else "探测无更新")
}

private fun handleCheckIn(
    args: List<String>,
    runtime: AgentCliRuntime,
    nowProvider: () -> Long,
    zoneId: () -> ZoneId,
): CliResult {
    val parsed = ParsedCliArgs.parse(args, emptySet()).getOrElse {
        return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid arguments")
    }
    val settings = runtime.getAgentSettings().normalized()
    val zone = zoneId()
    val now = nowProvider()
    val next = AgentScheduleCalculator.nextCheckInEpochMs(settings, now, zone)
    val dto = AgentCheckInStatusDto(
        enabled = settings.checkInEnabled,
        times = settings.checkInTimesMinutes.map(AgentSettings::formatMinutesOfDay),
        lastCheckInAt = settings.lastCheckInAtMs?.let { formatTs(it, zone) },
        nextCheckInAt = next?.let { formatTs(it, zone) },
    )
    if (parsed.wantsJson) {
        return CliResult.ok(CoreJson.Default.encodeToString(dto), displaySummary = "查看主动巡检配置")
    }
    val text = buildString {
        appendLine("Proactive check-in: ${if (dto.enabled) "enabled" else "disabled"}")
        appendLine("Daily slots: ${dto.times.joinToString(", ")}")
        appendLine("Last check-in: ${dto.lastCheckInAt ?: "-"}")
        appendLine("Next check-in: ${dto.nextCheckInAt ?: "-"}")
    }.trimEnd()
    return CliResult.ok(text, displaySummary = "查看主动巡检配置")
}

private fun resolveProbeScript(parsed: ParsedCliArgs, workspaceFs: WorkspaceFs?): Result<String?> {
    val inline = parsed.stringFlag("probe-js")
    if (!inline.isNullOrBlank()) return Result.success(inline.trim())
    val filePath = parsed.stringFlag("probe-file")?.trim()?.takeIf { it.isNotEmpty() } ?: return Result.success(null)
    val fs = workspaceFs ?: return Result.failure(IllegalArgumentException("Workspace is unavailable to read --probe-file."))
    return runCatching { fs.readText(filePath).trim() }
}

private fun parseScheduleFlags(
    parsed: ParsedCliArgs,
    kind: AgentTaskKind,
    nowMs: Long,
    zone: ZoneId,
): Result<AgentTaskSchedule> {
    val atRaw = parsed.stringFlag("at")?.trim()
    val intervalRaw = parsed.stringFlag("interval-min", "interval")?.trim()
    val dailyRaw = parsed.stringFlag("daily")?.trim()
    val weeklyRaw = parsed.stringFlag("weekly")?.trim()

    return when {
        atRaw != null -> parseAtTimestamp(atRaw, nowMs, zone).map { AgentTaskSchedule.Once(it) }
        intervalRaw != null -> {
            val mins = intervalRaw.toIntOrNull()
                ?: return Result.failure(IllegalArgumentException("Invalid --interval-min \"$intervalRaw\"."))
            if (mins < AgentTaskSchedule.MIN_INTERVAL_MINUTES) {
                return Result.failure(
                    IllegalArgumentException("--interval-min must be at least ${AgentTaskSchedule.MIN_INTERVAL_MINUTES} minutes."),
                )
            }
            Result.success(AgentTaskSchedule.Interval(mins.coerceAtMost(AgentTaskSchedule.MAX_INTERVAL_MINUTES)))
        }
        dailyRaw != null -> parseHourMinute(dailyRaw).map { (h, m) -> AgentTaskSchedule.Daily(h, m) }
        weeklyRaw != null -> parseWeekly(weeklyRaw)
        kind == AgentTaskKind.WATCHER -> Result.success(AgentTaskSchedule.Interval(AgentTaskSchedule.DEFAULT_INTERVAL_MINUTES))
        kind == AgentTaskKind.ONE_SHOT -> Result.failure(IllegalArgumentException("One-shot tasks require --at <YYYY-MM-DD HH:MM | +30m | +2h | epoch_ms>."))
        else -> Result.failure(IllegalArgumentException("Provide a schedule flag: --interval-min, --daily HH:MM, --weekly mon,fri@HH:MM, or --at."))
    }
}

private fun parseAtTimestamp(raw: String, nowMs: Long, zone: ZoneId): Result<Long> {
    val trimmed = raw.trim()
    // Relative shorthand: +30m, +2h, +1d
    val relMatch = Regex("""^\+(\d+)([mhd])$""", RegexOption.IGNORE_CASE).matchEntire(trimmed)
    if (relMatch != null) {
        val n = relMatch.groupValues[1].toLongOrNull() ?: return Result.failure(IllegalArgumentException("Invalid relative time: $raw"))
        val deltaMs = when (relMatch.groupValues[2].lowercase()) {
            "m" -> n * 60_000L
            "h" -> n * 3_600_000L
            "d" -> n * 86_400_000L
            else -> 0L
        }
        return Result.success(nowMs + deltaMs)
    }
    trimmed.toLongOrNull()?.let { epoch ->
        return Result.success(if (epoch < 10_000_000_000L) epoch * 1000L else epoch)
    }
    runCatching { Instant.parse(trimmed).toEpochMilli() }.getOrNull()?.let { return Result.success(it) }
    val normalized = trimmed.replace('T', ' ')
    val dtFormats = listOf(
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"),
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"),
    )
    for (fmt in dtFormats) {
        val parsed = runCatching { LocalDateTime.parse(normalized, fmt).atZone(zone).toInstant().toEpochMilli() }.getOrNull()
        if (parsed != null) return Result.success(parsed)
    }
    // HH:MM today (or tomorrow if already passed)
    parseHourMinute(trimmed).getOrNull()?.let { (h, m) ->
        val base = Instant.ofEpochMilli(nowMs).atZone(zone)
        var candidate = LocalDate.from(base).atTime(LocalTime.of(h, m)).atZone(zone)
        if (!candidate.isAfter(base)) candidate = candidate.plusDays(1)
        return Result.success(candidate.toInstant().toEpochMilli())
    }
    return Result.failure(IllegalArgumentException("Unrecognized --at format \"$raw\". Use YYYY-MM-DD HH:MM, HH:MM, +30m/+2h, ISO-8601, or epoch ms."))
}

private fun parseHourMinute(raw: String): Result<Pair<Int, Int>> {
    val parts = raw.trim().split(':')
    if (parts.size != 2) return Result.failure(IllegalArgumentException("Expected HH:MM, got \"$raw\"."))
    val h = parts[0].toIntOrNull()
    val m = parts[1].toIntOrNull()
    if (h == null || m == null || h !in 0..23 || m !in 0..59) {
        return Result.failure(IllegalArgumentException("Invalid HH:MM time \"$raw\"."))
    }
    return Result.success(h to m)
}

private fun parseWeekly(raw: String): Result<AgentTaskSchedule.Weekly> {
    val atIdx = raw.indexOf('@')
    if (atIdx <= 0) return Result.failure(IllegalArgumentException("Expected --weekly <days>@<HH:MM>, e.g. mon,wed,fri@09:00."))
    val daysPart = raw.substring(0, atIdx)
    val timePart = raw.substring(atIdx + 1)
    val (h, m) = parseHourMinute(timePart).getOrElse { return Result.failure(it) }
    val days = daysPart.split(',').mapNotNull { token ->
        when (token.trim().lowercase()) {
            "1", "mon", "monday" -> 1
            "2", "tue", "tues", "tuesday" -> 2
            "3", "wed", "wednesday" -> 3
            "4", "thu", "thur", "thurs", "thursday" -> 4
            "5", "fri", "friday" -> 5
            "6", "sat", "saturday" -> 6
            "7", "0", "sun", "sunday" -> 7
            else -> null
        }
    }.distinct().sorted()
    if (days.isEmpty()) return Result.failure(IllegalArgumentException("Invalid weekday list in --weekly \"$raw\"."))
    return Result.success(AgentTaskSchedule.Weekly(daysOfWeek = days, hour = h, minute = m))
}

private fun parseBackgroundScopes(raw: String?): Result<Set<AgentBackgroundScope>> {
    if (raw.isNullOrBlank()) return Result.success(emptySet())
    val out = LinkedHashSet<AgentBackgroundScope>()
    for (token in raw.split(',')) {
        val clean = token.trim()
        if (clean.isEmpty()) continue
        val scope = AgentBackgroundScope.fromCliName(clean)
            ?: return Result.failure(
                IllegalArgumentException(
                    "Unknown background scope \"$clean\". Allowed: ${AgentBackgroundScope.entries.joinToString(", ") { it.cliName }}."
                )
            )
        out.add(scope)
    }
    return Result.success(out)
}

private fun formatTs(epochMs: Long, zone: ZoneId): String =
    AGENT_TIME_FMT.format(Instant.ofEpochMilli(epochMs).atZone(zone))

private const val AGENT_ROOT_HELP = """Usage: agent <subcommand> [options]

Subcommands:
  task list|get|create|update|pause|resume|delete|test|probe
  checkin status [--json]

Run `agent task -h` for full task creation options and watcher probe script contract."""

private const val AGENT_TASK_HELP = """Usage: agent task <action> [options]

Actions:
  list [--json]
  get <id> [--json]
  create --name <title> --kind <watcher|scheduled|once> --prompt <instructions>
         [--interval-min <15..10080> | --daily <HH:MM> | --weekly <mon,fri@HH:MM> | --at <YYYY-MM-DD HH:MM|+30m|+2h>]
         [--probe-js <js> | --probe-file <workspace_path>] [--state-json <json>]
         [--allow-bg <calendar.create,reminder.create>]
  update <id> [--name ...] [--prompt ...] [--interval-min ...|--daily ...|--weekly ...|--at ...]
         [--probe-js ...|--probe-file ...] [--state-json ...] [--enable|--disable]
  pause <id> | resume <id> | delete <id>
  test <id> [--json]              Dry-run saved watcher probe without notifying
  probe (--probe-js <js> | --probe-file <path>) [--state-json <json>] [--json]

Probe script contract (optional on scheduled/once tasks, required on watcher tasks; runs in QuickJS with zero LLM tokens before invoking the LLM):
- Available globals: `STATE` (parsed JSON or null), `NOW_MS` (epoch ms), async `cli(cmd)`, `fs_*`.
- Return an object: `{ triggered: boolean, payload?: string|object, state?: object }`.
  - When `triggered` is false, updated `state` (if returned) is saved and no LLM call is made.
  - When `triggered` is true, updated `state` is saved and the LLM is invoked with `prompt` + `payload`."""
