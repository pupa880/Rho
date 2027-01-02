package app.rho.core.protocol.mcp

import app.rho.BuildConfig
import app.rho.core.model.CoreJson
import app.rho.core.model.McpPromptArgumentInfo
import app.rho.core.model.McpPromptInfo
import app.rho.core.model.McpResourceInfo
import app.rho.core.model.McpResourceTemplateInfo
import app.rho.core.model.McpServerConfig
import app.rho.core.model.McpServerSecret
import app.rho.core.model.McpToolInfo
import app.rho.core.model.McpTransport
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.sse.SSE
import io.ktor.client.request.HttpRequestBuilder
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.client.ClientOptions
import io.modelcontextprotocol.kotlin.sdk.client.SseClientTransport
import io.modelcontextprotocol.kotlin.sdk.client.StreamableHttpClientTransport
import io.modelcontextprotocol.kotlin.sdk.client.StreamableHttpError
import io.modelcontextprotocol.kotlin.sdk.shared.RequestOptions
import io.modelcontextprotocol.kotlin.sdk.shared.Transport
import io.modelcontextprotocol.kotlin.sdk.types.AudioContent
import io.modelcontextprotocol.kotlin.sdk.types.BlobResourceContents
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequest
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequestParams
import io.modelcontextprotocol.kotlin.sdk.types.ClientCapabilities
import io.modelcontextprotocol.kotlin.sdk.types.ContentBlock
import io.modelcontextprotocol.kotlin.sdk.types.EmbeddedResource
import io.modelcontextprotocol.kotlin.sdk.types.GetPromptRequest
import io.modelcontextprotocol.kotlin.sdk.types.GetPromptRequestParams
import io.modelcontextprotocol.kotlin.sdk.types.ImageContent
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ListPromptsRequest
import io.modelcontextprotocol.kotlin.sdk.types.ListResourceTemplatesRequest
import io.modelcontextprotocol.kotlin.sdk.types.ListResourcesRequest
import io.modelcontextprotocol.kotlin.sdk.types.ListToolsRequest
import io.modelcontextprotocol.kotlin.sdk.types.PaginatedRequestParams
import io.modelcontextprotocol.kotlin.sdk.types.ReadResourceRequest
import io.modelcontextprotocol.kotlin.sdk.types.ReadResourceRequestParams
import io.modelcontextprotocol.kotlin.sdk.types.ResourceContents
import io.modelcontextprotocol.kotlin.sdk.types.ResourceLink
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.TextResourceContents
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import io.modelcontextprotocol.kotlin.sdk.types.McpException as SdkMcpException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.io.IOException
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds

class McpException(
    val code: String,
    override val message: String,
) : RuntimeException(message)

data class McpBinaryAttachment(
    val bytes: ByteArray,
    val mimeType: String,
    val nameHint: String,
    val uri: String? = null,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is McpBinaryAttachment) return false
        return bytes.contentEquals(other.bytes) &&
            mimeType == other.mimeType &&
            nameHint == other.nameHint &&
            uri == other.uri
    }

    override fun hashCode(): Int {
        var result = bytes.contentHashCode()
        result = 31 * result + mimeType.hashCode()
        result = 31 * result + nameHint.hashCode()
        result = 31 * result + (uri?.hashCode() ?: 0)
        return result
    }
}

data class McpContentResult(
    val textParts: List<String> = emptyList(),
    val images: List<McpBinaryAttachment> = emptyList(),
    val audios: List<McpBinaryAttachment> = emptyList(),
    val files: List<McpBinaryAttachment> = emptyList(),
    val structuredJson: String? = null,
    val isError: Boolean = false,
)

data class McpResourcesListing(
    val resources: List<McpResourceInfo>,
    val templates: List<McpResourceTemplateInfo>,
)

