package app.rho.core.data

import app.rho.core.model.BuiltInToolId
import app.rho.core.model.ConnectorId
import app.rho.core.model.CoreJson
import app.rho.core.model.CurlConfig
import app.rho.core.model.QuickJsConfig
import app.rho.core.model.ToolImageRef
import app.rho.core.model.UsageEvent
import app.rho.core.model.UsageEventKind
import app.rho.core.model.WebProviderConfig
import app.rho.core.model.int
import app.rho.core.model.str
import app.rho.core.protocol.agent.AgentCliRuntime
import app.rho.core.protocol.cli.CliExecutionEnv
import app.rho.core.protocol.cli.CliMediaImage
import app.rho.core.protocol.cli.ConnectorExecutionContext
import app.rho.core.protocol.tools.ImageCompressor
import app.rho.core.protocol.tools.ImageReader
import app.rho.core.protocol.tools.QuickJsBridgeContext
import app.rho.core.protocol.tools.QuickJsRunner
import app.rho.core.protocol.llm.ToolCallExecutionResult
import app.rho.core.protocol.llm.ToolCallInvocation
import app.rho.core.protocol.llm.ToolImageAttachment
import app.rho.core.protocol.cli.VirtualCliRouter
import app.rho.core.protocol.cli.VirtualCliToolDefinition
import app.rho.core.protocol.connectors.web.WebCliRuntime
import app.rho.core.protocol.connectors.web.WebToolClient
import app.rho.core.protocol.workspace.WorkspaceFs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import java.util.Base64

/**
 * Executes built-in tool invocations (`run_command`, `read_image`, `run_js`) and formats both
 * protocol outputs (for the LLM) and concise display summaries (for the UI).
 */
