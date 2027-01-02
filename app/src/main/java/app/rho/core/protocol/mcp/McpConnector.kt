package app.rho.core.protocol.mcp

import app.rho.core.model.ConnectorId
import app.rho.core.model.ConnectorPermission
import app.rho.core.model.CoreJson
import app.rho.core.model.McpServerConfig
import app.rho.core.model.McpServerSecret
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.ByteArrayInputStream
import java.util.UUID
import app.rho.core.protocol.cli.CliErrorCode
import app.rho.core.protocol.cli.CliMediaImage
import app.rho.core.protocol.cli.CliResult
import app.rho.core.protocol.cli.ConnectorExecutionContext
import app.rho.core.protocol.cli.ParsedCliArgs
import app.rho.core.protocol.cli.VirtualCliConnector
import app.rho.core.protocol.cli.cliPermissionTag
import app.rho.core.protocol.cli.suggestClosestCommand
import app.rho.core.protocol.workspace.WorkspaceFs

/**
 * Custom remote MCP virtual CLI connector (`mcp`).
 * Exposes progressive discovery over user-configured MCP servers:
 * - `mcp list`
 * - `mcp <alias> list [--refresh]`
 * - `mcp <alias> schema <tool>`
 * - `mcp <alias> call <tool> '<json>'`
 * - `mcp <alias> resources`
 * - `mcp <alias> read <uri>`
 * - `mcp <alias> prompts`
 * - `mcp <alias> prompt <name> ['<json>']`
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
            label = "查看服务器与能力",
            description = "列出已启用的 MCP 服务器、工具清单、Schema、资源与提示词模板",
            groupId = GROUP_MCP,
            groupLabel = "MCP 工具",
        ),
        ConnectorPermission(
            id = PERM_CALL,
            label = "调用工具与读取资源",
            description = "调用自定义 MCP 服务器暴露的工具、读取资源与渲染提示词",
            groupId = GROUP_MCP,
            groupLabel = "MCP 工具",
        ),
    )

    override fun howItWorksText(): String = buildString {
        appendLine("MCP 连接器基于官方 Kotlin MCP SDK，通过虚拟 CLI 工具 `run_command`（命令前缀：`mcp`）连接你自定义的远程 MCP 服务器（优先 Streamable HTTP，自动兼容旧版 HTTP+SSE）。")
        appendLine()
        appendLine("命令用法：")
        appendLine("• mcp list — 列出已启用的 MCP 服务器")
        appendLine("• mcp <alias> list [--refresh] — 列出服务器工具")
        appendLine("• mcp <alias> schema <tool> — 查看工具参数 Schema")
        appendLine("• mcp <alias> call <tool> '<json>' — 调用工具")
        appendLine("• mcp <alias> resources / read <uri> — 列出或读取服务器资源")
        appendLine("• mcp <alias> prompts / prompt <name> ['<json>'] — 列出或获取提示词模板")
        appendLine()
        append("鉴权 Token / Header 仅在本地加密保存并在请求时注入，不会发送给模型。工具返回的图片会自动接入视觉通道并在开启工作区时落盘；音频与二进制资源在开启工作区时自动保存为文件。")
    }

    override fun quickPrompt(context: ConnectorExecutionContext): String {
        val enabledServers = serversProvider().filter { it.enabled }
        return if (enabledServers.isEmpty()) {
            "MCP servers (none configured)."
        } else {
            "MCP servers (${enabledServers.size}): ${enabledServers.joinToString(", ") { "`${it.alias}`" }}."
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
            ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Usage: mcp ${server.alias} <list|schema|call|resources|read|prompts|prompt> ...")
        if (action == "-h" || action == "--help" || action == "help") {
            return CliResult.ok(formatHelp(context))
        }
        val rest = args.drop(2)

        return when (action) {
            "list", "ls", "tools" -> handleToolsList(server, rest, context)
            "schema", "info", "describe" -> handleSchema(server, rest, context)
            "call", "run", "invoke" -> handleCall(server, rest, context)
            "resources", "res" -> handleResourcesList(server, rest, context)
            "read", "resource" -> handleReadResource(server, rest, context)
            "prompts" -> handlePromptsList(server, rest, context)
            "prompt" -> handleGetPrompt(server, rest, context)
            else -> {
                val hint = suggestClosestCommand(action, listOf("list", "schema", "call", "resources", "read", "prompts", "prompt"))
                val suffix = if (hint != null) " Did you mean `$hint`?" else ""
                CliResult.error(CliErrorCode.UNKNOWN_COMMAND, "Unknown MCP action \"$action\".$suffix Use list | schema | call | resources | read | prompts | prompt.")
            }
        }
    }

    private fun handleServerList(args: List<String>): CliResult {
        val wantJson = args.any { it == "--json" }
        val servers = serversProvider().filter { it.enabled }
        if (servers.isEmpty()) {
            return CliResult.ok("No enabled MCP servers configured.", displaySummary = "MCP 服务器列表（0）")
        }
        if (wantJson) {
            val out = CoreJson.Default.encodeToString(servers)
            return CliResult.ok(out, displaySummary = "MCP 服务器列表（${servers.size}）")
        }
        val text = buildString {
            appendLine("Enabled MCP servers (${servers.size}):")
            servers.forEachIndexed { idx, s ->
                val cached = mcpClient.getCachedTools(s.id)
                val toolCount = if (cached != null) {
                    val active = cached.count { it.name !in s.disabledTools }
                    "$active tools"
                } else {
                    "tools not loaded"
                }
                appendLine("${idx + 1}. [${s.alias}] ${s.name} | $toolCount | ${s.transport.name}")
            }
        }.trimEnd()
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
            return CliResult.ok("Usage: mcp ${server.alias} list [--refresh] [--json]\nFlags:\n  --refresh  Reload tool list from server\n  --json     Return [{name, description, inputSchemaJson, outputSchemaJson}]")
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
                    return@fold CliResult.ok("MCP server \"${server.alias}\" has no enabled tools.", displaySummary = "${server.alias}（0 工具）")
                }
                val text = buildString {
                    appendLine("MCP \"${server.name}\" (${server.alias}) tools (${tools.size}):")
                    tools.forEachIndexed { idx, t ->
                        val desc = t.description.replace('\n', ' ').trim().take(140)
                        appendLine("${idx + 1}. ${t.name}${if (desc.isNotBlank()) " — $desc" else ""}")
                    }
                }.trimEnd()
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
                    appendLine("tool: ${server.alias}.${tool.name}")
                    if (tool.description.isNotBlank()) appendLine("description: ${tool.description}")
                    appendLine("inputSchema:")
                    append(tool.inputSchemaJson)
                    tool.outputSchemaJson?.takeIf { it.isNotBlank() }?.let {
                        appendLine()
                        appendLine("outputSchema:")
                        append(it)
                    }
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
        val rawJson = extractJsonArgsTail(args.drop(1))
        val arguments = CoreJson.parseObjectOrNull(rawJson)
            ?: return CliResult.error(
                CliErrorCode.INVALID_ARGS,
                "Tool arguments must be a valid JSON object, e.g. mcp ${server.alias} call $toolName '{\"key\":\"value\"}'",
            )
        return mcpClient.callTool(server, secretProvider(server.id), toolName, arguments).fold(
            onSuccess = { content ->
                renderContentResult(
                    server = server,
                    content = content,
                    context = context,
                    label = "${server.alias}.$toolName",
                    displaySummary = "调用 ${server.alias}.$toolName",
                )
            },
            onFailure = { err -> mapError(err) },
        )
    }

    private suspend fun handleResourcesList(
        server: McpServerConfig,
        args: List<String>,
        context: ConnectorExecutionContext,
    ): CliResult {
        if (!context.hasPermission(PERM_LIST)) return denied(PERM_LIST)
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = emptySet(),
            booleanFlags = setOf("help", "h", "json"),
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid args") }
        if (parsed.wantsHelp) {
            return CliResult.ok("Usage: mcp ${server.alias} resources [--json]\nFlags:\n  --json  Return {resources, templates}")
        }
        return mcpClient.listResources(server, secretProvider(server.id)).fold(
            onSuccess = { listing ->
                val total = listing.resources.size + listing.templates.size
                if (parsed.wantsJson) {
                    val obj = buildJsonObject {
                        put("resources", CoreJson.Default.parseToJsonElement(CoreJson.Default.encodeToString(listing.resources)))
                        put("templates", CoreJson.Default.parseToJsonElement(CoreJson.Default.encodeToString(listing.templates)))
                    }
                    return@fold CliResult.ok(
                        CoreJson.Default.encodeToString(JsonObject.serializer(), obj),
                        displaySummary = "${server.alias} 资源列表（$total）",
                    )
                }
                if (total == 0) {
                    return@fold CliResult.ok("MCP server \"${server.alias}\" exposes no resources.", displaySummary = "${server.alias}（0 资源）")
                }
                val text = buildString {
                    if (listing.resources.isNotEmpty()) {
                        appendLine("Resources (${listing.resources.size}):")
                        listing.resources.forEachIndexed { idx, r ->
                            val meta = listOfNotNull(r.mimeType, r.size?.let { "${it}B" }).joinToString(", ")
                            val metaStr = if (meta.isNotEmpty()) " ($meta)" else ""
                            val desc = r.description.take(120).let { if (it.isNotBlank()) " — $it" else "" }
                            appendLine("${idx + 1}. ${r.name} | ${r.uri}$metaStr$desc")
                        }
                    }
                    if (listing.templates.isNotEmpty()) {
                        if (listing.resources.isNotEmpty()) appendLine()
                        appendLine("Resource templates (${listing.templates.size}):")
                        listing.templates.forEachIndexed { idx, t ->
                            val mimeStr = t.mimeType?.let { " ($it)" }.orEmpty()
                            val desc = t.description.take(120).let { if (it.isNotBlank()) " — $it" else "" }
                            appendLine("${idx + 1}. ${t.name} | ${t.uriTemplate}$mimeStr$desc")
                        }
                    }
                }.trimEnd()
                CliResult.ok(text, displaySummary = "${server.alias} 资源列表（$total）")
            },
            onFailure = { err -> mapError(err) },
        )
    }

    private suspend fun handleReadResource(
        server: McpServerConfig,
        args: List<String>,
        context: ConnectorExecutionContext,
    ): CliResult {
        if (args.any { it == "-h" || it == "--help" }) {
            return CliResult.ok("Usage: mcp ${server.alias} read <uri>")
        }
        if (!context.hasPermission(PERM_CALL)) return denied(PERM_CALL)
        val uri = args.firstOrNull { !it.startsWith("-") }?.trim()
            ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Usage: mcp ${server.alias} read <uri>")
        return mcpClient.readResource(server, secretProvider(server.id), uri).fold(
            onSuccess = { content ->
                renderContentResult(
                    server = server,
                    content = content,
                    context = context,
                    label = "${server.alias}: $uri",
                    displaySummary = "读取 ${server.alias} 资源",
                )
            },
            onFailure = { err -> mapError(err) },
        )
    }

    private suspend fun handlePromptsList(
        server: McpServerConfig,
        args: List<String>,
        context: ConnectorExecutionContext,
    ): CliResult {
        if (!context.hasPermission(PERM_LIST)) return denied(PERM_LIST)
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = emptySet(),
            booleanFlags = setOf("help", "h", "json"),
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid args") }
        if (parsed.wantsHelp) {
            return CliResult.ok("Usage: mcp ${server.alias} prompts [--json]\nFlags:\n  --json  Return [{name, description, arguments}]")
        }
        return mcpClient.listPrompts(server, secretProvider(server.id)).fold(
            onSuccess = { prompts ->
                if (parsed.wantsJson) {
                    return@fold CliResult.ok(
                        CoreJson.Default.encodeToString(prompts),
                        displaySummary = "${server.alias} 提示词列表（${prompts.size}）",
                    )
                }
                if (prompts.isEmpty()) {
                    return@fold CliResult.ok("MCP server \"${server.alias}\" exposes no prompts.", displaySummary = "${server.alias}（0 提示词）")
                }
                val text = buildString {
                    appendLine("Prompts (${prompts.size}):")
                    prompts.forEachIndexed { idx, p ->
                        val argStr = if (p.arguments.isEmpty()) {
                            ""
                        } else {
                            " args=[" + p.arguments.joinToString(", ") { a ->
                                if (a.required) "${a.name}*" else a.name
                            } + "]"
                        }
                        val desc = p.description.take(120).let { if (it.isNotBlank()) " — $it" else "" }
                        appendLine("${idx + 1}. ${p.name}$argStr$desc")
                    }
                }.trimEnd()
                CliResult.ok(text, displaySummary = "${server.alias} 提示词列表（${prompts.size}）")
            },
            onFailure = { err -> mapError(err) },
        )
    }

    private suspend fun handleGetPrompt(
        server: McpServerConfig,
        args: List<String>,
        context: ConnectorExecutionContext,
    ): CliResult {
        if (args.any { it == "-h" || it == "--help" }) {
            return CliResult.ok("Usage: mcp ${server.alias} prompt <name> ['<json_args>']\nFlags:\n  --args <json>  Pass prompt arguments JSON object explicitly")
        }
        if (!context.hasPermission(PERM_CALL)) return denied(PERM_CALL)
        val promptName = args.firstOrNull()?.trim()
            ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Usage: mcp ${server.alias} prompt <name> ['<json_args>']")
        val rawJson = extractJsonArgsTail(args.drop(1))
        val argsObj = CoreJson.parseObjectOrNull(rawJson)
            ?: return CliResult.error(
                CliErrorCode.INVALID_ARGS,
                "Prompt arguments must be a valid JSON object, e.g. mcp ${server.alias} prompt $promptName '{\"topic\":\"value\"}'",
            )
        val stringArgs = LinkedHashMap<String, String>()
        for ((k, v) in argsObj) {
            stringArgs[k] = if (v is JsonPrimitive) v.content else v.toString()
        }
        return mcpClient.getPrompt(server, secretProvider(server.id), promptName, stringArgs).fold(
            onSuccess = { content ->
                renderContentResult(
                    server = server,
                    content = content,
                    context = context,
                    label = "${server.alias}.prompt.$promptName",
                    displaySummary = "获取 ${server.alias} 提示词 $promptName",
                )
            },
            onFailure = { err -> mapError(err) },
        )
    }

    private fun extractJsonArgsTail(tail: List<String>): String = when {
        tail.isEmpty() -> "{}"
        tail.first() == "--args" -> tail.drop(1).joinToString(" ").ifBlank { "{}" }
        tail.first().startsWith("--args=") -> tail.first().substringAfter('=').ifBlank { "{}" }
        else -> tail.joinToString(" ").trim().ifBlank { "{}" }
    }

    private fun renderContentResult(
        server: McpServerConfig,
        content: McpContentResult,
        context: ConnectorExecutionContext,
        label: String,
        displaySummary: String,
    ): CliResult {
        val ws = context.workspaceFs
        val parts = ArrayList<String>()
        parts.addAll(content.textParts)

        val cliImages = ArrayList<CliMediaImage>()
        content.images.forEachIndexed { idx, img ->
            val savedPath = ws?.let { saveBinaryArtifact(it, server.alias, img) }
            val sizeKb = ((img.bytes.size + 512) / 1024).coerceAtLeast(1)
            val sourceLabel = savedPath ?: "$label [image ${idx + 1}]"
            if (cliImages.size < MAX_IMAGES_PER_CALL) {
                cliImages.add(
                    CliMediaImage(
                        bytes = img.bytes,
                        mimeType = img.mimeType,
                        sourceLabel = sourceLabel,
                        workspacePath = savedPath,
                    )
                )
                val pathNote = savedPath?.let { "; saved to $it" }.orEmpty()
                parts.add("[Image attached: ${img.mimeType}, ~${sizeKb}KB$pathNote]")
            } else {
                val extraNote = if (savedPath != null) {
                    "[Image saved to $savedPath (${img.mimeType}, ~${sizeKb}KB); exceeded per-call vision attachment cap ($MAX_IMAGES_PER_CALL)]"
                } else {
                    "[Image omitted: ${img.mimeType}, ~${sizeKb}KB; exceeded per-call vision attachment cap ($MAX_IMAGES_PER_CALL)]"
                }
                parts.add(extraNote)
            }
        }

        for (audio in content.audios) {
            val savedPath = ws?.let { saveBinaryArtifact(it, server.alias, audio) }
            val sizeKb = ((audio.bytes.size + 512) / 1024).coerceAtLeast(1)
            if (savedPath != null) {
                parts.add("[Audio saved to $savedPath (${audio.mimeType}, ~${sizeKb}KB)]")
            } else {
                parts.add("[Audio: ${audio.mimeType}, ~${sizeKb}KB (workspace disabled; file not saved)]")
            }
        }

        for (file in content.files) {
            val savedPath = ws?.let { saveBinaryArtifact(it, server.alias, file) }
            val sizeKb = ((file.bytes.size + 512) / 1024).coerceAtLeast(1)
            val uriNote = file.uri?.takeIf { it.isNotBlank() }?.let { " from $it" }.orEmpty()
            if (savedPath != null) {
                parts.add("[File saved to $savedPath (${file.mimeType}, ~${sizeKb}KB$uriNote)]")
            } else {
                parts.add("[Binary file: ${file.mimeType}, ~${sizeKb}KB$uriNote (workspace disabled; file not saved)]")
            }
        }

        val structured = content.structuredJson?.takeIf { it.isNotBlank() }
        if (structured != null) {
            if (parts.isEmpty()) {
                parts.add(structured)
            } else if (parts.none { it.trim() == structured.trim() }) {
                parts.add("structuredContent:\n$structured")
            }
        }

        val rawOutput = parts.joinToString("\n\n").trim()
        val finalOutput = if (ws == null && rawOutput.length > MAX_NO_WORKSPACE_OUTPUT_CHARS) {
            rawOutput.take(MAX_NO_WORKSPACE_OUTPUT_CHARS) +
                "\n... (output truncated from ${rawOutput.length} chars; enable workspace for automatic full-output spilling)"
        } else {
            rawOutput
        }

        if (content.isError) {
            return CliResult.error(
                CliErrorCode.UPSTREAM_ERROR,
                finalOutput.ifBlank { "MCP tool returned an error." },
            )
        }
        return CliResult.ok(
            output = finalOutput.ifBlank { "(empty MCP result)" },
            displaySummary = displaySummary,
            images = cliImages,
        )
    }

    private fun saveBinaryArtifact(
        workspaceFs: WorkspaceFs,
        serverAlias: String,
        attachment: McpBinaryAttachment,
    ): String? = runCatching {
        val ext = extensionForMime(attachment.mimeType, attachment.nameHint)
        val safeAlias = serverAlias.replace(SAFE_SEGMENT_RE, "_").take(24).ifBlank { "mcp" }
        val baseHint = attachment.nameHint
            .substringBeforeLast('.', missingDelimiterValue = attachment.nameHint)
            .replace(SAFE_SEGMENT_RE, "_")
            .trim('_')
            .take(32)
            .ifBlank { "artifact" }
        val shortId = UUID.randomUUID().toString().substring(0, 8)
        val relPath = "$ARTIFACTS_DIR/${safeAlias}_${baseHint}_$shortId.$ext"
        val (written, _) = workspaceFs.writeStream(
            rawPath = relPath,
            input = ByteArrayInputStream(attachment.bytes),
            expectedContentLength = attachment.bytes.size.toLong(),
        )
        workspaceFs.toRelativePath(written)
    }.getOrNull()

    private fun extensionForMime(mimeType: String, nameHint: String): String {
        val hintExt = nameHint.substringAfterLast('.', missingDelimiterValue = "")
            .lowercase()
            .takeIf { it.matches(SAFE_EXT_RE) }
        val normalized = mimeType.lowercase().substringBefore(';').trim()
        return when (normalized) {
            "image/png" -> "png"
            "image/jpeg", "image/jpg" -> "jpg"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            "image/svg+xml" -> "svg"
            "image/avif" -> "avif"
            "audio/mpeg", "audio/mp3" -> "mp3"
            "audio/wav", "audio/x-wav", "audio/wave" -> "wav"
            "audio/ogg" -> "ogg"
            "audio/flac" -> "flac"
            "audio/mp4", "audio/m4a", "audio/aac" -> "m4a"
            "application/pdf" -> "pdf"
            "application/zip" -> "zip"
            "application/gzip" -> "gz"
            "application/json" -> "json"
            "text/plain" -> "txt"
            "text/html" -> "html"
            "text/csv" -> "csv"
            "text/markdown" -> "md"
            else -> hintExt ?: "bin"
        }
    }

    private fun denied(permId: String): CliResult = CliResult.error(
        CliErrorCode.PERMISSION_DENIED,
        "Permission \"$permId\" is disabled for MCP connector. Ask the user to enable it in Settings -> Connectors -> MCP.",
    )

    private fun mapError(err: Throwable): CliResult = when (err) {
        is McpException -> {
            val code = if (err.code == "unsupported") CliErrorCode.UNSUPPORTED else CliErrorCode.UPSTREAM_ERROR
            CliResult.error(code, "${err.message} (code=${err.code})")
        }
        else -> CliResult.error(CliErrorCode.UPSTREAM_ERROR, err.message ?: "MCP request failed.")
    }

    private fun formatHelp(context: ConnectorExecutionContext): String = buildString {
        appendLine("mcp — Remote MCP servers (tools, resources, prompts)")
        appendLine("Commands:")
        appendLine("  mcp list                              [${cliPermissionTag(context, PERM_LIST)}] List enabled servers")
        appendLine("  mcp <alias> list [--refresh]          [${cliPermissionTag(context, PERM_LIST)}] List server tools")
        appendLine("  mcp <alias> schema <tool>             [${cliPermissionTag(context, PERM_LIST)}] Inspect tool input/output schema")
        appendLine("  mcp <alias> call <tool> '<json>'      [${cliPermissionTag(context, PERM_CALL)}] Invoke a tool")
        appendLine("  mcp <alias> resources                 [${cliPermissionTag(context, PERM_LIST)}] List resources and templates")
        appendLine("  mcp <alias> read <uri>                [${cliPermissionTag(context, PERM_CALL)}] Read a resource")
        appendLine("  mcp <alias> prompts                   [${cliPermissionTag(context, PERM_LIST)}] List prompt templates")
        appendLine("  mcp <alias> prompt <name> ['<json>']  [${cliPermissionTag(context, PERM_CALL)}] Get rendered prompt")
        append("Detailed flags and output schema: mcp <command> -h")
    }

    companion object {
        const val GROUP_MCP = "mcp"
        const val PERM_LIST = "list"
        const val PERM_CALL = "call"
        private const val ARTIFACTS_DIR = "mcp-artifacts"
        private const val MAX_IMAGES_PER_CALL = 6
        private const val MAX_NO_WORKSPACE_OUTPUT_CHARS = 32_000
        private val SAFE_SEGMENT_RE = Regex("[^a-zA-Z0-9_-]")
        private val SAFE_EXT_RE = Regex("^[a-z0-9]{1,8}$")
    }
}
