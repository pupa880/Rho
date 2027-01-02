package app.rho.core.protocol.connectors.device

import app.rho.core.model.AgentBackgroundScope
import app.rho.core.model.CoreJson
import app.rho.core.model.bool
import app.rho.core.model.int
import app.rho.core.model.long
import app.rho.core.model.str
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.time.ZoneId
import kotlin.coroutines.coroutineContext
import app.rho.core.protocol.cli.CliErrorCode
import app.rho.core.protocol.cli.CliResult
import app.rho.core.protocol.cli.ConnectorExecutionContext
import app.rho.core.protocol.cli.HeadlessBackgroundExecution
import app.rho.core.protocol.cli.ParsedCliArgs

private const val MAX_BATCH_CALENDAR_EVENTS = 50

@Serializable
private data class CalendarBatchError(
    val index: Int,
    val title: String,
    val error: String,
)

@Serializable
private data class CalendarBatchResult(
    val total: Int,
    val succeeded: Int,
    val failed: Int,
    val items: List<CalendarWriteResult>,
    val errors: List<CalendarBatchError>,
)

private data class ParsedBatchEvent(
    val title: String,
    val startMs: Long,
    val endMs: Long,
    val allDay: Boolean,
    val location: String?,
    val description: String?,
    val calendarId: Long?,
    val reminderMinutes: Int?,
)

