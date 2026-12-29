package app.rho.core.protocol

import app.rho.BuildConfig
import app.rho.core.model.CoreJson
import app.rho.core.model.McpServerConfig
import app.rho.core.model.McpServerSecret
import app.rho.core.model.McpToolInfo
import app.rho.core.model.McpTransport
import app.rho.core.model.asArrayOrNull
import app.rho.core.model.asObjectOrNull
import app.rho.core.model.bool
import app.rho.core.model.str
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class McpException(
    val code: String,
    override val message: String,
) : RuntimeException(message)

/**
 * Lightweight remote MCP JSON-RPC 2.0 client over pure OkHttp.
 * Supports Streamable HTTP (preferred) with automatic fallback to legacy HTTP+SSE.
 * Tools only (`initialize`, `tools/list`, `tools/call`); returned images are summarized concisely
 * without auto-injecting into the vision channel.
 */
class McpClient(
    httpClient: OkHttpClient,
    private val json: Json = CoreJson.Default,
) {
    private val client: OkHttpClient = httpClient.newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .callTimeout(60, TimeUnit.SECONDS)
        .build()

    private val requestId = AtomicInteger(1)
    private val toolsCache = ConcurrentHashMap<String, List<McpToolInfo>>()
    private val sessionIds = ConcurrentHashMap<String, String>()

    fun getCachedTools(serverId: String): List<McpToolInfo>? = toolsCache[serverId]

    fun invalidateCache(serverId: String? = null) {
        if (serverId == null) {
            toolsCache.clear()
            sessionIds.clear()
        } else {
            toolsCache.remove(serverId)
            sessionIds.remove(serverId)
        }
    }

    suspend fun listTools(
        server: McpServerConfig,
        secret: McpServerSecret?,
        forceRefresh: Boolean = false,
    ): Result<List<McpToolInfo>> = withContext(Dispatchers.IO) {
        runCatching {
            if (!forceRefresh) {
                toolsCache[server.id]?.let { return@runCatching it }
            }
            val result = executeWithTransport(server, secret) { transport ->
                transport.initialize()
                transport.request("tools/list", buildJsonObject {})
            }
            val tools = parseToolsList(result)
            toolsCache[server.id] = tools
            tools
        }
    }

    suspend fun callTool(
        server: McpServerConfig,
        secret: McpServerSecret?,
        toolName: String,
        arguments: JsonObject,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val params = buildJsonObject {
                put("name", toolName)
                put("arguments", arguments)
            }
            val result = executeWithTransport(server, secret) { transport ->
                transport.initialize()
                transport.request("tools/call", params)
            }
            formatCallResult(result)
        }
    }

    private fun parseToolsList(result: JsonObject): List<McpToolInfo> {
        val arr = result.asArrayOrNull("tools").orEmpty()
        return arr.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val name = obj.str("name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val desc = obj.str("description").orEmpty().trim()
            val schemaObj = obj.asObjectOrNull("inputSchema") ?: obj.asObjectOrNull("input_schema")
            val schemaJson = schemaObj?.let { json.encodeToString(JsonObject.serializer(), it) } ?: "{}"
            McpToolInfo(name = name, description = desc, inputSchemaJson = schemaJson)
        }
    }

    private fun formatCallResult(result: JsonObject): String {
        val isError = result.bool("isError") == true
        val contentArr = result.asArrayOrNull("content").orEmpty()
        val parts = ArrayList<String>()
        for (elem in contentArr) {
            val obj = elem as? JsonObject ?: continue
            when (obj.str("type")?.lowercase()) {
                "text" -> obj.str("text")?.takeIf { it.isNotEmpty() }?.let { parts.add(it) }
                "image" -> {
                    val mime = obj.str("mimeType").orEmpty().ifBlank { "image/*" }
                    val b64Len = obj.str("data").orEmpty().length
                    val estKb = (((b64Len * 3L) / 4L) / 1024L).coerceAtLeast(1L)
                    parts.add("[image: $mime, ~${estKb}KB base64 omitted]")
                }
                "audio" -> {
                    val mime = obj.str("mimeType").orEmpty().ifBlank { "audio/*" }
                    parts.add("[audio: $mime omitted]")
                }
                "resource" -> {
                    val res = obj.asObjectOrNull("resource")
                    val uri = res?.str("uri").orEmpty()
                    val text = res?.str("text").orEmpty()
                    if (text.isNotBlank()) {
                        parts.add(if (uri.isNotBlank()) "[$uri]\n$text" else text)
                    } else {
                        parts.add("[resource: ${uri.ifBlank { "binary" }}]")
                    }
                }
                else -> {
                    parts.add(json.encodeToString(JsonObject.serializer(), obj))
                }
            }
        }
        if (parts.isEmpty()) {
            val structured = result.asObjectOrNull("structuredContent")
            if (structured != null) {
                parts.add(json.encodeToString(JsonObject.serializer(), structured))
            } else {
                parts.add(json.encodeToString(JsonObject.serializer(), result))
            }
        }
        val text = parts.joinToString("\n\n").trim()
        return if (isError) {
            throw McpException("tool_error", text.ifBlank { "MCP tool returned an error." })
        } else {
            text
        }
    }

    private fun <T> executeWithTransport(
        server: McpServerConfig,
        secret: McpServerSecret?,
        block: (TransportSession) -> T,
    ): T {
        val url = server.url.trim()
        if (url.toHttpUrlOrNull() == null) {
            throw McpException("invalid_url", "无效的 MCP 服务器地址：$url")
        }
        val authHeaders = buildAuthHeaders(secret)
        return when (server.transport) {
            McpTransport.STREAMABLE_HTTP -> {
                val session = StreamableHttpSession(server.id, url, authHeaders)
                block(session)
            }
            McpTransport.SSE -> {
                LegacySseSession(url, authHeaders).use { session -> block(session) }
            }
            McpTransport.AUTO -> {
                try {
                    val session = StreamableHttpSession(server.id, url, authHeaders)
                    block(session)
                } catch (e: McpException) {
                    if (e.code == "fallback_sse") {
                        LegacySseSession(url, authHeaders).use { session -> block(session) }
                    } else {
                        throw e
                    }
                }
            }
        }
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

    private interface TransportSession {
        fun initialize()
        fun request(method: String, params: JsonObject): JsonObject
    }

    private inner class StreamableHttpSession(
        private val serverId: String,
        private val url: String,
        private val authHeaders: Map<String, String>,
    ) : TransportSession {
        private var initialized = false

        override fun initialize() {
            if (initialized) return
            val initParams = buildJsonObject {
                put("protocolVersion", PROTOCOL_VERSION)
                put("capabilities", buildJsonObject {})
                put(
                    "clientInfo",
                    buildJsonObject {
                        put("name", "Rho")
                        put("version", BuildConfig.VERSION_NAME)
                    }
                )
            }
            request("initialize", initParams)
            sendNotification("notifications/initialized")
            initialized = true
        }

        private fun sendNotification(method: String) {
            val payload = buildJsonObject {
                put("jsonrpc", "2.0")
                put("method", method)
            }
            val req = newPostRequest(payload)
            runCatching {
                client.newCall(req).execute().use { /* ignore body for notification */ }
            }
        }

        override fun request(method: String, params: JsonObject): JsonObject {
            val id = requestId.getAndIncrement()
            val payload = buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id)
                put("method", method)
                put("params", params)
            }
            client.newCall(newPostRequest(payload)).execute().use { resp ->
                resp.header("Mcp-Session-Id")?.takeIf { it.isNotBlank() }?.let {
                    sessionIds[serverId] = it
                }
                if (resp.code == 404 || resp.code == 405 || resp.code == 406) {
                    // Retry once without stale session id if server dropped it
                    if (sessionIds.remove(serverId) != null && resp.code == 404) {
                        return request(method, params)
                    }
                    throw McpException("fallback_sse", "HTTP ${resp.code} from Streamable HTTP endpoint")
                }
                val contentType = resp.header("Content-Type")?.lowercase().orEmpty()
                val body = resp.body.string()
                if (!resp.isSuccessful) {
                    if (method == "initialize" && body.contains("event:", ignoreCase = true)) {
                        throw McpException("fallback_sse", "Endpoint appears to use legacy SSE")
                    }
                    throw McpException("http_${resp.code}", "MCP 服务器返回 HTTP ${resp.code}：${body.take(240)}")
                }
                val rpcObj = if (contentType.contains("text/event-stream")) {
                    extractRpcFromSseText(body, id)
                } else {
                    runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
                }
                if (rpcObj == null) {
                    if (method == "initialize") {
                        throw McpException("fallback_sse", "Non-JSON response on Streamable HTTP initialize")
                    }
                    throw McpException("parse_error", "MCP 响应格式异常：${body.take(200)}")
                }
                return unwrapRpcResult(rpcObj)
            }
        }

        private fun newPostRequest(payload: JsonObject): Request {
            val builder = Request.Builder()
                .url(url)
                .header("Accept", "application/json, text/event-stream")
                .header("Content-Type", "application/json")
            sessionIds[serverId]?.let { builder.header("Mcp-Session-Id", it) }
            authHeaders.forEach { (k, v) -> builder.header(k, v) }
            val bodyStr = json.encodeToString(JsonObject.serializer(), payload)
            return builder.post(bodyStr.toRequestBody(JSON_MEDIA_TYPE)).build()
        }
    }

    private inner class LegacySseSession(
        private val sseUrl: String,
        private val authHeaders: Map<String, String>,
    ) : TransportSession, AutoCloseable {
        private var sseCall: okhttp3.Call? = null
        private var response: okhttp3.Response? = null
        private var reader: BufferedReader? = null
        private var messageEndpoint: String? = null
        private var initialized = false

        private fun ensureConnected() {
            if (messageEndpoint != null) return
            val builder = Request.Builder()
                .url(sseUrl)
                .header("Accept", "text/event-stream")
            authHeaders.forEach { (k, v) -> builder.header(k, v) }
            val call = client.newCall(builder.build())
            sseCall = call
            val resp = call.execute()
            response = resp
            if (!resp.isSuccessful) {
                throw McpException("http_${resp.code}", "连接 MCP SSE 端点失败（HTTP ${resp.code}）")
            }
            val br = BufferedReader(InputStreamReader(resp.body.byteStream(), StandardCharsets.UTF_8))
            reader = br
            val baseHttpUrl = sseUrl.toHttpUrlOrNull()
                ?: throw McpException("invalid_url", "无效的 MCP SSE 地址")
            while (true) {
                val (evName, data) = readNextSseEvent(br)
                    ?: throw McpException("sse_closed", "MCP SSE 连接提前关闭，未收到 endpoint 事件")
                if (evName == "endpoint" && data.isNotBlank()) {
                    val resolved = baseHttpUrl.resolve(data.trim())
                        ?: throw McpException("invalid_endpoint", "无效的 MCP 消息端点：$data")
                    messageEndpoint = resolved.toString()
                    return
                }
            }
        }

        override fun initialize() {
            if (initialized) return
            ensureConnected()
            val initParams = buildJsonObject {
                put("protocolVersion", LEGACY_PROTOCOL_VERSION)
                put("capabilities", buildJsonObject {})
                put(
                    "clientInfo",
                    buildJsonObject {
                        put("name", "Rho")
                        put("version", BuildConfig.VERSION_NAME)
                    }
                )
            }
            request("initialize", initParams)
            val endpoint = messageEndpoint ?: return
            val notify = buildJsonObject {
                put("jsonrpc", "2.0")
                put("method", "notifications/initialized")
            }
            val builder = Request.Builder()
                .url(endpoint)
                .header("Content-Type", "application/json")
            authHeaders.forEach { (k, v) -> builder.header(k, v) }
            val bodyStr = json.encodeToString(JsonObject.serializer(), notify)
            runCatching {
                client.newCall(builder.post(bodyStr.toRequestBody(JSON_MEDIA_TYPE)).build()).execute().use { }
            }
            initialized = true
        }

        override fun request(method: String, params: JsonObject): JsonObject {
            ensureConnected()
            val endpoint = messageEndpoint
                ?: throw McpException("invalid_endpoint", "MCP SSE 端点未就绪")
            val id = requestId.getAndIncrement()
            val payload = buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id)
                put("method", method)
                put("params", params)
            }
            val builder = Request.Builder()
                .url(endpoint)
                .header("Content-Type", "application/json")
            authHeaders.forEach { (k, v) -> builder.header(k, v) }
            val bodyStr = json.encodeToString(JsonObject.serializer(), payload)
            client.newCall(builder.post(bodyStr.toRequestBody(JSON_MEDIA_TYPE)).build()).execute().use { resp ->
                if (!resp.isSuccessful && resp.code != 202) {
                    val errText = resp.body.string()
                    throw McpException("http_${resp.code}", "MCP SSE POST 失败（HTTP ${resp.code}）：${errText.take(200)}")
                }
            }
            val br = reader ?: throw McpException("sse_closed", "SSE 流已关闭")
            while (true) {
                val (evName, data) = readNextSseEvent(br)
                    ?: throw McpException("sse_closed", "等待 MCP 响应时 SSE 流已关闭")
                if (evName != "message" && evName.isNotEmpty()) continue
                val obj = runCatching { json.parseToJsonElement(data) as? JsonObject }.getOrNull() ?: continue
                val respId = (obj["id"] as? JsonPrimitive)?.content?.toIntOrNull()
                if (respId == id) {
                    return unwrapRpcResult(obj)
                }
            }
        }

        override fun close() {
            runCatching { sseCall?.cancel() }
            runCatching { reader?.close() }
            runCatching { response?.close() }
        }
    }

    private fun extractRpcFromSseText(sseBody: String, expectedId: Int): JsonObject? {
        val br = BufferedReader(sseBody.reader())
        var lastObj: JsonObject? = null
        while (true) {
            val (_, data) = readNextSseEvent(br) ?: break
            if (data.isBlank() || data.trim() == "[DONE]") continue
            val obj = runCatching { json.parseToJsonElement(data) as? JsonObject }.getOrNull() ?: continue
            lastObj = obj
            val respId = (obj["id"] as? JsonPrimitive)?.content?.toIntOrNull()
            if (respId == expectedId) return obj
        }
        return lastObj
    }

    private fun readNextSseEvent(reader: BufferedReader): Pair<String, String>? {
        var eventName = ""
        val dataLines = ArrayList<String>()
        while (true) {
            val line = reader.readLine() ?: return if (dataLines.isNotEmpty() || eventName.isNotEmpty()) {
                eventName to dataLines.joinToString("\n")
            } else {
                null
            }
            if (line.isEmpty()) {
                if (dataLines.isNotEmpty() || eventName.isNotEmpty()) {
                    return eventName to dataLines.joinToString("\n")
                }
                continue
            }
            if (line.startsWith(":")) continue
            when {
                line.startsWith("event:") -> eventName = line.substring(6).trim()
                line.startsWith("data:") -> dataLines.add(line.substring(5).trimStart())
            }
        }
    }

    private fun unwrapRpcResult(rpc: JsonObject): JsonObject {
        val errObj = rpc.asObjectOrNull("error")
        if (errObj != null) {
            val msg = errObj.str("message").orEmpty().ifBlank { "MCP JSON-RPC error" }
            val code = errObj.str("code").orEmpty().ifBlank { "rpc_error" }
            throw McpException(code, msg)
        }
        return rpc.asObjectOrNull("result")
            ?: throw McpException("invalid_result", "MCP 响应缺少 result 字段")
    }

    companion object {
        private const val PROTOCOL_VERSION = "2025-03-26"
        private const val LEGACY_PROTOCOL_VERSION = "2024-11-05"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
