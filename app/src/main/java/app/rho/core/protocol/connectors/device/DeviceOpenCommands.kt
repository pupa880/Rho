package app.rho.core.protocol.connectors.device

import app.rho.core.model.CoreJson
import app.rho.core.protocol.cli.CliErrorCode
import app.rho.core.protocol.cli.CliResult
import app.rho.core.protocol.cli.ConnectorExecutionContext
import app.rho.core.protocol.cli.ParsedCliArgs
import app.rho.core.protocol.cli.isCliHelpInvocation
import kotlinx.serialization.encodeToString

private val OPEN_URI_SCHEME_RE = Regex("""^([a-zA-Z][a-zA-Z0-9+.-]*):""")
private val BLOCKED_OPEN_URI_SCHEMES = setOf("file", "content", "intent", "javascript", "data", "android-app")

internal fun validateDeviceOpenUri(rawUri: String): Result<String> = runCatching {
    val match = OPEN_URI_SCHEME_RE.find(rawUri)
        ?: throw IllegalArgumentException("URI must include a valid scheme (e.g. https:// or bilibili://).")
    val scheme = match.groupValues[1].lowercase()
    if (scheme in BLOCKED_OPEN_URI_SCHEMES) {
        throw IllegalArgumentException("URI scheme \"$scheme:\" is blocked for security reasons.")
    }
    val rest = rawUri.substring(match.value.length)
    if (rest.isBlank()) {
        throw IllegalArgumentException("URI is missing a target path after \"$scheme:\".")
    }
    scheme
}

internal suspend fun DeviceConnector.handleOpen(args: List<String>, context: ConnectorExecutionContext): CliResult {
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
            validateDeviceOpenUri(rawUri).onFailure { err ->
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
