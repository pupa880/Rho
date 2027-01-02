package app.rho.core.protocol.connectors.device

import app.rho.core.model.AgentBackgroundScope
import app.rho.core.model.CoreJson
import app.rho.core.protocol.cli.CliErrorCode
import app.rho.core.protocol.cli.CliResult
import app.rho.core.protocol.cli.ConnectorExecutionContext
import app.rho.core.protocol.cli.HeadlessBackgroundExecution
import app.rho.core.protocol.cli.ParsedCliArgs
import app.rho.core.protocol.cli.isCliHelpInvocation
import kotlinx.serialization.encodeToString
import java.time.Instant
import java.time.temporal.ChronoUnit

internal suspend fun DeviceConnector.handleRemind(args: List<String>, context: ConnectorExecutionContext): CliResult {
    if (isCliHelpInvocation(args)) return CliResult.ok(DeviceCliHelp.group("remind", context)!!)
    val action = args.first().lowercase()
    val rest = args.drop(1)
    return when (action) {
        "list" -> {
            val parsed = ParsedCliArgs.parse(rest, emptySet()).getOrElse {
                return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\n${DeviceCliHelp.leaf("remind", "list")}")
            }
            if (parsed.wantsHelp) return CliResult.ok(DeviceCliHelp.leaf("remind", "list")!!)
            checkToggle(context, DevicePermissionIds.REMINDER_READ, "reminder.read")?.let { return it }
            val views = driver.listReminders()
                .sortedBy { it.triggerAtEpochMs }
                .map(DeviceCliFormatters::toReminderView)
            val out = if (parsed.wantsJson) {
                CoreJson.Default.encodeToString(DeviceListResponse(views))
            } else {
                DeviceCliFormatters.formatReminders(views)
            }
            CliResult.ok(out, displaySummary = "待触发提醒 ${views.size} 条")
        }
        "add" -> {
            val parsed = ParsedCliArgs.parse(
                args = rest,
                valueFlags = setOf("title", "at", "body", "repeat"),
                shortAliases = mapOf("t" to "title", "b" to "body", "r" to "repeat"),
            ).getOrElse {
                return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\n${DeviceCliHelp.leaf("remind", "add")}")
            }
            if (parsed.wantsHelp) return CliResult.ok(DeviceCliHelp.leaf("remind", "add")!!)
            checkToggle(context, DevicePermissionIds.REMINDER_WRITE, "reminder.write")?.let { return it }
            val title = parsed.stringFlag("title")?.trim()?.takeIf { it.isNotEmpty() }
                ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing --title.\n${DeviceCliHelp.leaf("remind", "add")}")
            val rawAt = parsed.stringFlag("at")?.trim()?.takeIf { it.isNotEmpty() }
                ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing --at.\n${DeviceCliHelp.leaf("remind", "add")}")
            val repeat = ReminderRepeat.parse(parsed.stringFlag("repeat"))
                ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Invalid --repeat. Use none, daily, or weekly.")
            val now = nowMs()
            val triggerAt = DeviceTimeParser.parseEpochMs(rawAt, zoneId(), now, allowPast = false).getOrElse {
                return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid --at")
            }
            if (triggerAt <= now) {
                return CliResult.error(CliErrorCode.INVALID_ARGS, "Trigger time must be in the future.")
            }
            val body = parsed.stringFlag("body")?.trim().orEmpty()
            val triggerLabel = DeviceTimeParser.formatEpochMs(triggerAt, zoneId())
            val approved = interactionGate.requestActionApproval(
                title = "创建定时提醒",
                summary = "将在 $triggerLabel 发送本地通知",
                details = buildList {
                    add("标题" to title)
                    if (body.isNotEmpty()) add("内容" to body)
                    add("时间" to triggerLabel)
                    if (repeat != ReminderRepeat.NONE) add("重复" to repeat.cliName)
                },
                backgroundScope = AgentBackgroundScope.REMINDER_CREATE,
                approvalScope = "remind.add",
            )
            if (!approved) return CliResult.error(CliErrorCode.PERMISSION_DENIED, "User declined to create the reminder.")
            if (!ensureOsPermission(DeviceOsPermission.NOTIFICATIONS, "发送本地定时提醒需要通知权限。")) {
                return osDenied(DeviceOsPermission.NOTIFICATIONS)
            }
            driver.scheduleReminder(title, body, triggerAt, repeat).fold(
                onSuccess = { saved ->
                    val view = DeviceCliFormatters.toReminderView(saved)
                    val out = if (parsed.wantsJson) {
                        CoreJson.Default.encodeToString(view)
                    } else {
                        DeviceCliFormatters.formatReminderView(view)
                    }
                    val note = if (saved.exact) "" else "（非精确）"
                    CliResult.ok(out, displaySummary = "已创建提醒$note：$title")
                },
                onFailure = { err -> CliResult.error(CliErrorCode.UPSTREAM_ERROR, err.message ?: "Failed to schedule reminder.") },
            )
        }
        "cancel", "delete", "rm" -> {
            val parsed = ParsedCliArgs.parse(rest, emptySet()).getOrElse {
                return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\n${DeviceCliHelp.leaf("remind", "cancel")}")
            }
            if (parsed.wantsHelp) return CliResult.ok(DeviceCliHelp.leaf("remind", "cancel")!!)
            checkToggle(context, DevicePermissionIds.REMINDER_WRITE, "reminder.write")?.let { return it }
            val targetId = parsed.positionals.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
                ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing reminder ID.\n${DeviceCliHelp.leaf("remind", "cancel")}")
            val existing = driver.listReminders().firstOrNull { it.id == targetId }
            val approved = interactionGate.requestActionApproval(
                title = "取消定时提醒",
                summary = existing?.let { "确定取消提醒「${it.title}」？" } ?: "确定取消提醒 $targetId？",
                details = buildList {
                    add("提醒 ID" to targetId)
                    if (existing != null) add("原定时间" to DeviceTimeParser.formatEpochMs(existing.triggerAtEpochMs, zoneId()))
                },
                confirmLabel = "取消提醒",
                isDestructive = true,
                approvalScope = DeviceApprovalScopes.REMIND_CANCEL,
            )
            if (!approved) return CliResult.error(CliErrorCode.PERMISSION_DENIED, "User declined to cancel the reminder.")
            driver.cancelReminder(targetId).fold(
                onSuccess = { removed ->
                    if (!removed) return CliResult.error(CliErrorCode.NOT_FOUND, "Reminder \"$targetId\" was not found.")
                    val resp = DeviceOkResponse(true, "Reminder cancelled.", targetId)
                    val out = if (parsed.wantsJson) CoreJson.Default.encodeToString(resp) else "Reminder cancelled: $targetId"
                    CliResult.ok(out, displaySummary = "已取消提醒")
                },
                onFailure = { err -> CliResult.error(CliErrorCode.UPSTREAM_ERROR, err.message ?: "Failed to cancel reminder.") },
            )
        }
        else -> CliResult.error(CliErrorCode.UNKNOWN_COMMAND, "Unknown remind subcommand \"$action\". Run `device remind -h`.")
    }
}