/**
 * Remote MCP client backed by the official Kotlin MCP SDK (`io.modelcontextprotocol:kotlin-sdk-client`)
 * running over Ktor's OkHttp engine (reusing the application's [OkHttpClient]).
 *
 * Supports:
 * - Streamable HTTP (preferred) with automatic fallback to legacy HTTP+SSE
 * - Persistent per-server sessions with automatic stale-session recovery
 * - Full pagination for `tools/list`, `resources/list`, `resources/templates/list`, `prompts/list`
 * - Structured multimodal outputs: text, images, audio, embedded binary resources, resource links,
 *   and `structuredContent`
 */
class McpClient(
    httpClient: OkHttpClient,
    private val json: Json = CoreJson.Default,
) {
    private val okHttpClient: OkHttpClient = httpClient.newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        // Allow long-lived SSE streams; individual MCP RPC calls enforce their own RequestOptions timeout.
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    private val ktorClient: HttpClient = HttpClient(OkHttp) {
        engine {
            preconfigured = okHttpClient
        }
        install(SSE)
    }

    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val toolsCache = ConcurrentHashMap<String, List<McpToolInfo>>()
    private val sessions = ConcurrentHashMap<String, ManagedSession>()
    private val serverLocks = ConcurrentHashMap<String, Mutex>()

    private data class SessionFingerprint(
        val url: String,
        val transport: McpTransport,
        val authHeaders: Map<String, String>,
    )

    private data class ManagedSession(
        val fingerprint: SessionFingerprint,
        val client: Client,
        val transport: Transport,
    )

    fun getCachedTools(serverId: String): List<McpToolInfo>? = toolsCache[serverId]

    fun invalidateCache(serverId: String? = null) {
        if (serverId == null) {
            toolsCache.clear()
            val all = sessions.values.toList()
            sessions.clear()
            all.forEach { closeSessionAsync(it) }
        } else {
            toolsCache.remove(serverId)
            sessions.remove(serverId)?.let { closeSessionAsync(it) }
        }
    }

    suspend fun close() {
        toolsCache.clear()
        val all = sessions.values.toList()
        sessions.clear()
        for (session in all) {
            closeSessionNow(session)
        }
        try { ktorClient.close() } catch (_: Throwable) {}
    }

    suspend fun listTools(
        server: McpServerConfig,
        secret: McpServerSecret?,
        forceRefresh: Boolean = false,
    ): Result<List<McpToolInfo>> = withContext(Dispatchers.IO) {
        runMcpCatching {
            if (!forceRefresh) {
                toolsCache[server.id]?.let { return@runMcpCatching it }
            }
            val tools = withSession(server, secret) { client ->
                collectPaginated { cursor ->
                    val res = client.listTools(
                        ListToolsRequest(cursor?.let { PaginatedRequestParams(cursor = it) }),
                        RPC_OPTIONS,
                    )
                    val items = res.tools.mapNotNull { t ->
                        val name = t.name.trim()
                        if (name.isEmpty()) return@mapNotNull null
                        val inputJson = runCatching {
                            json.encodeToString(ToolSchema.serializer(), t.inputSchema)
                        }.getOrDefault("{}")
                        val outputJson = t.outputSchema?.let { schema ->
                            runCatching { json.encodeToString(ToolSchema.serializer(), schema) }.getOrNull()
                        }
                        McpToolInfo(
                            name = name,
                            description = t.description.orEmpty().trim(),
                            inputSchemaJson = inputJson,
                            outputSchemaJson = outputJson,
                        )
                    }
                    items to res.nextCursor
                }
            }
            toolsCache[server.id] = tools
            tools
        }
    }

    suspend fun callTool(
        server: McpServerConfig,
        secret: McpServerSecret?,
        toolName: String,
        arguments: JsonObject,
    ): Result<McpContentResult> = withContext(Dispatchers.IO) {
        runMcpCatching {
            val res = withSession(server, secret) { client ->
                client.callTool(
                    CallToolRequest(
                        CallToolRequestParams(
                            name = toolName,
                            arguments = arguments,
                        )
                    ),
                    RPC_OPTIONS,
                )
            }
            extractContentBlocks(
                blocks = res.content,
                structuredContent = res.structuredContent,
                isError = res.isError == true,
                nameHintPrefix = toolName,
            )
        }
    }

    suspend fun listResources(
        server: McpServerConfig,
        secret: McpServerSecret?,
    ): Result<McpResourcesListing> = withContext(Dispatchers.IO) {
        runMcpCatching {
            withSession(server, secret) { client ->
                val caps = client.serverCapabilities
                if (caps != null && caps.resources == null) {
                    throw McpException("unsupported", "MCP server does not advertise resources capability.")
                }
                val resources = collectPaginated { cursor ->
                    val res = client.listResources(
                        ListResourcesRequest(cursor?.let { PaginatedRequestParams(cursor = it) }),
                        RPC_OPTIONS,
                    )
                    res.resources.map { item ->
                        McpResourceInfo(
                            uri = item.uri,
                            name = item.name,
                            description = item.description.orEmpty().trim(),
                            mimeType = item.mimeType,
                            size = item.size,
                        )
                    } to res.nextCursor
                }

                val templates = try {
                    collectPaginated { cursor ->
                        val res = client.listResourceTemplates(
                            ListResourceTemplatesRequest(cursor?.let { PaginatedRequestParams(cursor = it) }),
                            RPC_OPTIONS,
                        )
                        res.resourceTemplates.map { tpl ->
                            McpResourceTemplateInfo(
                                uriTemplate = tpl.uriTemplate,
                                name = tpl.name,
                                description = tpl.description.orEmpty().trim(),
                                mimeType = tpl.mimeType,
                            )
                        } to res.nextCursor
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    // Resource templates are optional in MCP servers
                    emptyList()
                }

                McpResourcesListing(resources = resources, templates = templates)
            }
        }
    }

    suspend fun readResource(
        server: McpServerConfig,
        secret: McpServerSecret?,
        uri: String,
    ): Result<McpContentResult> = withContext(Dispatchers.IO) {
        runMcpCatching {
            val res = withSession(server, secret) { client ->
                val caps = client.serverCapabilities
                if (caps != null && caps.resources == null) {
                    throw McpException("unsupported", "MCP server does not advertise resources capability.")
                }
                client.readResource(
                    ReadResourceRequest(ReadResourceRequestParams(uri = uri)),
                    RPC_OPTIONS,
                )
            }
            extractResourceContents(res.contents, defaultNameHint = sanitizeNameHint(uri.substringAfterLast('/')))
        }
    }

    suspend fun listPrompts(
        server: McpServerConfig,
        secret: McpServerSecret?,
    ): Result<List<McpPromptInfo>> = withContext(Dispatchers.IO) {
        runMcpCatching {
            withSession(server, secret) { client ->
                val caps = client.serverCapabilities
                if (caps != null && caps.prompts == null) {
                    throw McpException("unsupported", "MCP server does not advertise prompts capability.")
                }
                collectPaginated { cursor ->
                    val res = client.listPrompts(
                        ListPromptsRequest(cursor?.let { PaginatedRequestParams(cursor = it) }),
                        RPC_OPTIONS,
                    )
                    res.prompts.map { p ->
                        McpPromptInfo(
                            name = p.name,
                            description = p.description.orEmpty().trim(),
                            arguments = p.arguments.orEmpty().map { arg ->
                                McpPromptArgumentInfo(
                                    name = arg.name,
                                    description = arg.description.orEmpty().trim(),
                                    required = arg.required == true,
                                )
                            },
                        )
                    } to res.nextCursor
                }
            }
        }
    }

    suspend fun getPrompt(
        server: McpServerConfig,
        secret: McpServerSecret?,
        name: String,
        arguments: Map<String, String>,
    ): Result<McpContentResult> = withContext(Dispatchers.IO) {
        runMcpCatching {
            val res = withSession(server, secret) { client ->
                val caps = client.serverCapabilities
                if (caps != null && caps.prompts == null) {
                    throw McpException("unsupported", "MCP server does not advertise prompts capability.")
                }
                client.getPrompt(
                    GetPromptRequest(
                        GetPromptRequestParams(
                            name = name,
                            arguments = arguments.ifEmpty { null },
                        )
                    ),
                    RPC_OPTIONS,
                )
            }
            val textParts = ArrayList<String>()
            val images = ArrayList<McpBinaryAttachment>()
            val audios = ArrayList<McpBinaryAttachment>()
            val files = ArrayList<McpBinaryAttachment>()
            res.description?.trim()?.takeIf { it.isNotEmpty() }?.let {
                textParts.add("Prompt description: $it")
            }
            for ((idx, msg) in res.messages.withIndex()) {
                val roleLabel = msg.role.name.lowercase()
                val extracted = extractContentBlocks(
                    blocks = listOf(msg.content),
                    structuredContent = null,
                    isError = false,
                    nameHintPrefix = "${name}_${idx + 1}",
                )
                val body = extracted.textParts.joinToString("\n").trim()
                if (body.isNotEmpty()) {
                    textParts.add("[$roleLabel]\n$body")
                }
                images.addAll(extracted.images)
                audios.addAll(extracted.audios)
                files.addAll(extracted.files)
            }
            McpContentResult(
                textParts = textParts,
                images = images,
                audios = audios,
                files = files,
            )
        }
    }

    private suspend inline fun <T> collectPaginated(
        fetchPage: suspend (cursor: String?) -> Pair<List<T>, String?>,
    ): List<T> {
        val collected = ArrayList<T>()
        val seenCursors = HashSet<String>()
        var cursor: String? = null
        var pages = 0
        while (pages < MAX_PAGINATION_PAGES) {
            pages++
            val (items, rawNext) = fetchPage(cursor)
            collected.addAll(items)
            val next = rawNext?.takeIf { it.isNotBlank() }
            if (next == null || !seenCursors.add(next)) break
            cursor = next
        }
        return collected
    }

    private suspend fun <T> withSession(
        server: McpServerConfig,
        secret: McpServerSecret?,
        block: suspend (Client) -> T,
    ): T {
        val session = ensureSession(server, secret)
        return try {
            block(session.client)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (!isRecoverableSessionError(e, session.transport)) throw e
            resetSessionIfSame(server.id, session, sendTerminate = false)
            val fresh = ensureSession(server, secret)
            block(fresh.client)
        }
    }

    private suspend fun ensureSession(
        server: McpServerConfig,
        secret: McpServerSecret?,
    ): ManagedSession {
        val url = server.url.trim()
        if (url.toHttpUrlOrNull() == null) {
            throw McpException("invalid_url", "Invalid MCP server URL: $url")
        }
        val authHeaders = buildAuthHeaders(secret)
        val fingerprint = SessionFingerprint(url = url, transport = server.transport, authHeaders = authHeaders)

        sessions[server.id]?.let { existing ->
            if (existing.fingerprint == fingerprint) return existing
        }

        val lock = serverLocks.computeIfAbsent(server.id) { Mutex() }
        return lock.withLock {
            sessions[server.id]?.let { existing ->
                if (existing.fingerprint == fingerprint) return@withLock existing
                sessions.remove(server.id, existing)
                closeSessionNow(existing)
            }
            val created = connectSession(fingerprint)
            sessions[server.id] = created
            created
        }
    }

    private suspend fun resetSessionIfSame(
        serverId: String,
        target: ManagedSession,
        sendTerminate: Boolean = true,
    ) {
        val lock = serverLocks.computeIfAbsent(serverId) { Mutex() }
        lock.withLock {
            if (sessions.remove(serverId, target)) {
                closeSessionNow(target, sendTerminate = sendTerminate)
            }
        }
    }

    private suspend fun connectSession(fingerprint: SessionFingerprint): ManagedSession {
        val customizer: HttpRequestBuilder.() -> Unit = {
            fingerprint.authHeaders.forEach { (k, v) ->
                headers.remove(k)
                headers.append(k, v)
            }
        }
        return when (fingerprint.transport) {
            McpTransport.STREAMABLE_HTTP -> connectSingle(fingerprint, useSse = false, customizer)
            McpTransport.SSE -> connectSingle(fingerprint, useSse = true, customizer)
            McpTransport.AUTO -> {
                try {
                    connectSingle(fingerprint, useSse = false, customizer)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    if (!shouldFallbackToSse(e)) throw e
                    connectSingle(fingerprint, useSse = true, customizer)
                }
            }
        }
    }

    private suspend fun connectSingle(
        fingerprint: SessionFingerprint,
        useSse: Boolean,
        customizer: HttpRequestBuilder.() -> Unit,
    ): ManagedSession {
        val client = Client(
            clientInfo = Implementation(
                name = "Rho",
                version = BuildConfig.VERSION_NAME,
            ),
            options = ClientOptions(
                capabilities = ClientCapabilities(),
            ),
        )
        val transport: Transport = if (useSse) {
            @Suppress("DEPRECATION")
            SseClientTransport(
                client = ktorClient,
                urlString = fingerprint.url,
                requestBuilder = customizer,
            )
        } else {
            StreamableHttpClientTransport(
                client = ktorClient,
                url = fingerprint.url,
                requestBuilder = customizer,
            )
        }
        try {
            withTimeout(CONNECT_TIMEOUT_MS) {
                client.connect(transport)
            }
            return ManagedSession(fingerprint = fingerprint, client = client, transport = transport)
        } catch (t: Throwable) {
            try { client.close() } catch (_: Throwable) {}
            try { transport.close() } catch (_: Throwable) {}
            throw t
        }
    }

    private fun closeSessionAsync(session: ManagedSession) {
        cleanupScope.launch { closeSessionNow(session) }
    }

    private suspend fun closeSessionNow(
        session: ManagedSession,
        sendTerminate: Boolean = true,
    ) {
        if (sendTerminate) {
            val streamable = session.transport as? StreamableHttpClientTransport
            if (streamable != null && streamable.sessionId != null) {
                try {
                    withTimeout(3_000L) { streamable.terminateSession() }
                } catch (_: Throwable) {}
            }
        }
        try { session.client.close() } catch (_: Throwable) {}
        try { session.transport.close() } catch (_: Throwable) {}
    }

    private fun extractContentBlocks(
        blocks: List<ContentBlock>,
        structuredContent: JsonObject?,
        isError: Boolean,
        nameHintPrefix: String,
    ): McpContentResult {
        val textParts = ArrayList<String>()
        val images = ArrayList<McpBinaryAttachment>()
        val audios = ArrayList<McpBinaryAttachment>()
        val files = ArrayList<McpBinaryAttachment>()
        var mediaIndex = 0

        for (block in blocks) {
            when (block) {
                is TextContent -> {
                    val t = block.text
                    if (t.isNotEmpty()) textParts.add(t)
                }
                is ImageContent -> {
                    mediaIndex++
                    val mime = block.mimeType.ifBlank { "image/png" }
                    val decoded = decodeBase64Attachment(
                        base64 = block.data,
                        mimeType = mime,
                        nameHint = "${sanitizeNameHint(nameHintPrefix)}_$mediaIndex",
                    )
                    decoded.onSuccess { images.add(it) }
                        .onFailure { err -> textParts.add("[image omitted: ${err.message}]") }
                }
                is AudioContent -> {
                    mediaIndex++
                    val mime = block.mimeType.ifBlank { "audio/mpeg" }
                    val decoded = decodeBase64Attachment(
                        base64 = block.data,
                        mimeType = mime,
                        nameHint = "${sanitizeNameHint(nameHintPrefix)}_audio_$mediaIndex",
                    )
                    decoded.onSuccess { audios.add(it) }
                        .onFailure { err -> textParts.add("[audio omitted: ${err.message}]") }
                }
                is EmbeddedResource -> {
                    appendResourceContents(
                        rc = block.resource,
                        defaultNameHint = sanitizeNameHint(nameHintPrefix),
                        textParts = textParts,
                        images = images,
                        audios = audios,
                        files = files,
                    )
                }
                is ResourceLink -> {
                    val meta = buildList {
                        block.mimeType?.takeIf { it.isNotBlank() }?.let { add(it) }
                        block.size?.let { add("${it}B") }
                    }.joinToString(", ")
                    val suffix = if (meta.isNotEmpty()) " ($meta)" else ""
                    val desc = block.description?.trim()?.takeIf { it.isNotEmpty() }?.let { " — $it" }.orEmpty()
                    textParts.add("[resource_link: ${block.name} -> ${block.uri}$suffix]$desc")
                }
            }
        }

        val structuredJson = structuredContent?.let {
            runCatching { json.encodeToString(JsonObject.serializer(), it) }.getOrNull()
        }

        return McpContentResult(
            textParts = textParts,
            images = images,
            audios = audios,
            files = files,
            structuredJson = structuredJson,
            isError = isError,
        )
    }

    private fun extractResourceContents(
        contents: List<ResourceContents>,
        defaultNameHint: String,
    ): McpContentResult {
        val textParts = ArrayList<String>()
        val images = ArrayList<McpBinaryAttachment>()
        val audios = ArrayList<McpBinaryAttachment>()
        val files = ArrayList<McpBinaryAttachment>()
        for (rc in contents) {
            appendResourceContents(rc, defaultNameHint, textParts, images, audios, files)
        }
        return McpContentResult(
            textParts = textParts,
            images = images,
            audios = audios,
            files = files,
        )
    }

    private fun appendResourceContents(
        rc: ResourceContents,
        defaultNameHint: String,
        textParts: MutableList<String>,
        images: MutableList<McpBinaryAttachment>,
        audios: MutableList<McpBinaryAttachment>,
        files: MutableList<McpBinaryAttachment>,
    ) {
        when (rc) {
            is TextResourceContents -> {
                val uri = rc.uri.trim()
                val text = rc.text
                if (text.isNotEmpty()) {
                    textParts.add(if (uri.isNotEmpty()) "[$uri]\n$text" else text)
                }
            }
            is BlobResourceContents -> {
                val mime = rc.mimeType?.ifBlank { null } ?: "application/octet-stream"
                val uriTail = rc.uri.substringAfterLast('/').substringBefore('?').substringBefore('#')
                val hint = sanitizeNameHint(uriTail.ifBlank { defaultNameHint })
                val decoded = decodeBase64Attachment(
                    base64 = rc.blob,
                    mimeType = mime,
                    nameHint = hint,
                    uri = rc.uri,
                )
                decoded.onSuccess { att ->
                    val lowerMime = mime.lowercase().substringBefore(';').trim()
                    when {
                        lowerMime.startsWith("image/") -> images.add(att)
                        lowerMime.startsWith("audio/") -> audios.add(att)
                        else -> files.add(att)
                    }
                }.onFailure { err ->
                    textParts.add("[resource ${rc.uri} omitted: ${err.message}]")
                }
            }
            else -> {
                textParts.add("[resource: ${rc.uri}]")
            }
        }
    }

    private fun decodeBase64Attachment(
        base64: String,
        mimeType: String,
        nameHint: String,
        uri: String? = null,
    ): Result<McpBinaryAttachment> = runCatching {
        val cleaned = base64.filterNot { it.isWhitespace() }
        require(cleaned.isNotEmpty()) { "empty base64 payload" }
        val estBytes = (cleaned.length * 3L) / 4L
        require(estBytes <= MAX_BINARY_ATTACHMENT_BYTES) {
            "payload exceeds ${MAX_BINARY_ATTACHMENT_BYTES / (1024 * 1024)}MB limit"
        }
        val decoded = Base64.getDecoder().decode(cleaned)
        require(decoded.isNotEmpty()) { "decoded binary payload is empty" }
        McpBinaryAttachment(
            bytes = decoded,
            mimeType = mimeType,
            nameHint = nameHint,
            uri = uri,
        )
    }

    private fun buildAuthHeaders(secret: McpServerSecret?): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        if (secret != null) {
            secret.headers.forEach { (k, v) ->
                if (k.isNotBlank() && v.isNotBlank()) map[k.trim()] = v.trim()
            }
            secret.bearerToken?.trim()?.takeIf { it.isNotEmpty() }?.let { token ->
                val hasAuth = map.keys.any { it.equals("Authorization", ignoreCase = true) }
                if (!hasAuth) {
                    map["Authorization"] = if (token.startsWith("Bearer ", ignoreCase = true)) token else "Bearer $token"
                }
            }
        }
        return map
    }

    private fun shouldFallbackToSse(error: Throwable): Boolean {
        val httpErr = findCause<StreamableHttpError>(error)
        if (httpErr != null) {
            val code = httpErr.code
            if (code == 401 || code == 403) return false
            if (code == 404 || code == 405 || code == 406) return true
            val msg = httpErr.message.orEmpty().lowercase()
            if ("unexpected content type" in msg || "text/event-stream" in msg) return true
        }
        val msg = collectMessages(error).lowercase()
        return "unexpected content type" in msg ||
            "405" in msg ||
            "406" in msg ||
            "method not allowed" in msg
    }

    private fun isRecoverableSessionError(error: Throwable, transport: Transport): Boolean {
        val httpErr = findCause<StreamableHttpError>(error)
        if (httpErr != null) {
            val code = httpErr.code
            if (code == 404) return true
            if (code == 400) {
                val lower = httpErr.message.orEmpty().lowercase()
                if ("session not found" in lower ||
                    "invalid session" in lower ||
                    "no valid session" in lower ||
                    "unknown session" in lower ||
                    "session expired" in lower ||
                    "server not initialized" in lower
                ) {
                    return true
                }
            }
        }
        val msg = collectMessages(error).lowercase()
        if ("session not found" in msg ||
            "session expired" in msg ||
            "not connected" in msg ||
            "transport closed" in msg ||
            "already closed" in msg
        ) {
            return true
        }
        // Only legacy persistent SSE needs reconnect on generic I/O drops; Streamable HTTP uses
        // independent POSTs and must not kill a live remote session on a transient network blip.
        @Suppress("DEPRECATION")
        return transport is SseClientTransport &&
            (findCause<IOException>(error) != null || "connection closed" in msg)
    }

    private inline fun <T> runMcpCatching(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: McpException) {
        Result.failure(e)
    } catch (e: Throwable) {
        Result.failure(mapException(e))
    }

    private fun mapException(error: Throwable): McpException {
        findCause<McpException>(error)?.let { return it }
        findCause<SdkMcpException>(error)?.let { sdkErr ->
            return McpException(
                code = sdkErr.code.toString(),
                message = sdkErr.message?.takeIf { it.isNotBlank() } ?: "MCP error (code=${sdkErr.code})",
            )
        }
        findCause<StreamableHttpError>(error)?.let { httpErr ->
            val codeStr = httpErr.code?.let { "http_$it" } ?: "http_error"
            val msg = httpErr.message?.takeIf { it.isNotBlank() }
                ?: "MCP server returned HTTP ${httpErr.code ?: "error"}"
            return McpException(code = codeStr, message = msg)
        }
        return McpException(
            code = "mcp_error",
            message = error.message?.takeIf { it.isNotBlank() } ?: error::class.java.simpleName,
        )
    }

    private inline fun <reified T : Throwable> findCause(error: Throwable): T? {
        var cur: Throwable? = error
        var depth = 0
        while (cur != null && depth < 12) {
            if (cur is T) return cur
            cur = cur.cause
            depth++
        }
        return null
    }

    private fun collectMessages(error: Throwable): String = buildString {
        var cur: Throwable? = error
        var depth = 0
        while (cur != null && depth < 8) {
            cur.message?.let { append(it).append('\n') }
            cur = cur.cause
            depth++
        }
    }

    private fun sanitizeNameHint(raw: String): String =
        raw.replace(SAFE_HINT_RE, "_").trim('_').take(40).ifBlank { "artifact" }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 30_000L
        private const val MAX_PAGINATION_PAGES = 20
        private const val MAX_BINARY_ATTACHMENT_BYTES = 20 * 1024 * 1024
        private val RPC_OPTIONS = RequestOptions(timeout = 90.seconds)
        private val SAFE_HINT_RE = Regex("[^a-zA-Z0-9._-]")
    }
}
