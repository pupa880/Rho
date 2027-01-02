package app.rho.core.protocol.agent

import app.rho.core.model.AgentBackgroundScope
import app.rho.core.model.AgentScheduleCalculator
import app.rho.core.model.AgentSettings
import app.rho.core.model.AgentTask
import app.rho.core.model.CoreJson
import app.rho.core.protocol.cli.CliErrorCode
import app.rho.core.protocol.cli.CliResult
import app.rho.core.protocol.cli.ParsedCliArgs
import app.rho.core.protocol.cli.VirtualCliRouter
import app.rho.core.protocol.cli.isCliHelpInvocation
import app.rho.core.protocol.workspace.WorkspaceFs
import app.rho.shell.core.CommandAttachment
import app.rho.shell.core.CommandCategory
import app.rho.shell.core.CommandResult
import app.rho.shell.core.CommandSpec
import app.rho.shell.core.commandSpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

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
internal data class ProbeDryRunDto(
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

internal fun formatAgentTs(epochMs: Long, zone: ZoneId): String =
    AGENT_TIME_FMT.format(Instant.ofEpochMilli(epochMs).atZone(zone))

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
        lastCheckInAt = settings.lastCheckInAtMs?.let { formatAgentTs(it, zone) },
        nextCheckInAt = next?.let { formatAgentTs(it, zone) },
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

private const val AGENT_ROOT_HELP = """Usage: agent <subcommand> [options]

Subcommands:
  task list|get|create|update|pause|resume|delete|test|probe
  checkin status [--json]

Run `agent task -h` for full task creation options and watcher probe script contract."""

internal const val AGENT_TASK_HELP = """Usage: agent task <action> [options]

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