internal suspend fun DeviceConnector.handleCalendar(args: List<String>, context: ConnectorExecutionContext): CliResult {
    if (isCliHelpInvocation(args)) return CliResult.ok(DeviceCliHelp.group("calendar", context)!!)
    val action = args.first().lowercase()
    val rest = args.drop(1)
    return when (action) {
        "list" -> handleCalendarList(rest, context)
        "events" -> handleCalendarEvents(rest, context)
        "get", "info" -> handleCalendarGet(rest, context)
        "add", "create" -> handleCalendarAdd(rest, context)
        "batch-add", "batch_add", "bulk-add" -> executeCalendarBatchAdd(
            args = rest,
            context = context,
            driver = driver,
            interactionGate = interactionGate,
            ensureOsPermission = this::ensureOsPermission,
            zoneId = zoneId,
            nowMs = nowMs,
            checkToggle = this::checkToggle,
            osDenied = this::osDenied,
        )
        "update", "edit" -> handleCalendarUpdate(rest, context)
        "delete", "rm" -> handleCalendarDelete(rest, context)
        else -> CliResult.error(CliErrorCode.UNKNOWN_COMMAND, "Unknown calendar subcommand \"$action\". Run `device calendar -h`.")
    }
}

private suspend fun DeviceConnector.handleCalendarList(args: List<String>, context: ConnectorExecutionContext): CliResult {
    val parsed = ParsedCliArgs.parse(args, emptySet()).getOrElse {
        return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\n${DeviceCliHelp.leaf("calendar", "list")}")
    }
    if (parsed.wantsHelp) return CliResult.ok(DeviceCliHelp.leaf("calendar", "list")!!)
    checkToggle(context, DevicePermissionIds.CALENDAR_READ, "calendar.read")?.let { return it }
    if (!ensureOsPermission(DeviceOsPermission.CALENDAR_READ, "查看日历列表需要读取日历权限。")) {
        return osDenied(DeviceOsPermission.CALENDAR_READ)
    }
    return driver.listCalendars().fold(
        onSuccess = { items ->
            val out = if (parsed.wantsJson) {
                CoreJson.Default.encodeToString(DeviceListResponse(items))
            } else {
                DeviceCliFormatters.formatCalendars(items)
            }
            CliResult.ok(out, displaySummary = "共 ${items.size} 个日历")
        },
        onFailure = { err -> CliResult.error(CliErrorCode.UPSTREAM_ERROR, err.message ?: "Failed to list calendars.") },
    )
}