internal suspend fun executeCalendarBatchAdd(
    args: List<String>,
    context: ConnectorExecutionContext,
    driver: DeviceDriver,
    interactionGate: DeviceInteractionGate,
    ensureOsPermission: suspend (DeviceOsPermission, String) -> Boolean,
    zoneId: () -> ZoneId,
    nowMs: () -> Long,
    checkToggle: (ConnectorExecutionContext, String, String) -> CliResult?,
    osDenied: (DeviceOsPermission) -> CliResult,
): CliResult {
    val parsed = ParsedCliArgs.parse(
        args = args,
        valueFlags = setOf("events", "file", "calendar"),
        shortAliases = mapOf("f" to "file", "c" to "calendar"),
    ).getOrElse {
        return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\n${DeviceCliHelp.leaf("calendar", "batch-add")}")
    }
    if (parsed.wantsHelp) return CliResult.ok(DeviceCliHelp.leaf("calendar", "batch-add")!!)
    checkToggle(context, DevicePermissionIds.CALENDAR_WRITE, "calendar.write")?.let { return it }

    val inlineJson = parsed.stringFlag("events")?.trim()?.takeIf { it.isNotEmpty() }
    val filePath = parsed.stringFlag("file")?.trim()?.takeIf { it.isNotEmpty() }
    val rawJson = when {
        inlineJson != null -> inlineJson
        filePath != null -> {
            val fs = context.workspaceFs
                ?: return CliResult.error(CliErrorCode.PERMISSION_DENIED, "Workspace is not enabled; pass --events inline instead.")
            val file = runCatching { fs.resolve(filePath) }.getOrNull()
                ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Invalid workspace path: $filePath")
            if (!file.isFile) {
                return CliResult.error(CliErrorCode.NOT_FOUND, "Workspace file not found: $filePath")
            }
            runCatching { file.readText(Charsets.UTF_8) }.getOrElse {
                return CliResult.error(CliErrorCode.UPSTREAM_ERROR, "Failed to read $filePath: ${it.message}")
            }
        }
        else -> return CliResult.error(
            CliErrorCode.INVALID_ARGS,
            "Provide either --events <jsonArray> or --file <workspacePath>.\n${DeviceCliHelp.leaf("calendar", "batch-add")}",
        )
    }

    val defaultCalendarId = parsed.stringFlag("calendar")?.let {
        it.toLongOrNull() ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Invalid --calendar ID: $it")
    }

    val array = CoreJson.parseElementOrNull(rawJson) as? JsonArray
        ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Input must be a JSON array of event objects.")
    if (array.isEmpty()) {
        return CliResult.error(CliErrorCode.INVALID_ARGS, "Event array is empty.")
    }
    if (array.size > MAX_BATCH_CALENDAR_EVENTS) {
        return CliResult.error(
            CliErrorCode.INVALID_ARGS,
            "Batch size ${array.size} exceeds max $MAX_BATCH_CALENDAR_EVENTS events per call.",
        )
    }

    val zone = zoneId()
    val now = nowMs()
    val items = ArrayList<ParsedBatchEvent>(array.size)
    for ((idx, el) in array.withIndex()) {
        val obj = el as? JsonObject
            ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Item #$idx must be a JSON object.")
        val title = obj.str("title")?.trim()?.takeIf { it.isNotEmpty() }
            ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Item #$idx is missing `title`.")
        val rawStart = obj.str("start")?.trim()?.takeIf { it.isNotEmpty() }
            ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Item #$idx ('$title') is missing `start`.")
        val allDay = obj.bool("allDay") ?: obj.bool("all_day") ?: false
        val startEpoch = DeviceTimeParser.parseEpochMs(rawStart, zone, now).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, "Item #$idx ('$title') invalid `start`: ${it.message}")
        }
        val rawEnd = obj.str("end")?.trim()?.takeIf { it.isNotEmpty() }
        val endEpoch = if (rawEnd != null) {
            DeviceTimeParser.parseEpochMs(rawEnd, zone, now).getOrElse {
                return CliResult.error(CliErrorCode.INVALID_ARGS, "Item #$idx ('$title') invalid `end`: ${it.message}")
            }
        } else {
            startEpoch + if (allDay) 86_400_000L else 3_600_000L
        }
        if (endEpoch <= startEpoch) {
            return CliResult.error(CliErrorCode.INVALID_ARGS, "Item #$idx ('$title') `end` must be later than `start`.")
        }
        val remindMin = (obj.int("remindMin") ?: obj.int("remind_min"))?.also {
            if (it !in 0..10_080) {
                return CliResult.error(CliErrorCode.INVALID_ARGS, "Item #$idx ('$title') `remindMin` must be in 0..10080.")
            }
        }
        val calId = obj.long("calendar") ?: obj.long("calendarId") ?: defaultCalendarId
        val location = obj.str("location")?.trim()?.takeIf { it.isNotEmpty() }
        val desc = (obj.str("desc") ?: obj.str("description"))?.trim()?.takeIf { it.isNotEmpty() }
        items.add(ParsedBatchEvent(title, startEpoch, endEpoch, allDay, location, desc, calId, remindMin))
    }

    val firstStart = items.minOf { it.startMs }
    val lastEnd = items.maxOf { it.endMs }
    val previewDetails = buildList {
        add("数量" to "${items.size} 条")
        add("范围" to "${DeviceTimeParser.formatEpochMs(firstStart, zone)} – ${DeviceTimeParser.formatEpochMs(lastEnd, zone)}")
        items.take(5).forEachIndexed { idx, ev ->
            val timeLabel = if (ev.allDay) {
                DeviceTimeParser.formatEpochMs(ev.startMs, zone).take(10) + " 全天"
            } else {
                DeviceTimeParser.formatEpochMs(ev.startMs, zone)
            }
            add("日程 ${idx + 1}" to "${ev.title} ($timeLabel)")
        }
        if (items.size > 5) {
            add("其余" to "还有 ${items.size - 5} 条")
        }
    }

    val approved = interactionGate.requestActionApproval(
        title = "批量新建日历日程",
        summary = "请求一次性添加 ${items.size} 条日程",
        details = previewDetails,
        confirmLabel = "全部添加",
        backgroundScope = AgentBackgroundScope.CALENDAR_CREATE,
        approvalScope = "calendar.add",
    )
    if (!approved) {
        return CliResult.error(CliErrorCode.PERMISSION_DENIED, "User declined to batch-create calendar events.")
    }

    val canWriteDirect = ensureOsPermission(
        DeviceOsPermission.CALENDAR_WRITE,
        "批量写入日程需要写入日历权限（系统编辑页不支持批量插入）。",
    )
    if (!canWriteDirect) {
        return osDenied(DeviceOsPermission.CALENDAR_WRITE)
    }

    // In headless background mode, verify remaining quota per event beyond the first approval.
    val headless = coroutineContext[HeadlessBackgroundExecution]
    val created = ArrayList<CalendarWriteResult>(items.size)
    val errors = ArrayList<CalendarBatchError>()
    for ((idx, ev) in items.withIndex()) {
        if (idx > 0 && headless != null && !headless.tryConsumeQuota(AgentBackgroundScope.CALENDAR_CREATE)) {
            errors.add(CalendarBatchError(idx, ev.title, "Exceeded background calendar.create quota per run."))
            continue
        }
        driver.createCalendarEvent(
            title = ev.title,
            startEpochMs = ev.startMs,
            endEpochMs = ev.endMs,
            allDay = ev.allDay,
            location = ev.location,
            description = ev.description,
            calendarId = ev.calendarId,
            reminderMinutes = ev.reminderMinutes,
        ).fold(
            onSuccess = { created.add(it) },
            onFailure = { err -> errors.add(CalendarBatchError(idx, ev.title, err.message ?: "Insert failed")) },
        )
    }

    val summary = CalendarBatchResult(
        total = items.size,
        succeeded = created.size,
        failed = errors.size,
        items = created,
        errors = errors,
    )
    val out = if (parsed.wantsJson) {
        CoreJson.Default.encodeToString(summary)
    } else {
        buildString {
            appendLine("Batch calendar add complete: ${summary.succeeded}/${summary.total} succeeded, ${summary.failed} failed.")
            if (errors.isNotEmpty()) {
                errors.take(10).forEach { e ->
                    appendLine("  - #${e.index} ${e.title}: ${e.error}")
                }
            }
        }.trimEnd()
    }
    return if (created.isEmpty() && errors.isNotEmpty()) {
        CliResult.error(CliErrorCode.UPSTREAM_ERROR, out)
    } else {
        CliResult.ok(out, displaySummary = "批量添加 ${created.size}/${items.size} 条日程")
    }
}
