package app.rho.core.data

import app.rho.core.model.BuiltInToolId
import app.rho.core.model.ConnectorId
import app.rho.core.model.CoreJson
import app.rho.core.model.CurlConfig
import app.rho.core.model.QuickJsConfig
import app.rho.core.model.UsageEvent
import app.rho.core.model.UsageEventKind
import app.rho.core.model.WebImageSearchRegion
import app.rho.core.model.WebProviderConfig
import app.rho.core.model.asObjectOrNull
import app.rho.core.model.double
import app.rho.core.model.int
import app.rho.core.model.str
import app.rho.core.protocol.ConnectorExecutionContext
import app.rho.core.protocol.CurlRunner
import app.rho.core.protocol.ImageCompressor
import app.rho.core.protocol.ImageReader
import app.rho.core.protocol.QuickJsBridgeContext
import app.rho.core.protocol.QuickJsRunner
import app.rho.core.protocol.ToolCallExecutionResult
import app.rho.core.protocol.ToolCallInvocation
import app.rho.core.protocol.VirtualCliRouter
import app.rho.core.protocol.VirtualCliToolDefinition
import app.rho.core.protocol.WebToolClient
import app.rho.core.protocol.WorkspaceFs
import kotlinx.serialization.json.JsonObject
import java.util.Base64

private val WHITESPACE_RE = Regex("""\s+""")

/**
 * Executes built-in tool invocations (`web_search`, `web_fetch`, `run_js`, `run_command`) and formats both
 * protocol outputs (for the LLM) and concise display summaries (for the UI).
 */