private suspend fun DeviceConnector.handleCalendarEvents(args: List<String>, context: ConnectorExecutionContext): CliResult {
    val parsed = ParsedCliArgs.parse(
        args = args,
        valueFlags = setOf("from", "to", "calendar", "query", "limit"),
        shortAliases = mapOf("c" to "calendar", "q" to "query", "n" to "limit"),
    ).getOrElse {
        return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\n${DeviceCliHelp.leaf("calendar", "events")}")
    }
    if (parsed.wantsHelp) return CliResult.ok(DeviceCliHelp.leaf("calendar", "events")!!)
    checkToggle(context, DevicePermissionIds.CALENDAR_READ, "calendar.read")?.let { return it }
    val zone = zoneId()
    val now = nowMs()
    val defaultStart = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
    val fromMs = parsed.stringFlag("from")?.let {
        DeviceTimeParser.parseEpochMs(it, zone, now).getOrElse { err ->
            return CliResult.error(CliErrorCode.INVALID_ARGS, err.message ?: "Invalid --from")
        }
    } ?: defaultStart
    val toMs = parsed.stringFlag("to")?.let {
        DeviceTimeParser.parseEpochMs(it, zone, now).getOrElse { err ->
            return CliResult.error(CliErrorCode.INVALID_ARGS, err.message ?: "Invalid --to")
        }
    } ?: (fromMs + ChronoUnit.DAYS.duration.toMillis() * 7)
    if (toMs <= fromMs) {
        return CliResult.error(CliErrorCode.INVALID_ARGS, "--to must be later than --from.")
    }
    val calendarId = parsed.stringFlag("calendar")?.let {
        it.toLongOrNull() ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Invalid --calendar ID: $it")
    }
    val limit = parsed.intFlag("limit", default = 15, min = 1, max = 30).getOrElse {
        return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid --limit")
    }
    if (!ensureOsPermission(DeviceOsPermission.CALENDAR_READ, "查询日程需要读取日历权限。")) {
        return osDenied(DeviceOsPermission.CALENDAR_READ)
    }
    return driver.listCalendarEvents(fromMs, toMs, calendarId, parsed.stringFlag("query"), limit).fold(
        onSuccess = { items ->
            val out = if (parsed.wantsJson) {
                CoreJson.Default.encodeToString(DeviceListResponse(items))
            } else {
                DeviceCliFormatters.formatEvents(items)
            }
            CliResult.ok(out, displaySummary = "共 ${items.size} 条日程")
        },
        onFailure = { err -> CliResult.error(CliErrorCode.UPSTREAM_ERROR, err.message ?: "Failed to query events.") },
    )
}

