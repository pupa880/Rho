package app.rho.core.protocol.connectors.device

import app.rho.core.model.AgentBackgroundScope
import app.rho.core.model.ConnectorId
import app.rho.core.model.ConnectorPermission
import app.rho.core.model.CoreJson
import kotlinx.serialization.encodeToString
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import app.rho.core.protocol.cli.CliErrorCode
import app.rho.core.protocol.cli.CliResult
import app.rho.core.protocol.cli.ConnectorCachePolicy
import app.rho.core.protocol.cli.ConnectorExecutionContext
import app.rho.core.protocol.cli.HeadlessBackgroundExecution
import app.rho.core.protocol.cli.ParsedCliArgs
import app.rho.core.protocol.cli.VirtualCliConnector
import app.rho.core.protocol.cli.isCliHelpInvocation
import app.rho.core.protocol.cli.suggestClosestCommand

/**
 * Virtual CLI connector exposing Android device capabilities under the `device` prefix.
 * Enforces both connector-level toggles and Android OS runtime permissions, and suspends
 * all write / cross-app operations on [DeviceInteractionGate] for explicit user confirmation.
 */
class DeviceConnector(
    private val driver: DeviceDriver,
    private val interactionGate: DeviceInteractionGate = DeviceInteractionGate(),
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val zoneId: () -> ZoneId = { ZoneId.systemDefault() },
) : VirtualCliConnector {

    override val id: ConnectorId = ConnectorId.DEVICE
    override val permissions: List<ConnectorPermission> = DevicePermissionIds.ALL

    override fun quickPrompt(context: ConnectorExecutionContext): String =
        "Local Android time/status, alarms/timers, reminders, calendar, clipboard, coarse location, apps, and cross-app intents (permission/confirmation gated)."

    override fun howItWorksText(): String =
        "本连接器通过统一的虚拟 CLI 工具 `run_command`（命令前缀：`device`）调用本机 Android 系统能力，不执行系统 shell。\n" +
            "所有写入操作与跨应用动作在执行前都会弹出确认框等待您同意；缺少系统权限时也会暂停等待授权（日历写入未授权时可回退为打开系统日历编辑页，精确闹钟未开启时提醒会自动降级并提示可能存在延迟）。"

    /** Never cache live local device state or mutating commands. */
    override fun resolveCachePolicy(args: List<String>, context: ConnectorExecutionContext): ConnectorCachePolicy? = null

    override suspend fun execute(args: List<String>, context: ConnectorExecutionContext): CliResult {
        if (isCliHelpInvocation(args)) {
            return CliResult.ok(DeviceCliHelp.root(context), displaySummary = "查看本机能力帮助")
        }
        val group = args.first().lowercase()
        val rest = args.drop(1)
        return when (group) {
            "time" -> handleTime(rest, context)
            "status" -> handleStatus(rest, context)
            "alarm" -> handleAlarm(rest, context)
            "remind", "reminder" -> handleRemind(rest, context)
            "calendar", "cal" -> handleCalendar(rest, context)
            "clipboard", "clip" -> handleClipboard(rest, context)
            "location", "loc" -> handleLocation(rest, context)
            "apps", "app" -> handleApps(rest, context)
            "open" -> handleOpen(rest, context)
            else -> {
                val hint = suggestClosestCommand(
                    group,
                    listOf("time", "status", "alarm", "remind", "calendar", "clipboard", "location", "apps", "open"),
                )
                val suffix = hint?.let { " Did you mean \"$it\"?" }.orEmpty()
                CliResult.error(CliErrorCode.UNKNOWN_COMMAND, "Unknown subcommand \"$group\".$suffix Run `device -h` for usage.")
            }
        }
    }

    private fun checkToggle(context: ConnectorExecutionContext, permId: String, label: String): CliResult? {
        if (context.hasPermission(permId)) return null
        return CliResult.error(
            CliErrorCode.PERMISSION_DENIED,
            "Permission \"$label\" is disabled for the device connector. Enable it in Settings -> Connectors -> 本机能力.",
        )
    }

    private suspend fun ensureOsPermission(permission: DeviceOsPermission, reason: String): Boolean {
        if (driver.isGranted(permission)) return true
        val accepted = interactionGate.requestPermission(listOf(permission), reason)
        if (!accepted) return false
        return driver.isGranted(permission)
    }

    private fun osDenied(permission: DeviceOsPermission): CliResult = CliResult.error(
        CliErrorCode.PERMISSION_DENIED,
        "Android permission \"${permission.name}\" was not granted. Grant it in Settings -> Connectors -> 本机能力.",
    )

    private fun handleTime(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val parsed = ParsedCliArgs.parse(args, emptySet()).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\n${DeviceCliHelp.leaf("time")}")
        }
        if (parsed.wantsHelp) return CliResult.ok(DeviceCliHelp.leaf("time")!!)
        checkToggle(context, DevicePermissionIds.STATUS_READ, "status.read")?.let { return it }
        val info = driver.getTimeInfo()
        val out = if (parsed.wantsJson) CoreJson.Default.encodeToString(info) else DeviceCliFormatters.formatTime(info)
        return CliResult.ok(out, displaySummary = "本地时间 ${info.localTime}")
    }

    private fun handleStatus(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val parsed = ParsedCliArgs.parse(args, emptySet()).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\n${DeviceCliHelp.leaf("status")}")
        }
        if (parsed.wantsHelp) return CliResult.ok(DeviceCliHelp.leaf("status")!!)
        checkToggle(context, DevicePermissionIds.STATUS_READ, "status.read")?.let { return it }
        val snap = driver.getStatusSnapshot()
        val out = if (parsed.wantsJson) CoreJson.Default.encodeToString(snap) else DeviceCliFormatters.formatStatus(snap)
        return CliResult.ok(out, displaySummary = "设备状态")
    }

    private suspend fun handleAlarm(args: List<String>, context: ConnectorExecutionContext): CliResult {
        if (isCliHelpInvocation(args)) return CliResult.ok(DeviceCliHelp.group("alarm", context)!!)
        val action = args.first().lowercase()
        val rest = args.drop(1)
        return when (action) {
            "set" -> {
                val parsed = ParsedCliArgs.parse(
                    args = rest,
                    valueFlags = setOf("hour", "minute", "label", "days"),
                    shortAliases = mapOf("H" to "hour", "M" to "minute", "l" to "label", "d" to "days"),
                    booleanFlags = setOf("help", "h", "json", "skip-ui"),
                ).getOrElse {
                    return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\n${DeviceCliHelp.leaf("alarm", "set")}")
                }
                if (parsed.wantsHelp) return CliResult.ok(DeviceCliHelp.leaf("alarm", "set")!!)
                checkToggle(context, DevicePermissionIds.ALARM_WRITE, "alarm.write")?.let { return it }
                val hour = parsed.stringFlag("hour")?.toIntOrNull()?.takeIf { it in 0..23 }
                    ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing or invalid --hour (0..23).\n${DeviceCliHelp.leaf("alarm", "set")}")
                val minute = parsed.stringFlag("minute")?.toIntOrNull()?.takeIf { it in 0..59 }
                    ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing or invalid --minute (0..59).\n${DeviceCliHelp.leaf("alarm", "set")}")
                val label = parsed.stringFlag("label")?.trim()?.takeIf { it.isNotEmpty() }
                val daysRaw = parsed.stringFlag("days")
                val days = DeviceTimeParser.parseAlarmDays(daysRaw).getOrElse {
                    return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid --days")
                }
                val skipUi = "skip-ui" in parsed.booleanFlags
                val hhmm = "%02d:%02d".format(hour, minute)
                val details = buildList {
                    add("时间" to hhmm)
                    if (!label.isNullOrBlank()) add("标签" to label)
                    if (!daysRaw.isNullOrBlank()) add("重复" to daysRaw)
                }
                val approved = interactionGate.requestActionApproval(
                    title = "设置闹钟",
                    summary = "请求在系统时钟中创建闹钟 $hhmm",
                    details = details,
                    approvalScope = "alarm.set",
                )
                if (!approved) return CliResult.error(CliErrorCode.PERMISSION_DENIED, "User declined to set the alarm.")
                driver.setAlarm(hour, minute, label, days, skipUi).fold(
                    onSuccess = { res ->
                        val out = if (parsed.wantsJson) CoreJson.Default.encodeToString(res) else res.summary
                        CliResult.ok(out, displaySummary = "已设置闹钟 $hhmm")
                    },
                    onFailure = { err -> CliResult.error(CliErrorCode.UPSTREAM_ERROR, err.message ?: "Failed to set alarm.") },
                )
            }
            "timer" -> {
                val parsed = ParsedCliArgs.parse(
                    args = rest,
                    valueFlags = setOf("seconds", "label"),
                    shortAliases = mapOf("s" to "seconds", "l" to "label"),
                    booleanFlags = setOf("help", "h", "json", "skip-ui"),
                ).getOrElse {
                    return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\n${DeviceCliHelp.leaf("alarm", "timer")}")
                }
                if (parsed.wantsHelp) return CliResult.ok(DeviceCliHelp.leaf("alarm", "timer")!!)
                checkToggle(context, DevicePermissionIds.ALARM_WRITE, "alarm.write")?.let { return it }
                val seconds = parsed.stringFlag("seconds")?.toIntOrNull()?.takeIf { it in 1..86_400 }
                    ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing or invalid --seconds (1..86400).\n${DeviceCliHelp.leaf("alarm", "timer")}")
                val label = parsed.stringFlag("label")?.trim()?.takeIf { it.isNotEmpty() }
                val skipUi = "skip-ui" in parsed.booleanFlags
                val approved = interactionGate.requestActionApproval(
                    title = "设置倒计时",
                    summary = "请求在系统时钟中创建 ${seconds} 秒计时器",
                    details = buildList {
                        add("时长" to "${seconds} 秒")
                        if (!label.isNullOrBlank()) add("标签" to label)
                    },
                    approvalScope = "alarm.timer",
                )
                if (!approved) return CliResult.error(CliErrorCode.PERMISSION_DENIED, "User declined to start the timer.")
                driver.setTimer(seconds, label, skipUi).fold(
                    onSuccess = { res ->
                        val out = if (parsed.wantsJson) CoreJson.Default.encodeToString(res) else res.summary
                        CliResult.ok(out, displaySummary = "已启动 ${seconds}s 计时器")
                    },
                    onFailure = { err -> CliResult.error(CliErrorCode.UPSTREAM_ERROR, err.message ?: "Failed to start timer.") },
                )
            }
            else -> CliResult.error(CliErrorCode.UNKNOWN_COMMAND, "Unknown alarm subcommand \"$action\". Run `device alarm -h`.")
        }
    }

    private suspend fun handleRemind(args: List<String>, context: ConnectorExecutionContext): CliResult {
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

    private suspend fun handleCalendar(args: List<String>, context: ConnectorExecutionContext): CliResult {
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
                ensureOsPermission = ::ensureOsPermission,
                zoneId = zoneId,
                nowMs = nowMs,
                checkToggle = ::checkToggle,
                osDenied = ::osDenied,
            )
            "update", "edit" -> handleCalendarUpdate(rest, context)
            "delete", "rm" -> handleCalendarDelete(rest, context)
            else -> CliResult.error(CliErrorCode.UNKNOWN_COMMAND, "Unknown calendar subcommand \"$action\". Run `device calendar -h`.")
        }
    }

    private suspend fun handleCalendarList(args: List<String>, context: ConnectorExecutionContext): CliResult {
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

    private suspend fun handleCalendarEvents(args: List<String>, context: ConnectorExecutionContext): CliResult {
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

    private suspend fun handleCalendarGet(args: List<String>, context: ConnectorExecutionContext): CliResult {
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

    private suspend fun handleCalendarAdd(args: List<String>, context: ConnectorExecutionContext): CliResult {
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

    private suspend fun handleCalendarUpdate(args: List<String>, context: ConnectorExecutionContext): CliResult {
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

    private suspend fun handleCalendarDelete(args: List<String>, context: ConnectorExecutionContext): CliResult {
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

    private suspend fun handleClipboard(args: List<String>, context: ConnectorExecutionContext): CliResult {
        if (isCliHelpInvocation(args)) return CliResult.ok(DeviceCliHelp.group("clipboard", context)!!)
        val action = args.first().lowercase()
        val rest = args.drop(1)
        return when (action) {
            "read" -> {
                val parsed = ParsedCliArgs.parse(rest, emptySet()).getOrElse {
                    return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\n${DeviceCliHelp.leaf("clipboard", "read")}")
                }
                if (parsed.wantsHelp) return CliResult.ok(DeviceCliHelp.leaf("clipboard", "read")!!)
                checkToggle(context, DevicePermissionIds.CLIPBOARD_READ, "clipboard.read")?.let { return it }
                driver.readClipboard().fold(
                    onSuccess = { res ->
                        val out = if (parsed.wantsJson) CoreJson.Default.encodeToString(res) else DeviceCliFormatters.formatClipboard(res)
                        CliResult.ok(out, displaySummary = if (res.hasText) "已读取剪贴板" else "剪贴板为空")
                    },
                    onFailure = { err -> CliResult.error(CliErrorCode.UPSTREAM_ERROR, err.message ?: "Failed to read clipboard.") },
                )
            }
            "write" -> {
                val parsed = ParsedCliArgs.parse(rest, emptySet()).getOrElse {
                    return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\n${DeviceCliHelp.leaf("clipboard", "write")}")
                }
                if (parsed.wantsHelp) return CliResult.ok(DeviceCliHelp.leaf("clipboard", "write")!!)
                checkToggle(context, DevicePermissionIds.CLIPBOARD_WRITE, "clipboard.write")?.let { return it }
                val text = parsed.positionals.joinToString(" ")
                if (text.isEmpty()) {
                    return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing text to copy.\n${DeviceCliHelp.leaf("clipboard", "write")}")
                }
                val preview = if (text.length > 200) text.take(200) + "…" else text
                val approved = interactionGate.requestActionApproval(
                    title = "写入剪贴板",
                    summary = "请求覆盖当前剪贴板内容（共 ${text.length} 字符）",
                    details = listOf("内容预览" to preview),
                    approvalScope = "clipboard.write",
                )
                if (!approved) return CliResult.error(CliErrorCode.PERMISSION_DENIED, "User declined to write to the clipboard.")
                driver.writeClipboard(text).fold(
                    onSuccess = {
                        val resp = DeviceOkResponse(true, "Copied ${text.length} chars to clipboard.")
                        val out = if (parsed.wantsJson) CoreJson.Default.encodeToString(resp) else resp.message
                        CliResult.ok(out, displaySummary = "已写入剪贴板")
                    },
                    onFailure = { err -> CliResult.error(CliErrorCode.UPSTREAM_ERROR, err.message ?: "Failed to write clipboard.") },
                )
            }
            else -> CliResult.error(CliErrorCode.UNKNOWN_COMMAND, "Unknown clipboard subcommand \"$action\". Run `device clipboard -h`.")
        }
    }

    private suspend fun handleLocation(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val parsed = ParsedCliArgs.parse(args, emptySet()).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\n${DeviceCliHelp.leaf("location")}")
        }
        if (parsed.wantsHelp) return CliResult.ok(DeviceCliHelp.leaf("location")!!)
        checkToggle(context, DevicePermissionIds.LOCATION_READ, "location.read")?.let { return it }
        if (!ensureOsPermission(DeviceOsPermission.LOCATION_COARSE, "获取大约位置需要粗略位置权限。")) {
            return osDenied(DeviceOsPermission.LOCATION_COARSE)
        }
        return driver.getCoarseLocation().fold(
            onSuccess = { info ->
                val out = if (parsed.wantsJson) CoreJson.Default.encodeToString(info) else DeviceCliFormatters.formatLocation(info)
                CliResult.ok(out, displaySummary = "已获取粗略位置")
            },
            onFailure = { err -> CliResult.error(CliErrorCode.UPSTREAM_ERROR, err.message ?: "Failed to get coarse location.") },
        )
    }

    private fun handleApps(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = setOf("query", "limit"),
            shortAliases = mapOf("q" to "query", "n" to "limit"),
        ).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\n${DeviceCliHelp.leaf("apps")}")
        }
        if (parsed.wantsHelp) return CliResult.ok(DeviceCliHelp.leaf("apps")!!)
        checkToggle(context, DevicePermissionIds.APPS_READ, "apps.read")?.let { return it }
        val limit = parsed.intFlag("limit", default = 30, min = 1, max = 100).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid --limit")
        }
        val rawPositional = parsed.positionals.joinToString(" ").trim()
        val query = (parsed.stringFlag("query")
            ?: rawPositional.takeUnless { it.equals("list", ignoreCase = true) || it.equals("ls", ignoreCase = true) })
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        return driver.listInstalledApps(query, limit).fold(
            onSuccess = { items ->
                val out = if (parsed.wantsJson) {
                    CoreJson.Default.encodeToString(DeviceListResponse(items))
                } else {
                    DeviceCliFormatters.formatApps(items)
                }
                CliResult.ok(out, displaySummary = "共 ${items.size} 个应用")
            },
            onFailure = { err -> CliResult.error(CliErrorCode.UPSTREAM_ERROR, err.message ?: "Failed to list installed apps.") },
        )
    }

    private suspend fun handleOpen(args: List<String>, context: ConnectorExecutionContext): CliResult {
        if (isCliHelpInvocation(args)) return CliResult.ok(DeviceCliHelp.group("open", context)!!)
        val action = args.first().lowercase()
        val rest = args.drop(1)
        return when (action) {
            "app" -> {
                val parsed = ParsedCliArgs.parse(rest, emptySet()).getOrElse {
                    return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\n${DeviceCliHelp.leaf("open", "app")}")
                }
                if (parsed.wantsHelp) return CliResult.ok(DeviceCliHelp.leaf("open", "app")!!)
                checkToggle(context, DevicePermissionIds.OPEN_ACTION, "open.action")?.let { return it }
                val pkg = parsed.positionals.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing package name.\n${DeviceCliHelp.leaf("open", "app")}")
                val appLabel = driver.listInstalledApps(pkg, 5).getOrNull()
                    ?.firstOrNull { it.packageName.equals(pkg, ignoreCase = true) }
                    ?.label
                val approved = interactionGate.requestActionApproval(
                    title = "打开应用",
                    summary = appLabel?.let { "请求打开「$it」" } ?: "请求打开应用 $pkg",
                    details = buildList {
                        if (appLabel != null) add("应用" to appLabel)
                        add("包名" to pkg)
                    },
                    approvalScope = DeviceApprovalScopes.OPEN_APP,
                )
                if (!approved) return CliResult.error(CliErrorCode.PERMISSION_DENIED, "User declined to open the app.")
                finishOpenResult(driver.openApp(pkg), parsed.wantsJson, appLabel?.let { "已打开 $it" } ?: "已打开应用")
            }
            "uri", "url", "link" -> {
                val parsed = ParsedCliArgs.parse(
                    args = rest,
                    valueFlags = setOf("package"),
                    shortAliases = mapOf("p" to "package"),
                ).getOrElse {
                    return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\n${DeviceCliHelp.leaf("open", "uri")}")
                }
                if (parsed.wantsHelp) return CliResult.ok(DeviceCliHelp.leaf("open", "uri")!!)
                checkToggle(context, DevicePermissionIds.OPEN_ACTION, "open.action")?.let { return it }
                val rawUri = parsed.positionals.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing URI.\n${DeviceCliHelp.leaf("open", "uri")}")
                validateOpenUri(rawUri).onFailure { err ->
                    return CliResult.error(CliErrorCode.INVALID_ARGS, err.message ?: "Invalid URI.")
                }
                val targetPkg = parsed.stringFlag("package")?.trim()?.takeIf { it.isNotEmpty() }
                val appLabel = targetPkg?.let { pkg ->
                    driver.listInstalledApps(pkg, 5).getOrNull()
                        ?.firstOrNull { it.packageName.equals(pkg, ignoreCase = true) }
                        ?.label
                }
                val approved = interactionGate.requestActionApproval(
                    title = "打开链接 / 深链",
                    summary = appLabel?.let { "请求通过「$it」打开链接" } ?: "请求打开外部链接或应用内页面",
                    details = buildList {
                        add("URI" to rawUri)
                        if (targetPkg != null) {
                            add("目标应用" to if (appLabel != null) "$appLabel ($targetPkg)" else targetPkg)
                        }
                    },
                    approvalScope = DeviceApprovalScopes.OPEN_URI,
                )
                if (!approved) return CliResult.error(CliErrorCode.PERMISSION_DENIED, "User declined to open the URI.")
                finishOpenResult(driver.openUri(rawUri, targetPkg), parsed.wantsJson, "已打开链接")
            }
            "map" -> {
                val parsed = ParsedCliArgs.parse(
                    args = rest,
                    valueFlags = setOf("query", "lat", "lon", "label"),
                    shortAliases = mapOf("q" to "query", "l" to "label"),
                ).getOrElse {
                    return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\n${DeviceCliHelp.leaf("open", "map")}")
                }
                if (parsed.wantsHelp) return CliResult.ok(DeviceCliHelp.leaf("open", "map")!!)
                checkToggle(context, DevicePermissionIds.OPEN_ACTION, "open.action")?.let { return it }
                val query = parsed.stringFlag("query")?.trim()?.takeIf { it.isNotEmpty() }
                val lat = parsed.stringFlag("lat")?.toDoubleOrNull()
                val lon = parsed.stringFlag("lon")?.toDoubleOrNull()
                val label = parsed.stringFlag("label")?.trim()?.takeIf { it.isNotEmpty() }
                if (query == null && (lat == null || lon == null)) {
                    return CliResult.error(CliErrorCode.INVALID_ARGS, "Provide --query or both --lat and --lon.")
                }
                val approved = interactionGate.requestActionApproval(
                    title = "打开地图",
                    summary = "请求打开地图应用",
                    details = buildList {
                        if (query != null) add("搜索" to query)
                        if (lat != null && lon != null) add("坐标" to "$lat, $lon")
                        if (label != null) add("标注" to label)
                    },
                    approvalScope = DeviceApprovalScopes.OPEN_MAP,
                )
                if (!approved) return CliResult.error(CliErrorCode.PERMISSION_DENIED, "User declined to open maps.")
                finishOpenResult(driver.openMap(query, lat, lon, label), parsed.wantsJson, "已打开地图")
            }
            "dial" -> {
                val parsed = ParsedCliArgs.parse(rest, emptySet()).getOrElse {
                    return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\n${DeviceCliHelp.leaf("open", "dial")}")
                }
                if (parsed.wantsHelp) return CliResult.ok(DeviceCliHelp.leaf("open", "dial")!!)
                checkToggle(context, DevicePermissionIds.OPEN_ACTION, "open.action")?.let { return it }
                val phone = parsed.positionals.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing phone number.\n${DeviceCliHelp.leaf("open", "dial")}")
                val approved = interactionGate.requestActionApproval(
                    title = "打开拨号盘",
                    summary = "将预填号码（不会直接拨出）",
                    details = listOf("号码" to phone),
                    approvalScope = DeviceApprovalScopes.OPEN_DIAL,
                )
                if (!approved) return CliResult.error(CliErrorCode.PERMISSION_DENIED, "User declined to open the dialer.")
                finishOpenResult(driver.openDialer(phone), parsed.wantsJson, "已打开拨号盘")
            }
            "sms" -> {
                val parsed = ParsedCliArgs.parse(
                    args = rest,
                    valueFlags = setOf("body"),
                    shortAliases = mapOf("b" to "body"),
                ).getOrElse {
                    return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\n${DeviceCliHelp.leaf("open", "sms")}")
                }
                if (parsed.wantsHelp) return CliResult.ok(DeviceCliHelp.leaf("open", "sms")!!)
                checkToggle(context, DevicePermissionIds.OPEN_ACTION, "open.action")?.let { return it }
                val phone = parsed.positionals.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing phone number.\n${DeviceCliHelp.leaf("open", "sms")}")
                val body = parsed.stringFlag("body")?.trim()
                val approved = interactionGate.requestActionApproval(
                    title = "打开短信草稿",
                    summary = "将打开短信应用（不会自动发送）",
                    details = buildList {
                        add("收件人" to phone)
                        if (!body.isNullOrEmpty()) add("内容" to body)
                    },
                    approvalScope = DeviceApprovalScopes.OPEN_SMS,
                )
                if (!approved) return CliResult.error(CliErrorCode.PERMISSION_DENIED, "User declined to open the SMS composer.")
                finishOpenResult(driver.openSmsDraft(phone, body), parsed.wantsJson, "已打开短信草稿")
            }
            "share" -> {
                val parsed = ParsedCliArgs.parse(
                    args = rest,
                    valueFlags = setOf("title"),
                    shortAliases = mapOf("t" to "title"),
                ).getOrElse {
                    return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\n${DeviceCliHelp.leaf("open", "share")}")
                }
                if (parsed.wantsHelp) return CliResult.ok(DeviceCliHelp.leaf("open", "share")!!)
                checkToggle(context, DevicePermissionIds.OPEN_ACTION, "open.action")?.let { return it }
                val text = parsed.positionals.joinToString(" ")
                if (text.isEmpty()) return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing text to share.")
                val title = parsed.stringFlag("title")?.trim()?.takeIf { it.isNotEmpty() }
                val preview = if (text.length > 200) text.take(200) + "…" else text
                val approved = interactionGate.requestActionApproval(
                    title = "打开系统分享",
                    summary = "请求分享文本到其他应用",
                    details = listOf("内容预览" to preview),
                    approvalScope = DeviceApprovalScopes.OPEN_SHARE,
                )
                if (!approved) return CliResult.error(CliErrorCode.PERMISSION_DENIED, "User declined to share text.")
                finishOpenResult(driver.shareText(text, title), parsed.wantsJson, "已打开分享面板")
            }
            "settings" -> {
                val parsed = ParsedCliArgs.parse(rest, emptySet()).getOrElse {
                    return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\n${DeviceCliHelp.leaf("open", "settings")}")
                }
                if (parsed.wantsHelp) return CliResult.ok(DeviceCliHelp.leaf("open", "settings")!!)
                checkToggle(context, DevicePermissionIds.OPEN_ACTION, "open.action")?.let { return it }
                val target = parsed.positionals.firstOrNull()?.trim()?.lowercase().orEmpty().ifBlank { "app" }
                val approved = interactionGate.requestActionApproval(
                    title = "打开系统设置",
                    summary = "请求跳转到系统设置页面：$target",
                    approvalScope = DeviceApprovalScopes.OPEN_SETTINGS,
                )
                if (!approved) return CliResult.error(CliErrorCode.PERMISSION_DENIED, "User declined to open settings.")
                finishOpenResult(driver.openSettings(target), parsed.wantsJson, "已打开设置页面")
            }
            else -> CliResult.error(CliErrorCode.UNKNOWN_COMMAND, "Unknown open subcommand \"$action\". Run `device open -h`.")
        }
    }

    private fun finishOpenResult(result: Result<String>, wantsJson: Boolean, summary: String): CliResult =
        result.fold(
            onSuccess = { msg ->
                val out = if (wantsJson) CoreJson.Default.encodeToString(DeviceOkResponse(true, msg)) else msg
                CliResult.ok(out, displaySummary = summary)
            },
            onFailure = { err -> CliResult.error(CliErrorCode.UPSTREAM_ERROR, err.message ?: "Failed to launch intent.") },
        )

    companion object {
        private val SCHEME_RE = Regex("""^([a-zA-Z][a-zA-Z0-9+.-]*):""")
        private val BLOCKED_SCHEMES = setOf("file", "content", "intent", "javascript", "data", "android-app")

        internal fun validateOpenUri(rawUri: String): Result<String> = runCatching {
            val match = SCHEME_RE.find(rawUri)
                ?: throw IllegalArgumentException("URI must include a valid scheme (e.g. https:// or bilibili://).")
            val scheme = match.groupValues[1].lowercase()
            if (scheme in BLOCKED_SCHEMES) {
                throw IllegalArgumentException("URI scheme \"$scheme:\" is blocked for security reasons.")
            }
            val rest = rawUri.substring(match.value.length)
            if (rest.isBlank()) {
                throw IllegalArgumentException("URI is missing a target path after \"$scheme:\".")
            }
            scheme
        }
    }
}