internal class BuiltInToolExecutor(
    private val webToolClient: WebToolClient,
    private val cliRouter: VirtualCliRouter? = null,
    private val quickJsRunner: QuickJsRunner = QuickJsRunner(),
    private val curlRunner: CurlRunner? = null,
    private val imageReader: ImageReader? = null,
    private val toolImageStorage: ToolImageStorage? = null,
    private val imageCompressor: ImageCompressor? = null,
) {
    suspend fun execute(
        invocation: ToolCallInvocation,
        activeWebProvider: WebProviderConfig?,
        defaultUserAgent: String,
        enabledTools: Set<BuiltInToolId> = emptySet(),
        enabledConnectors: Set<ConnectorId> = emptySet(),
        connectorContextFor: ((ConnectorId) -> ConnectorExecutionContext)? = null,
        quickJsConfig: QuickJsConfig = QuickJsConfig(),
        curlConfig: CurlConfig = CurlConfig(),
        conversationId: String? = null,
        workspaceFs: WorkspaceFs? = null,
        onProgress: ((String) -> Unit)? = null,
        onWebUsageRecorded: ((UsageEventKind, WebProviderConfig, String) -> Unit)? = null,
    ): ExecutedToolResult {
        val argsObj = CoreJson.parseObjectOrNull(invocation.arguments.ifBlank { "{}" })
            ?: JsonObject(emptyMap())

        if (invocation.name.equals(VirtualCliToolDefinition.RUN_COMMAND_NAME, ignoreCase = true)) {
            return executeRunCommand(
                invocation = invocation,
                argsObj = argsObj,
                enabledConnectors = enabledConnectors,
                connectorContextFor = connectorContextFor,
                workspaceFs = workspaceFs,
            )
        }

        val toolId = BuiltInToolId.fromApiName(invocation.name)
            ?: return ExecutedToolResult(
                protocolResult = ToolCallExecutionResult(
                    callId = invocation.id,
                    name = invocation.name,
                    output = "ERR [UNSUPPORTED_TOOL]: Unsupported tool \"${invocation.name}\".",
                ),
                isError = true,
                displayResult = "不支持的工具：${invocation.name}",
            )

        if (toolId == BuiltInToolId.CURL) {
            return executeCurl(
                invocation = invocation,
                argsObj = argsObj,
                curlConfig = curlConfig,
                defaultUserAgent = defaultUserAgent,
                workspaceFs = workspaceFs,
            )
        }

        if (toolId == BuiltInToolId.READ_IMAGE) {
            return executeReadImage(
                invocation = invocation,
                argsObj = argsObj,
                defaultUserAgent = defaultUserAgent,
                conversationId = conversationId,
                workspaceFs = workspaceFs,
            )
        }

        if (toolId == BuiltInToolId.RUN_JS) {
            return executeRunJs(
                invocation = invocation,
                argsObj = argsObj,
                activeWebProvider = activeWebProvider,
                defaultUserAgent = defaultUserAgent,
                enabledTools = enabledTools,
                enabledConnectors = enabledConnectors,
                connectorContextFor = connectorContextFor,
                quickJsConfig = quickJsConfig,
                curlConfig = curlConfig,
                workspaceFs = workspaceFs,
                onProgress = onProgress,
                onWebUsageRecorded = onWebUsageRecorded,
            )
        }

        val active = activeWebProvider
            ?: return ExecutedToolResult(
                protocolResult = ToolCallExecutionResult(
                    callId = invocation.id,
                    name = invocation.name,
                    output = "ERR [NOT_CONFIGURED]: No web search/fetch provider is configured or enabled.",
                ),
                isError = true,
                displayResult = "未配置或未启用搜索提供商",
            )

        return when (toolId) {
            BuiltInToolId.WEB_SEARCH -> executeSearch(invocation, active, argsObj, defaultUserAgent, onWebUsageRecorded)
            BuiltInToolId.WEB_IMAGE_SEARCH -> executeImageSearch(invocation, active, argsObj, defaultUserAgent, workspaceFs, onWebUsageRecorded)
            BuiltInToolId.WEB_FETCH -> executeFetch(invocation, active, argsObj, defaultUserAgent, onWebUsageRecorded)
            BuiltInToolId.WORKSPACE, BuiltInToolId.CURL, BuiltInToolId.READ_IMAGE, BuiltInToolId.RUN_JS -> error("Handled above")
        }
    }

    private suspend fun executeReadImage(
        invocation: ToolCallInvocation,
        argsObj: JsonObject,
        defaultUserAgent: String,
        conversationId: String?,
        workspaceFs: WorkspaceFs?,
    ): ExecutedToolResult {
        val reader = imageReader ?: return ExecutedToolResult(
            protocolResult = ToolCallExecutionResult(
                callId = invocation.id,
                name = invocation.name,
                output = "ERR [INTERNAL]: Image reader runtime is not initialized.",
            ),
            isError = true,
            displayResult = "图片读取组件未初始化",
        )
        val url = argsObj.str("url")?.trim().orEmpty()
        val referer = argsObj.str("referer")?.trim()
        val detail = argsObj.str("detail")?.trim().orEmpty().ifBlank { "auto" }
        val result = reader.read(
            rawSource = url,
            defaultUserAgent = defaultUserAgent,
            referer = referer,
            detail = detail,
            workspaceFs = workspaceFs,
        )
        return result.fold(
            onSuccess = { loaded ->
                val savedRef = toolImageStorage?.save(
                    conversationId = conversationId,
                    attachment = loaded.image,
                    width = loaded.width,
                    height = loaded.height,
                    byteSize = loaded.byteSize,
                )
                val protocolText = "${loaded.summary} (${loaded.image.sourceLabel}). Image attached in the next message."
                ExecutedToolResult(
                    protocolResult = ToolCallExecutionResult(
                        callId = invocation.id,
                        name = invocation.name,
                        output = protocolText,
                        images = listOf(loaded.image),
                    ),
                    isError = false,
                    displayResult = "${loaded.summary}\n${loaded.image.sourceLabel}",
                    persistedImages = listOfNotNull(savedRef),
                )
            },
            onFailure = { err ->
                val msg = err.message ?: "Failed to read image"
                ExecutedToolResult(
                    protocolResult = ToolCallExecutionResult(
                        callId = invocation.id,
                        name = invocation.name,
                        output = "ERR [IMAGE_READ_FAILED]: $msg",
                    ),
                    isError = true,
                    displayResult = "读取图片失败：$msg",
                )
            },
        )
    }

    private suspend fun executeCurl(
        invocation: ToolCallInvocation,
        argsObj: JsonObject,
        curlConfig: CurlConfig,
        defaultUserAgent: String,
        workspaceFs: WorkspaceFs?,
    ): ExecutedToolResult {
        val runner = curlRunner ?: return ExecutedToolResult(
            protocolResult = ToolCallExecutionResult(
                callId = invocation.id,
                name = invocation.name,
                output = "ERR [INTERNAL]: HTTP request runtime is not initialized.",
            ),
            isError = true,
            displayResult = "网络请求运行时未初始化",
        )
        val command = argsObj.str("command")?.trim().orEmpty()
        val result = runner.execute(
            command = command,
            config = curlConfig,
            defaultUserAgent = defaultUserAgent,
            workspaceFs = workspaceFs,
        )
        val meta = buildList {
            result.statusCode?.let { add("HTTP $it") }
            result.contentType?.substringBefore(';')?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
            if (result.truncated) add("已截断")
        }
        val bodyPreview = if (result.output.length > 2000) {
            result.output.take(2000) + "\n…"
        } else {
            result.output
        }
        val display = if (meta.isNotEmpty() && !bodyPreview.startsWith("[HTTP ")) {
            "（${meta.joinToString(" · ")}）\n$bodyPreview"
        } else {
            bodyPreview
        }
        return ExecutedToolResult(
            protocolResult = ToolCallExecutionResult(
                callId = invocation.id,
                name = invocation.name,
                output = result.output,
            ),
            isError = result.isError,
            displayResult = display.trim(),
        )
    }

    private suspend fun executeRunJs(
        invocation: ToolCallInvocation,
        argsObj: JsonObject,
        activeWebProvider: WebProviderConfig?,
        defaultUserAgent: String,
        enabledTools: Set<BuiltInToolId>,
        enabledConnectors: Set<ConnectorId>,
        connectorContextFor: ((ConnectorId) -> ConnectorExecutionContext)?,
        quickJsConfig: QuickJsConfig,
        curlConfig: CurlConfig,
        workspaceFs: WorkspaceFs?,
        onProgress: ((String) -> Unit)?,
        onWebUsageRecorded: ((UsageEventKind, WebProviderConfig, String) -> Unit)?,
    ): ExecutedToolResult {
        val code = argsObj.str("code").orEmpty()
        val timeoutSeconds = argsObj.int("timeout_seconds")
        val curlEnabled = BuiltInToolId.CURL in enabledTools && curlRunner != null
        val webSearchEnabled = BuiltInToolId.WEB_SEARCH in enabledTools &&
            activeWebProvider != null && activeWebProvider.isConfigured && activeWebProvider.supportsSearch
        val webImageSearchEnabled = BuiltInToolId.WEB_IMAGE_SEARCH in enabledTools &&
            activeWebProvider != null && activeWebProvider.isConfigured && activeWebProvider.supportsImageSearch
        val webFetchEnabled = BuiltInToolId.WEB_FETCH in enabledTools &&
            activeWebProvider != null && activeWebProvider.isConfigured && activeWebProvider.supportsFetch

        val bridge = QuickJsBridgeContext(
            cliExecutor = if (cliRouter != null && connectorContextFor != null && (workspaceFs != null || enabledConnectors.isNotEmpty())) {
                { cmd ->
                    cliRouter.execute(
                        rawCommand = cmd,
                        enabledConnectors = enabledConnectors,
                        contextFor = connectorContextFor,
                        workspaceFs = workspaceFs,
                    )
                }
            } else {
                null
            },
            curlExecutor = curlRunner?.takeIf { curlEnabled }?.let { runner ->
                { cmd ->
                    runner.execute(
                        command = cmd,
                        config = curlConfig,
                        defaultUserAgent = defaultUserAgent,
                        workspaceFs = workspaceFs,
                    )
                }
            },
            webSearchExecutor = activeWebProvider?.takeIf { webSearchEnabled }?.let { provider ->
                { query, count ->
                    webToolClient.search(
                        config = provider,
                        query = query,
                        count = count,
                        defaultUserAgent = defaultUserAgent,
                    ).onSuccess {
                        onWebUsageRecorded?.invoke(UsageEventKind.WEB_SEARCH, provider, UsageEvent.SOURCE_RUN_JS)
                    }
                }
            },
            webImageSearchExecutor = activeWebProvider?.takeIf { webImageSearchEnabled }?.let { provider ->
                { query, imageUrl, region, count ->
                    val resolvedImage = resolveImageSearchSource(imageUrl, workspaceFs).getOrElse {
                        return@let Result.failure(it)
                    }
                    webToolClient.imageSearch(
                        config = provider,
                        query = query,
                        imageUrl = resolvedImage,
                        region = region,
                        count = count,
                        defaultUserAgent = defaultUserAgent,
                    ).onSuccess { resp ->
                        if (resp.results.isNotEmpty()) {
                            onWebUsageRecorded?.invoke(UsageEventKind.WEB_IMAGE_SEARCH, provider, UsageEvent.SOURCE_RUN_JS)
                        }
                    }
                }
            },
            webFetchExecutor = activeWebProvider?.takeIf { webFetchEnabled }?.let { provider ->
                { url ->
                    webToolClient.fetch(
                        config = provider,
                        targetUrl = url,
                        defaultUserAgent = defaultUserAgent,
                    ).onSuccess {
                        onWebUsageRecorded?.invoke(UsageEventKind.WEB_FETCH, provider, UsageEvent.SOURCE_RUN_JS)
                    }
                }
            },
            workspaceFs = workspaceFs,
            enabledConnectors = enabledConnectors,
            curlEnabled = curlEnabled,
            webSearchEnabled = webSearchEnabled,
            webImageSearchEnabled = webImageSearchEnabled,
            webFetchEnabled = webFetchEnabled,
        )

        val result = quickJsRunner.execute(
            code = code,
            config = quickJsConfig,
            requestedTimeoutSeconds = timeoutSeconds,
            bridge = bridge,
            onProgress = onProgress,
        )
        val header = if (result.externalCalls > 0) {
            "（共调用 ${result.externalCalls} 次外部接口）\n"
        } else {
            ""
        }
        val displayBody = if (result.output.length > 2400) {
            result.output.take(2400) + "\n…"
        } else {
            result.output
        }
        return ExecutedToolResult(
            protocolResult = ToolCallExecutionResult(
                callId = invocation.id,
                name = invocation.name,
                output = result.output,
            ),
            isError = result.isError,
            displayResult = (header + displayBody).trim(),
        )
    }

    private suspend fun executeRunCommand(
        invocation: ToolCallInvocation,
        argsObj: JsonObject,
        enabledConnectors: Set<ConnectorId>,
        connectorContextFor: ((ConnectorId) -> ConnectorExecutionContext)?,
        workspaceFs: WorkspaceFs?,
    ): ExecutedToolResult {
        val router = cliRouter
        val ctxProvider = connectorContextFor
        if (router == null || ctxProvider == null) {
            return ExecutedToolResult(
                protocolResult = ToolCallExecutionResult(
                    callId = invocation.id,
                    name = invocation.name,
                    output = "ERR [PERMISSION_DENIED]: Virtual CLI runtime is not initialized.",
                ),
                isError = true,
                displayResult = "虚拟 CLI 运行时未初始化",
            )
        }
        val command = argsObj.str("command")?.trim().orEmpty()
        val result = router.execute(
            rawCommand = command,
            enabledConnectors = enabledConnectors,
            contextFor = ctxProvider,
            workspaceFs = workspaceFs,
        )
        val preview = if (result.output.length > 1600) {
            result.output.take(1600) + "\n…"
        } else {
            result.output
        }
        val display = if (result.fromCache) {
            "（来自缓存）\n$preview"
        } else {
            preview
        }
        return ExecutedToolResult(
            protocolResult = ToolCallExecutionResult(
                callId = invocation.id,
                name = invocation.name,
                output = result.output,
            ),
            isError = result.isError,
            displayResult = display,
        )
    }

    private suspend fun executeSearch(
        invocation: ToolCallInvocation,
        active: WebProviderConfig,
        argsObj: JsonObject,
        defaultUserAgent: String,
        onWebUsageRecorded: ((UsageEventKind, WebProviderConfig, String) -> Unit)?,
    ): ExecutedToolResult {
        val query = argsObj.str("query")?.trim().orEmpty()
        val count = argsObj.int("count")
        val res = webToolClient.search(
            config = active,
            query = query,
            count = count,
            defaultUserAgent = defaultUserAgent,
        )
        return res.fold(
            onSuccess = { resp ->
                onWebUsageRecorded?.invoke(UsageEventKind.WEB_SEARCH, active, UsageEvent.SOURCE_CHAT)
                val modelText = WebToolClient.formatSearchForModel(resp)
                val uiText = if (resp.results.isEmpty()) {
                    "未找到相关结果"
                } else {
                    resp.results.joinToString("\n") { item ->
                        "- ${item.title}\n  ${item.url}"
                    }
                }
                ExecutedToolResult(
                    protocolResult = ToolCallExecutionResult(invocation.id, invocation.name, modelText),
                    isError = false,
                    displayResult = uiText,
                )
            },
            onFailure = { err ->
                val msg = err.message ?: "Web search failed"
                ExecutedToolResult(
                    protocolResult = ToolCallExecutionResult(invocation.id, invocation.name, "ERR [SEARCH_FAILED]: $msg"),
                    isError = true,
                    displayResult = "搜索失败：$msg",
                )
            },
        )
    }

    private suspend fun executeImageSearch(
        invocation: ToolCallInvocation,
        active: WebProviderConfig,
        argsObj: JsonObject,
        defaultUserAgent: String,
        workspaceFs: WorkspaceFs?,
        onWebUsageRecorded: ((UsageEventKind, WebProviderConfig, String) -> Unit)?,
    ): ExecutedToolResult {
        val query = argsObj.str("query")?.trim()
        val rawImageUrl = argsObj.str("image_url")?.trim()
        val count = argsObj.int("count")
        val region = argsObj["region"]?.asObjectOrNull()?.let { r ->
            WebImageSearchRegion(
                xMin = r.double("x_min") ?: 0.0,
                yMin = r.double("y_min") ?: 0.0,
                xMax = r.double("x_max") ?: 1.0,
                yMax = r.double("y_max") ?: 1.0,
            )
        }
        val imageUrl = resolveImageSearchSource(rawImageUrl, workspaceFs).getOrElse { err ->
            val msg = err.message ?: "Cannot read workspace image"
            return ExecutedToolResult(
                protocolResult = ToolCallExecutionResult(invocation.id, invocation.name, "ERR [IMAGE_SEARCH_FAILED]: $msg"),
                isError = true,
                displayResult = "图片搜索失败：$msg",
            )
        }
        val res = webToolClient.imageSearch(
            config = active,
            query = query,
            imageUrl = imageUrl,
            region = region,
            count = count,
            defaultUserAgent = defaultUserAgent,
        )
        return res.fold(
            onSuccess = { resp ->
                if (resp.results.isNotEmpty()) {
                    onWebUsageRecorded?.invoke(UsageEventKind.WEB_IMAGE_SEARCH, active, UsageEvent.SOURCE_CHAT)
                }
                val modelText = WebToolClient.formatImageSearchForModel(resp)
                val uiText = if (resp.results.isEmpty()) {
                    "未找到相关图片"
                } else {
                    resp.results.joinToString("\n") { item ->
                        val img = item.imageUrl.ifBlank { item.thumbnailUrl.ifBlank { item.originUrl } }
                        buildString {
                            append("- ${item.title}\n  ${item.pageUrl}")
                            if (img.isNotBlank()) append("\n  $img")
                        }
                    }
                }
                ExecutedToolResult(
                    protocolResult = ToolCallExecutionResult(invocation.id, invocation.name, modelText),
                    isError = false,
                    displayResult = uiText,
                )
            },
            onFailure = { err ->
                val msg = err.message ?: "Image search failed"
                ExecutedToolResult(
                    protocolResult = ToolCallExecutionResult(invocation.id, invocation.name, "ERR [IMAGE_SEARCH_FAILED]: $msg"),
                    isError = true,
                    displayResult = "图片搜索失败：$msg",
                )
            },
        )
    }

    private fun resolveImageSearchSource(
        rawSource: String?,
        workspaceFs: WorkspaceFs?,
    ): Result<String?> = runCatching {
        val trimmed = rawSource?.trim().orEmpty()
        if (trimmed.isEmpty()) return@runCatching null
        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("data:", ignoreCase = true)
        ) {
            return@runCatching trimmed
        }
        val ws = workspaceFs
            ?: throw IllegalArgumentException("Local image path `$trimmed` requires session workspace.")
        val file = ws.resolve(trimmed)
        require(file.isFile) { "Workspace image file not found: $trimmed" }
        val rawBytes = ws.readBytes(trimmed, maxBytes = ImageReader.MAX_RAW_IMAGE_BYTES.toLong())
        val mime = WorkspaceFs.sniffMimeFromBytes(rawBytes, file.name)
        require(mime.startsWith("image/", ignoreCase = true)) { "File `$trimmed` is not a recognized image ($mime)." }
        val compressed = imageCompressor?.compress(
            bytes = rawBytes,
            sourceMimeType = mime,
            maxLongEdgePx = ImageReader.DEFAULT_MAX_LONG_EDGE_PX,
            jpegQuality = ImageReader.DEFAULT_JPEG_QUALITY,
        )
        compressed?.dataUrl ?: "data:$mime;base64,${Base64.getEncoder().encodeToString(rawBytes)}"
    }

    private suspend fun executeFetch(
        invocation: ToolCallInvocation,
        active: WebProviderConfig,
        argsObj: JsonObject,
        defaultUserAgent: String,
        onWebUsageRecorded: ((UsageEventKind, WebProviderConfig, String) -> Unit)?,
    ): ExecutedToolResult {
        val url = argsObj.str("url")?.trim().orEmpty()
        val res = webToolClient.fetch(
            config = active,
            targetUrl = url,
            defaultUserAgent = defaultUserAgent,
        )
        return res.fold(
            onSuccess = { resp ->
                onWebUsageRecorded?.invoke(UsageEventKind.WEB_FETCH, active, UsageEvent.SOURCE_CHAT)
                val modelText = WebToolClient.formatFetchForModel(resp)
                val titleLine = resp.title.takeIf { it.isNotBlank() }?.let { "$it\n" }.orEmpty()
                val preview = resp.content.trim().take(240).replace(WHITESPACE_RE, " ")
                ExecutedToolResult(
                    protocolResult = ToolCallExecutionResult(invocation.id, invocation.name, modelText),
                    isError = false,
                    displayResult = "$titleLine${resp.url}\n$preview".trim(),
                )
            },
            onFailure = { err ->
                val msg = err.message ?: "Web fetch failed"
                ExecutedToolResult(
                    protocolResult = ToolCallExecutionResult(invocation.id, invocation.name, "ERR [FETCH_FAILED]: $msg"),
                    isError = true,
                    displayResult = "抓取失败：$msg",
                )
            },
        )
    }
}