private suspend fun DeviceConnector.handleCalendarGet(args: List<String>, context: ConnectorExecutionContext): CliResult {
    val parsed = ParsedCliArgs.parse(args, emptySet()).getOrElse {
        return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\n${DeviceCliHelp.leaf("calendar", "get")}")
    }
    if (parsed.wantsHelp) return CliResult.ok(DeviceCliHelp.leaf("calendar", "get")!!)
    checkToggle(context, DevicePermissionIds.CALENDAR_READ, "calendar.read")?.let { return it }
    val eventId = parsed.positionals.firstOrNull()?.toLongOrNull()
        ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing or invalid eventId.\n${DeviceCliHelp.leaf("calendar", "get")}")
    if (!ensureOsPermission(DeviceOsPermission.CALENDAR_READ, "查看日程详情需要读取日历权限。")) {
        return osDenied(DeviceOsPermission.CALENDAR_READ)
    }
    return driver.getCalendarEvent(eventId).fold(
        onSuccess = { ev ->
            if (ev == null) return CliResult.error(CliErrorCode.NOT_FOUND, "Calendar event $eventId was not found.")
            val out = if (parsed.wantsJson) CoreJson.Default.encodeToString(ev) else DeviceCliFormatters.formatEventDetail(ev)
            CliResult.ok(out, displaySummary = ev.title)
        },
        onFailure = { err -> CliResult.error(CliErrorCode.UPSTREAM_ERROR, err.message ?: "Failed to read event.") },
    )
}