internal class BuiltInToolExecutor(
    private val webToolClient: WebToolClient,
    private val cliRouter: VirtualCliRouter? = null,
    private val quickJsRunner: QuickJsRunner = QuickJsRunner(),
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
        agentCliRuntime: AgentCliRuntime? = null,
        secretResolver: ((secretName: String, targetHost: String) -> String?)? = null,
        onProgress: ((String) -> Unit)? = null,
        onWebUsageRecorded: ((UsageEventKind, WebProviderConfig, String) -> Unit)? = null,
    ): ExecutedToolResult = withContext(Dispatchers.IO) {
        val argsObj = CoreJson.parseObjectOrNull(invocation.arguments.ifBlank { "{}" })
            ?: JsonObject(emptyMap())

        if (invocation.name.equals(VirtualCliToolDefinition.RUN_COMMAND_NAME, ignoreCase = true)) {
            return@withContext executeRunCommand(
                invocation = invocation,
                argsObj = argsObj,
                activeWebProvider = activeWebProvider,
                defaultUserAgent = defaultUserAgent,
                enabledTools = enabledTools,
                enabledConnectors = enabledConnectors,
                connectorContextFor = connectorContextFor,
                curlConfig = curlConfig,
                conversationId = conversationId,
                workspaceFs = workspaceFs,
                agentCliRuntime = agentCliRuntime,
                secretResolver = secretResolver,
                onWebUsageRecorded = onWebUsageRecorded,
            )
        }

        val toolId = BuiltInToolId.fromApiName(invocation.name)
            ?: return@withContext ExecutedToolResult(
                protocolResult = ToolCallExecutionResult(
                    callId = invocation.id,
                    name = invocation.name,
                    output = "ERR [UNSUPPORTED_TOOL]: Unsupported tool \"${invocation.name}\".",
                ),
                isError = true,
                displayResult = "不支持的工具：${invocation.name}",
            )

        when (toolId) {
            BuiltInToolId.READ_IMAGE -> executeReadImage(
                invocation = invocation,
                argsObj = argsObj,
                defaultUserAgent = defaultUserAgent,
                conversationId = conversationId,
                workspaceFs = workspaceFs,
            )
            BuiltInToolId.RUN_JS -> executeRunJs(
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
                agentCliRuntime = agentCliRuntime,
                secretResolver = secretResolver,
                onProgress = onProgress,
                onWebUsageRecorded = onWebUsageRecorded,
            )
            BuiltInToolId.WORKSPACE,
            BuiltInToolId.CURL,
            BuiltInToolId.WEB_SEARCH,
            BuiltInToolId.WEB_IMAGE_SEARCH,
            BuiltInToolId.WEB_FETCH -> ExecutedToolResult(
                protocolResult = ToolCallExecutionResult(
                    callId = invocation.id,
                    name = invocation.name,
                    output = "ERR [UNSUPPORTED_TOOL]: Tool \"${invocation.name}\" is not a standalone tool; invoke enabled CLI commands via run_command.",
                ),
                isError = true,
                displayResult = "该能力已收敛至虚拟 CLI（run_command）",
            )
        }
    }

    private fun buildWebRuntime(
        activeWebProvider: WebProviderConfig?,
        defaultUserAgent: String,
        enabledTools: Set<BuiltInToolId>,
        workspaceFs: WorkspaceFs?,
        usageSource: String,
        onWebUsageRecorded: ((UsageEventKind, WebProviderConfig, String) -> Unit)?,
    ): WebCliRuntime = WebCliRuntime(
        webToolClient = webToolClient,
        activeProvider = activeWebProvider,
        defaultUserAgent = defaultUserAgent,
        searchEnabled = BuiltInToolId.WEB_SEARCH in enabledTools,
        fetchEnabled = BuiltInToolId.WEB_FETCH in enabledTools,
        imageSearchEnabled = BuiltInToolId.WEB_IMAGE_SEARCH in enabledTools,
        workspaceFs = workspaceFs,
        imageCompressor = imageCompressor,
        usageSource = usageSource,
        onWebUsageRecorded = onWebUsageRecorded,
    )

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
        val slices = argsObj.str("slices")?.trim()
        val result = reader.read(
            rawSource = url,
            defaultUserAgent = defaultUserAgent,
            referer = referer,
            detail = detail,
            workspaceFs = workspaceFs,
            slices = slices,
        )
        return result.fold(
            onSuccess = { loaded ->
                val savedRefs = loaded.items.mapNotNull { item ->
                    toolImageStorage?.save(
                        conversationId = conversationId,
                        attachment = item.image,
                        width = item.width,
                        height = item.height,
                        byteSize = item.byteSize,
                    )
                }
                val protocolText = if (loaded.items.size == 1) {
                    "${loaded.summary} (${loaded.image.sourceLabel}). Image attached in the next message."
                } else {
                    "${loaded.summary}\nSource: ${loaded.sourceLabel}\nImages attached in the next message."
                }
                val displayText = if (loaded.items.size == 1) {
                    "${loaded.summary}\n${loaded.image.sourceLabel}"
                } else {
                    "${loaded.summary}\n${loaded.sourceLabel}"
                }
                ExecutedToolResult(
                    protocolResult = ToolCallExecutionResult(
                        callId = invocation.id,
                        name = invocation.name,
                        output = protocolText,
                        images = loaded.items.map { it.image },
                    ),
                    isError = false,
                    displayResult = displayText,
                    persistedImages = savedRefs,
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
        agentCliRuntime: AgentCliRuntime?,
        secretResolver: ((secretName: String, targetHost: String) -> String?)?,
        onProgress: ((String) -> Unit)?,
        onWebUsageRecorded: ((UsageEventKind, WebProviderConfig, String) -> Unit)?,
    ): ExecutedToolResult {
        val code = argsObj.str("code").orEmpty()
        val timeoutSeconds = argsObj.int("timeout_seconds")
        val httpEnabled = BuiltInToolId.CURL in enabledTools
        val webRuntime = buildWebRuntime(
            activeWebProvider = activeWebProvider,
            defaultUserAgent = defaultUserAgent,
            enabledTools = enabledTools,
            workspaceFs = workspaceFs,
            usageSource = UsageEvent.SOURCE_RUN_JS,
            onWebUsageRecorded = onWebUsageRecorded,
        )
        val hasCliCapabilities = workspaceFs != null || httpEnabled || webRuntime.hasAnyEnabled || enabledConnectors.isNotEmpty() || agentCliRuntime != null

        val bridge = QuickJsBridgeContext(
            cliExecutor = if (cliRouter != null && connectorContextFor != null && hasCliCapabilities) {
                { cmd ->
                    cliRouter.execute(
                        rawCommand = cmd,
                        env = CliExecutionEnv(
                            enabledConnectors = enabledConnectors,
                            contextFor = connectorContextFor,
                            workspaceFs = workspaceFs,
                            httpEnabled = httpEnabled,
                            httpConfig = curlConfig,
                            defaultUserAgent = defaultUserAgent,
                            webRuntime = webRuntime,
                            agentCliRuntime = agentCliRuntime,
                            secretResolver = secretResolver,
                        ),
                    )
                }
            } else {
                null
            },
            workspaceFs = workspaceFs,
            cliEnabled = cliRouter != null && connectorContextFor != null && hasCliCapabilities,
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
        activeWebProvider: WebProviderConfig?,
        defaultUserAgent: String,
        enabledTools: Set<BuiltInToolId>,
        enabledConnectors: Set<ConnectorId>,
        connectorContextFor: ((ConnectorId) -> ConnectorExecutionContext)?,
        curlConfig: CurlConfig,
        conversationId: String?,
        workspaceFs: WorkspaceFs?,
        agentCliRuntime: AgentCliRuntime?,
        secretResolver: ((secretName: String, targetHost: String) -> String?)?,
        onWebUsageRecorded: ((UsageEventKind, WebProviderConfig, String) -> Unit)?,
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
        val httpEnabled = BuiltInToolId.CURL in enabledTools
        val webRuntime = buildWebRuntime(
            activeWebProvider = activeWebProvider,
            defaultUserAgent = defaultUserAgent,
            enabledTools = enabledTools,
            workspaceFs = workspaceFs,
            usageSource = UsageEvent.SOURCE_CHAT,
            onWebUsageRecorded = onWebUsageRecorded,
        )
        val result = router.execute(
            rawCommand = command,
            env = CliExecutionEnv(
                enabledConnectors = enabledConnectors,
                contextFor = ctxProvider,
                workspaceFs = workspaceFs,
                httpEnabled = httpEnabled,
                httpConfig = curlConfig,
                defaultUserAgent = defaultUserAgent,
                webRuntime = webRuntime,
                agentCliRuntime = agentCliRuntime,
                secretResolver = secretResolver,
            ),
        )
        val (attachments, savedRefs) = prepareCliImages(result.images, conversationId)
        val preview = if (result.output.length > 1600) {
            result.output.take(1600) + "\n…"
        } else {
            result.output
        }
        val display = buildString {
            if (result.fromCache) appendLine("（来自缓存）")
            result.spilledPath?.let { appendLine("（完整输出已保存至 $it）") }
            if (attachments.isNotEmpty()) appendLine("（已附带 ${attachments.size} 张图片）")
            append(preview)
        }.trimEnd()
        return ExecutedToolResult(
            protocolResult = ToolCallExecutionResult(
                callId = invocation.id,
                name = invocation.name,
                output = result.output,
                images = attachments,
            ),
            isError = result.isError,
            displayResult = display,
            persistedImages = savedRefs,
        )
    }

    private suspend fun prepareCliImages(
        rawImages: List<CliMediaImage>,
        conversationId: String?,
    ): Pair<List<ToolImageAttachment>, List<ToolImageRef>> {
        if (rawImages.isEmpty()) return emptyList<ToolImageAttachment>() to emptyList()
        val attachments = ArrayList<ToolImageAttachment>()
        val savedRefs = ArrayList<ToolImageRef>()
        for (raw in rawImages) {
            val loaded = imageReader?.readFromBytes(
                rawBytes = raw.bytes,
                declaredMime = raw.mimeType,
                sourceLabel = raw.sourceLabel,
                detail = "auto",
            )?.getOrNull()
            if (loaded != null) {
                for (item in loaded.items) {
                    attachments.add(item.image)
                    toolImageStorage?.save(
                        conversationId = conversationId,
                        attachment = item.image,
                        width = item.width,
                        height = item.height,
                        byteSize = item.byteSize,
                    )?.let { savedRefs.add(it) }
                }
            } else {
                val mime = raw.mimeType.ifBlank { "image/png" }
                val b64 = Base64.getEncoder().encodeToString(raw.bytes)
                val attachment = ToolImageAttachment(
                    dataUrl = "data:$mime;base64,$b64",
                    mimeType = mime,
                    sourceLabel = raw.sourceLabel,
                    detail = "auto",
                )
                attachments.add(attachment)
                toolImageStorage?.save(
                    conversationId = conversationId,
                    attachment = attachment,
                    width = 0,
                    height = 0,
                    byteSize = raw.bytes.size,
                )?.let { savedRefs.add(it) }
            }
        }
        return attachments to savedRefs
    }
}
