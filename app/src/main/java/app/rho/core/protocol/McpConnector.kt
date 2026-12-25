package app.rho.core.protocol

import app.rho.core.model.ConnectorId
import app.rho.core.model.ConnectorPermission
import app.rho.core.model.CoreJson
import app.rho.core.model.McpServerConfig
import app.rho.core.model.McpServerSecret
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject

/**
 * Custom remote MCP virtual CLI connector (`mcp`).
 * Exposes progressive discovery over user-configured MCP servers:
 * - `mcp list`
 * - `mcp <alias> list [--refresh]`
 * - `mcp <alias> schema <tool>`
 * - `mcp <alias> call <tool> '<json>'`
 */
class McpConnector(
    private val mcpClient: McpClient,
    private val serversProvider: () -> List<McpServerConfig>,
    private val secretProvider: (String) -> McpServerSecret?,
) : VirtualCliConnector {

    override val id: ConnectorId = ConnectorId.MCP

    override val permissions: List<ConnectorPermission> = listOf(
        ConnectorPermission(
            id = PERM_LIST,
            label = "查看服务器与工具",
            description = "列出已启用的 MCP 服务器、工具清单与参数 Schema",
            groupId = GROUP_MCP,
            groupLabel = "MCP 工具",
        ),
        ConnectorPermission(
            id = PERM_CALL,
            label = "调用工具",
            description = "调用自定义 MCP 服务器暴露的工具",
            groupId = GROUP_MCP,
            groupLabel = "MCP 工具",
        ),
    )

    override fun howItWorksText(): String = buildString {
        appendLine("MCP 连接器通过统一的虚拟 CLI 工具 `run_command`（命令前缀：`mcp`）连接你自定义的远程 MCP 服务器（优先 Streamable HTTP，自动兼容旧版 HTTP+SSE）。")
        appendLine()
        appendLine("命令用法：")
        appendLine("• mcp list — 列出已启用的 MCP 服务器")
        appendLine("• mcp <alias> list [--refresh] — 列出服务器工具")
        appendLine("• mcp <alias> schema <tool> — 查看工具完整参数 Schema")
        appendLine("• mcp <alias> call <tool> '<json>' — 调用工具")
        appendLine()
        append("鉴权 Token / Header 仅在本地加密保存并在请求时注入，不会发送给模型。工具返回的截图不会自动送入视觉通道。")
    }

    override fun quickPrompt(context: ConnectorExecutionContext): String {
        val enabledServers = serversProvider().filter { it.enabled }
        return if (enabledServers.isEmpty()) {
            "MCP tool servers (none configured)."
        } else {
            "MCP tool servers (${enabledServers.size}): ${enabledServers.joinToString(", ") { "`${it.alias}`" }}."
        }
    }

    override suspend fun execute(args: List<String>, context: ConnectorExecutionContext): CliResult {
        if (args.isEmpty() || args.first() == "-h" || args.first() == "--help" || args.first() == "help") {
            return CliResult.ok(formatHelp(context), displaySummary = "查看 MCP 命令帮助")
        }

        val first = args.first()
        if (first.equals("list", ignoreCase = true) || first.equals("ls", ignoreCase = true) || first.equals("servers", ignoreCase = true)) {
            if (args.drop(1).any { it == "-h" || it == "--help" }) {
                return CliResult.ok("Usage: mcp list [--json]\nFlags:\n  --json  Return [{id, alias, name, url, transport, enabled, disabledTools, updatedAt}]")
            }
            if (!context.hasPermission(PERM_LIST)) return denied(PERM_LIST)
            return handleServerList(args.drop(1))
        }

        val alias = first
        val servers = serversProvider().filter { it.enabled }
        val server = servers.firstOrNull { it.alias.equals(alias, ignoreCase = true) }
            ?: run {
                val hint = suggestClosestCommand(alias, servers.map { it.alias })
                val available = if (servers.isEmpty()) "No MCP servers are enabled." else "Available aliases: ${servers.joinToString(", ") { it.alias }}"
                val hintText = if (hint != null) " Did you mean `$hint`?" else ""
                return CliResult.error(CliErrorCode.NOT_FOUND, "Enabled MCP server \"$alias\" not found.$hintText $available")
            }

        val action = args.getOrNull(1)?.lowercase()
            ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Usage: mcp ${server.alias} <list|schema|call> ...")
        if (action == "-h" || action == "--help" || action == "help") {
            return CliResult.ok(formatHelp(context))
        }
        val rest = args.drop(2)

        return when (action) {
            "list", "ls", "tools" -> handleToolsList(server, rest, context)
            "schema", "info", "describe" -> handleSchema(server, rest, context)
            "call", "run", "invoke" -> handleCall(server, rest, context)
            else -> {
                val hint = suggestClosestCommand(action, listOf("list", "schema", "call"))
                val suffix = if (hint != null) " Did you mean `$hint`?" else ""
                CliResult.error(CliErrorCode.UNKNOWN_COMMAND, "Unknown MCP action \"$action\".$suffix Use list | schema | call.")
            }
        }
    }

    private fun handleServerList(args: List<String>): CliResult {
        val wantJson = args.any { it == "--json" }
        val servers = serversProvider().filter { it.enabled }
        if (servers.isEmpty()) {
            return CliResult.ok("当前没有已启用的 MCP 服务器。请在「设置 → 连接器 → MCP」中添加。", displaySummary = "MCP 服务器列表（0）")
        }
        if (wantJson) {
            val out = CoreJson.Default.encodeToString(servers)
            return CliResult.ok(out, displaySummary = "MCP 服务器列表（${servers.size}）")
        }
        val text = buildString {
            appendLine("已启用的 MCP 服务器（共 ${servers.size} 个）：")
            servers.forEachIndexed { idx, s ->
                val cached = mcpClient.getCachedTools(s.id)
                val toolCount = if (cached != null) {
                    val active = cached.count { it.name !in s.disabledTools }
                    "${active}个工具"
                } else {
                    "未加载工具"
                }
                appendLine("${idx + 1}. [${s.alias}] ${s.name} | $toolCount | ${s.transport.name}")
            }
            append("提示：查看工具 -> mcp <alias> list；查看参数 -> mcp <alias> schema <tool>")
        }
        return CliResult.ok(text, displaySummary = "MCP 服务器列表（${servers.size}）")
    }

    private suspend fun handleToolsList(
        server: McpServerConfig,
        args: List<String>,
        context: ConnectorExecutionContext,
    ): CliResult {
        if (!context.hasPermission(PERM_LIST)) return denied(PERM_LIST)
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = emptySet(),
            booleanFlags = setOf("help", "h", "json", "refresh"),
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid args") }
        if (parsed.wantsHelp) {
            return CliResult.ok("Usage: mcp ${server.alias} list [--refresh] [--json]\nFlags:\n  --refresh  Reload tool list from server\n  --json     Return [{name, description, inputSchemaJson}]")
        }
        val forceRefresh = "refresh" in parsed.booleanFlags
        return mcpClient.listTools(server, secretProvider(server.id), forceRefresh).fold(
            onSuccess = { allTools ->
                val tools = allTools.filter { it.name !in server.disabledTools }
                if (parsed.wantsJson) {
                    return@fold CliResult.ok(
                        CoreJson.Default.encodeToString(tools),
                        displaySummary = "${server.alias} 工具列表（${tools.size}）",
                    )
                }
                if (tools.isEmpty()) {
                    return@fold CliResult.ok("MCP 服务器「${server.alias}」当前没有可用工具。", displaySummary = "${server.alias}（0 工具）")
                }
                val text = buildString {
                    appendLine("MCP「${server.name}」(${server.alias}) 工具列表（共 ${tools.size} 个）：")
                    tools.forEachIndexed { idx, t ->
                        val desc = t.description.replace('\n', ' ').trim().take(120)
                        appendLine("${idx + 1}. ${t.name}${if (desc.isNotBlank()) " — $desc" else ""}")
                    }
                    append("提示：查看参数 Schema -> mcp ${server.alias} schema <tool>；调用 -> mcp ${server.alias} call <tool> '<json>'")
                }
                CliResult.ok(text, displaySummary = "${server.alias} 工具列表（${tools.size}）")
            },
            onFailure = { err -> mapError(err) },
        )
    }

    private suspend fun handleSchema(
        server: McpServerConfig,
        args: List<String>,
        context: ConnectorExecutionContext,
    ): CliResult {
        if (args.any { it == "-h" || it == "--help" }) {
            return CliResult.ok("Usage: mcp ${server.alias} schema <tool>")
        }
        if (!context.hasPermission(PERM_LIST)) return denied(PERM_LIST)
        val toolName = args.firstOrNull { !it.startsWith("-") }?.trim()
            ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Usage: mcp ${server.alias} schema <tool>")
        return mcpClient.listTools(server, secretProvider(server.id), forceRefresh = false).fold(
            onSuccess = { allTools ->
                val tool = allTools.firstOrNull { it.name == toolName && it.name !in server.disabledTools }
                    ?: return@fold CliResult.error(
                        CliErrorCode.NOT_FOUND,
                        "Enabled tool \"$toolName\" not found on MCP server \"${server.alias}\".",
                    )
                val out = buildString {
                    appendLine("工具：${server.alias}.${tool.name}")
                    if (tool.description.isNotBlank()) appendLine("说明：${tool.description}")
                    appendLine("inputSchema:")
                    append(tool.inputSchemaJson)
                }
                CliResult.ok(out, displaySummary = "查看 ${server.alias}.${tool.name} Schema")
            },
            onFailure = { err -> mapError(err) },
        )
    }

    private suspend fun handleCall(
        server: McpServerConfig,
        args: List<String>,
        context: ConnectorExecutionContext,
    ): CliResult {
        if (args.any { it == "-h" || it == "--help" }) {
            return CliResult.ok("Usage: mcp ${server.alias} call <tool> '<json_args>'\nFlags:\n  --args <json>  Pass tool arguments JSON object explicitly")
        }
        if (!context.hasPermission(PERM_CALL)) return denied(PERM_CALL)
        val toolName = args.firstOrNull()?.trim()
            ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Usage: mcp ${server.alias} call <tool> '<json_args>'")
        if (toolName in server.disabledTools) {
            return CliResult.error(CliErrorCode.PERMISSION_DENIED, "Tool \"$toolName\" is disabled by the user in settings.")
        }
        val tail = args.drop(1)
        val rawJson = when {
            tail.isEmpty() -> "{}"
            tail.first() == "--args" -> tail.drop(1).joinToString(" ").ifBlank { "{}" }
            tail.first().startsWith("--args=") -> tail.first().substringAfter('=').ifBlank { "{}" }
            else -> tail.joinToString(" ").trim()
        }
        val arguments = CoreJson.parseObjectOrNull(rawJson)
            ?: return CliResult.error(
                CliErrorCode.INVALID_ARGS,
                "Tool arguments must be a valid JSON object, e.g. mcp ${server.alias} call $toolName '{\"key\":\"value\"}'",
            )
        return mcpClient.callTool(server, secretProvider(server.id), toolName, arguments).fold(
            onSuccess = { output ->
                val bounded = if (output.length > MAX_OUTPUT_CHARS) {
                    output.take(MAX_OUTPUT_CHARS) + "\n…（输出已截断，原长 ${output.length} 字符）"
                } else {
                    output
                }
                CliResult.ok(bounded, displaySummary = "调用 ${server.alias}.$toolName")
            },
            onFailure = { err -> mapError(err) },
        )
    }

    private fun denied(permId: String): CliResult = CliResult.error(
        CliErrorCode.PERMISSION_DENIED,
        "Permission \"$permId\" is disabled for MCP connector. Ask the user to enable it in Settings → Connectors → MCP.",
    )

    private fun mapError(err: Throwable): CliResult = when (err) {
        is McpException -> CliResult.error(CliErrorCode.UPSTREAM_ERROR, "${err.message} (code=${err.code})")
        else -> CliResult.error(CliErrorCode.UPSTREAM_ERROR, err.message ?: "MCP request failed.")
    }

    private fun formatHelp(context: ConnectorExecutionContext): String = buildString {
        appendLine("mcp — Custom MCP tool servers")
        appendLine("Commands:")
        appendLine("  mcp list                    [${cliPermissionTag(context, PERM_LIST)}] List enabled servers")
        appendLine("  mcp <alias> list            [${cliPermissionTag(context, PERM_LIST)}] List tools on a server")
        appendLine("  mcp <alias> schema <tool>   [${cliPermissionTag(context, PERM_LIST)}] Inspect tool input schema")
        appendLine("  mcp <alias> call <tool>     [${cliPermissionTag(context, PERM_CALL)}] Invoke a tool")
        append("Detailed flags and output schema: mcp <command> -h")
    }

    companion object {
        const val GROUP_MCP = "mcp"
        const val PERM_LIST = "list"
        const val PERM_CALL = "call"
        private const val MAX_OUTPUT_CHARS = 16_000
    }
}