private suspend fun DeviceConnector.handleCalendarAdd(args: List<String>, context: ConnectorExecutionContext): CliResult {
    val parsed = ParsedCliArgs.parse(
        args = args,
        valueFlags = setOf("title", "start", "end", "location", "desc", "calendar", "remind-min"),
        shortAliases = mapOf("t" to "title", "l" to "location", "d" to "desc", "c" to "calendar"),
        booleanFlags = setOf("help", "h", "json", "all-day"),
    ).getOrElse {
        return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\n${DeviceCliHelp.leaf("calendar", "add")}")
    }
    if (parsed.wantsHelp) return CliResult.ok(DeviceCliHelp.leaf("calendar", "add")!!)
    checkToggle(context, DevicePermissionIds.CALENDAR_WRITE, "calendar.write")?.let { return it }
    val title = parsed.stringFlag("title")?.trim()?.takeIf { it.isNotEmpty() }
        ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing --title.\n${DeviceCliHelp.leaf("calendar", "add")}")
    val rawStart = parsed.stringFlag("start")?.trim()?.takeIf { it.isNotEmpty() }
        ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing --start.\n${DeviceCliHelp.leaf("calendar", "add")}")
    val zone = zoneId()
    val now = nowMs()
    val allDay = "all-day" in parsed.booleanFlags
    val startMs = DeviceTimeParser.parseEpochMs(rawStart, zone, now).getOrElse {
        return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid --start")
    }
    val endMs = parsed.stringFlag("end")?.let {
        DeviceTimeParser.parseEpochMs(it, zone, now).getOrElse { err ->
            return CliResult.error(CliErrorCode.INVALID_ARGS, err.message ?: "Invalid --end")
        }
    } ?: (startMs + if (allDay) 86_400_000L else 3_600_000L)
    if (endMs <= startMs) {
        return CliResult.error(CliErrorCode.INVALID_ARGS, "--end must be later than --start.")
    }
    val location = parsed.stringFlag("location")?.trim()?.takeIf { it.isNotEmpty() }
    val desc = parsed.stringFlag("desc")?.trim()?.takeIf { it.isNotEmpty() }
    val calendarId = parsed.stringFlag("calendar")?.let {
        it.toLongOrNull() ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Invalid --calendar ID: $it")
    }
    val remindMin = parsed.stringFlag("remind-min")?.let {
        it.toIntOrNull()?.takeIf { v -> v in 0..10_080 }
            ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Invalid --remind-min (0..10080).")
    }
    val startLabel = DeviceTimeParser.formatEpochMs(startMs, zone)
    val endLabel = DeviceTimeParser.formatEpochMs(endMs, zone)
    val approved = interactionGate.requestActionApproval(
        title = "新建日历日程",
        summary = "请求添加日程「$title」",
        details = buildList {
            add("标题" to title)
            add("时间" to if (allDay) "${startLabel.take(10)}（全天）" else "$startLabel – $endLabel")
            if (!location.isNullOrBlank()) add("地点" to location)
            if (!desc.isNullOrBlank()) add("备注" to desc)
            if (remindMin != null) add("提前提醒" to "${remindMin} 分钟")
        },
        backgroundScope = AgentBackgroundScope.CALENDAR_CREATE,
        approvalScope = "calendar.add",
    )
    if (!approved) return CliResult.error(CliErrorCode.PERMISSION_DENIED, "User declined to create the calendar event.")

    val canWriteDirect = ensureOsPermission(
        DeviceOsPermission.CALENDAR_WRITE,
        "直接写入日程需要写入日历权限；若暂不授权，将自动改用系统日历编辑页。",
    )
    if (!canWriteDirect && kotlin.coroutines.coroutineContext[HeadlessBackgroundExecution] != null) {
        return osDenied(DeviceOsPermission.CALENDAR_WRITE)
    }
    val writeResult = if (canWriteDirect) {
        driver.createCalendarEvent(title, startMs, endMs, allDay, location, desc, calendarId, remindMin)
    } else {
        driver.openCalendarInsertFallback(title, startMs, endMs, allDay, location, desc)
    }
    return writeResult.fold(
        onSuccess = { res ->
            val out = if (parsed.wantsJson) CoreJson.Default.encodeToString(res) else DeviceCliFormatters.formatCalendarWrite(res)
            val summary = if (res.mode == "intent_fallback") "已打开系统日历编辑页" else "已添加日程：$title"
            CliResult.ok(out, displaySummary = summary)
        },
        onFailure = { err -> CliResult.error(CliErrorCode.UPSTREAM_ERROR, err.message ?: "Failed to create calendar event.") },
    )
}

private suspend fun DeviceConnector.handleCalendarUpdate(args: List<String>, context: ConnectorExecutionContext): CliResult {
    val parsed = ParsedCliArgs.parse(
        args = args,
        valueFlags = setOf("title", "start", "end", "location", "desc"),
        shortAliases = mapOf("t" to "title", "l" to "location", "d" to "desc"),
    ).getOrElse {
        return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\n${DeviceCliHelp.leaf("calendar", "update")}")
    }
    if (parsed.wantsHelp) return CliResult.ok(DeviceCliHelp.leaf("calendar", "update")!!)
    checkToggle(context, DevicePermissionIds.CALENDAR_WRITE, "calendar.write")?.let { return it }
    val eventId = parsed.positionals.firstOrNull()?.toLongOrNull()
        ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing or invalid eventId.\n${DeviceCliHelp.leaf("calendar", "update")}")
    val zone = zoneId()
    val now = nowMs()
    val title = parsed.stringFlag("title")?.trim()
    val startMs = parsed.stringFlag("start")?.let {
        DeviceTimeParser.parseEpochMs(it, zone, now).getOrElse { err ->
            return CliResult.error(CliErrorCode.INVALID_ARGS, err.message ?: "Invalid --start")
        }
    }
    val endMs = parsed.stringFlag("end")?.let {
        DeviceTimeParser.parseEpochMs(it, zone, now).getOrElse { err ->
            return CliResult.error(CliErrorCode.INVALID_ARGS, err.message ?: "Invalid --end")
        }
    }
    val location = parsed.stringFlag("location")?.trim()
    val desc = parsed.stringFlag("desc")?.trim()
    if (title == null && startMs == null && endMs == null && location == null && desc == null) {
        return CliResult.error(CliErrorCode.INVALID_ARGS, "Specify at least one field to update.")
    }
    val approved = interactionGate.requestActionApproval(
        title = "修改日历日程",
        summary = "请求修改日程 ID $eventId",
        details = buildList {
            add("日程 ID" to eventId.toString())
            if (title != null) add("新标题" to title)
            if (startMs != null) add("新开始" to DeviceTimeParser.formatEpochMs(startMs, zone))
            if (endMs != null) add("新结束" to DeviceTimeParser.formatEpochMs(endMs, zone))
            if (location != null) add("新地点" to location)
            if (desc != null) add("新备注" to desc)
        },
        confirmLabel = "保存修改",
        approvalScope = "calendar.update",
    )
    if (!approved) return CliResult.error(CliErrorCode.PERMISSION_DENIED, "User declined to update the calendar event.")
    if (!ensureOsPermission(DeviceOsPermission.CALENDAR_WRITE, "修改日程需要写入日历权限。")) {
        return osDenied(DeviceOsPermission.CALENDAR_WRITE)
    }
    return driver.updateCalendarEvent(eventId, title, startMs, endMs, location, desc).fold(
        onSuccess = { res ->
            val out = if (parsed.wantsJson) CoreJson.Default.encodeToString(res) else DeviceCliFormatters.formatCalendarWrite(res)
            CliResult.ok(out, displaySummary = "已更新日程：$eventId")
        },
        onFailure = { err -> CliResult.error(CliErrorCode.UPSTREAM_ERROR, err.message ?: "Failed to update calendar event.") },
    )
}

