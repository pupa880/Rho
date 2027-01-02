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
import io.modelcontextprotocol.kotlin.sdk.shared.RequestOptions
import io.modelcontextprotocol.kotlin.sdk.shared.Transport
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequest
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequestParams
import io.modelcontextprotocol.kotlin.sdk.types.ClientCapabilities
import io.modelcontextprotocol.kotlin.sdk.types.GetPromptRequest
import io.modelcontextprotocol.kotlin.sdk.types.GetPromptRequestParams
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ListPromptsRequest
import io.modelcontextprotocol.kotlin.sdk.types.ListResourceTemplatesRequest
import io.modelcontextprotocol.kotlin.sdk.types.ListResourcesRequest
import io.modelcontextprotocol.kotlin.sdk.types.ListToolsRequest
import io.modelcontextprotocol.kotlin.sdk.types.PaginatedRequestParams
import io.modelcontextprotocol.kotlin.sdk.types.ReadResourceRequest
import io.modelcontextprotocol.kotlin.sdk.types.ReadResourceRequestParams
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds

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
                json = json,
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
                    json = json,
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

    private inline fun <T> runMcpCatching(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: McpException) {
        Result.failure(e)
    } catch (e: Throwable) {
        Result.failure(mapException(e))
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 30_000L
        private const val MAX_PAGINATION_PAGES = 20
        private val RPC_OPTIONS = RequestOptions(timeout = 90.seconds)
    }
}
