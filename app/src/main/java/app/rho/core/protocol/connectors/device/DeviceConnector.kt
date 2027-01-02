package app.rho.core.protocol.connectors.device

import app.rho.core.model.ConnectorId
import app.rho.core.model.ConnectorPermission
import app.rho.core.model.CoreJson
import app.rho.core.protocol.cli.CliErrorCode
import app.rho.core.protocol.cli.CliResult
import app.rho.core.protocol.cli.ConnectorCachePolicy
import app.rho.core.protocol.cli.ConnectorExecutionContext
import app.rho.core.protocol.cli.ParsedCliArgs
import app.rho.core.protocol.cli.VirtualCliConnector
import app.rho.core.protocol.cli.isCliHelpInvocation
import app.rho.core.protocol.cli.suggestClosestCommand
import kotlinx.serialization.encodeToString
import java.time.ZoneId

/**
 * Virtual CLI connector exposing Android device capabilities under the `device` prefix.
 * Enforces both connector-level toggles and Android OS runtime permissions, and suspends
 * all write / cross-app operations on [DeviceInteractionGate] for explicit user confirmation.
 */
class DeviceConnector(
    internal val driver: DeviceDriver,
    internal val interactionGate: DeviceInteractionGate = DeviceInteractionGate(),
    internal val nowMs: () -> Long = { System.currentTimeMillis() },
    internal val zoneId: () -> ZoneId = { ZoneId.systemDefault() },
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

    internal fun checkToggle(context: ConnectorExecutionContext, permId: String, label: String): CliResult? {
        if (context.hasPermission(permId)) return null
        return CliResult.error(
            CliErrorCode.PERMISSION_DENIED,
            "Permission \"$label\" is disabled for the device connector. Enable it in Settings -> Connectors -> 本机能力.",
        )
    }

    internal suspend fun ensureOsPermission(permission: DeviceOsPermission, reason: String): Boolean {
        if (driver.isGranted(permission)) return true
        val accepted = interactionGate.requestPermission(listOf(permission), reason)
        if (!accepted) return false
        return driver.isGranted(permission)
    }

    internal fun osDenied(permission: DeviceOsPermission): CliResult = CliResult.error(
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

    companion object {
        internal fun validateOpenUri(rawUri: String): Result<String> = validateDeviceOpenUri(rawUri)
    }
}