private suspend fun DeviceConnector.handleCalendarDelete(args: List<String>, context: ConnectorExecutionContext): CliResult {
    val parsed = ParsedCliArgs.parse(args, emptySet()).getOrElse {
        return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\n${DeviceCliHelp.leaf("calendar", "delete")}")
    }
    if (parsed.wantsHelp) return CliResult.ok(DeviceCliHelp.leaf("calendar", "delete")!!)
    checkToggle(context, DevicePermissionIds.CALENDAR_WRITE, "calendar.write")?.let { return it }
    val eventId = parsed.positionals.firstOrNull()?.toLongOrNull()
        ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing or invalid eventId.\n${DeviceCliHelp.leaf("calendar", "delete")}")
    val existingTitle = if (driver.isGranted(DeviceOsPermission.CALENDAR_READ)) {
        driver.getCalendarEvent(eventId).getOrNull()?.title
    } else {
        null
    }
    val approved = interactionGate.requestActionApproval(
        title = "删除日历日程",
        summary = existingTitle?.let { "确定删除日程「$it」？此操作不可撤销。" } ?: "确定删除日程 ID $eventId？此操作不可撤销。",
        details = listOf("日程 ID" to eventId.toString()),
        confirmLabel = "删除日程",
        isDestructive = true,
        approvalScope = DeviceApprovalScopes.CALENDAR_DELETE,
    )
    if (!approved) return CliResult.error(CliErrorCode.PERMISSION_DENIED, "User declined to delete the calendar event.")
    if (!ensureOsPermission(DeviceOsPermission.CALENDAR_WRITE, "删除日程需要写入日历权限。")) {
        return osDenied(DeviceOsPermission.CALENDAR_WRITE)
    }
    return driver.deleteCalendarEvent(eventId).fold(
        onSuccess = { deleted ->
            if (!deleted) return CliResult.error(CliErrorCode.NOT_FOUND, "Calendar event $eventId was not found.")
            val resp = DeviceOkResponse(true, "Calendar event deleted.", eventId.toString())
            val out = if (parsed.wantsJson) CoreJson.Default.encodeToString(resp) else "Calendar event deleted: $eventId"
            CliResult.ok(out, displaySummary = "已删除日程")
        },
        onFailure = { err -> CliResult.error(CliErrorCode.UPSTREAM_ERROR, err.message ?: "Failed to delete calendar event.") },
    )
}
