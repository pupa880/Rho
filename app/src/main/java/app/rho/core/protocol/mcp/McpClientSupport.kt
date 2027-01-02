package app.rho.core.protocol.mcp

import app.rho.core.model.CoreJson
import app.rho.core.model.McpResourceInfo
import app.rho.core.model.McpResourceTemplateInfo
import app.rho.core.model.McpServerSecret
import io.modelcontextprotocol.kotlin.sdk.client.SseClientTransport
import io.modelcontextprotocol.kotlin.sdk.client.StreamableHttpError
import io.modelcontextprotocol.kotlin.sdk.shared.Transport
import io.modelcontextprotocol.kotlin.sdk.types.AudioContent
import io.modelcontextprotocol.kotlin.sdk.types.BlobResourceContents
import io.modelcontextprotocol.kotlin.sdk.types.ContentBlock
import io.modelcontextprotocol.kotlin.sdk.types.EmbeddedResource
import io.modelcontextprotocol.kotlin.sdk.types.ImageContent
import io.modelcontextprotocol.kotlin.sdk.types.ResourceContents
import io.modelcontextprotocol.kotlin.sdk.types.ResourceLink
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.TextResourceContents
import io.modelcontextprotocol.kotlin.sdk.types.McpException as SdkMcpException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.IOException
import java.util.Base64

private const val MAX_BINARY_ATTACHMENT_BYTES = 20 * 1024 * 1024
private val SAFE_HINT_RE = Regex("[^a-zA-Z0-9._-]")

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

internal fun extractContentBlocks(
    blocks: List<ContentBlock>,
    structuredContent: JsonObject?,
    isError: Boolean,
    nameHintPrefix: String,
    json: Json = CoreJson.Default,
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

internal fun extractResourceContents(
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

internal fun appendResourceContents(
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

internal fun decodeBase64Attachment(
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

internal fun buildAuthHeaders(secret: McpServerSecret?): Map<String, String> {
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

internal fun shouldFallbackToSse(error: Throwable): Boolean {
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

internal fun isRecoverableSessionError(error: Throwable, transport: Transport): Boolean {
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

internal fun mapException(error: Throwable): McpException {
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

internal inline fun <reified T : Throwable> findCause(error: Throwable): T? {
    var cur: Throwable? = error
    var depth = 0
    while (cur != null && depth < 12) {
        if (cur is T) return cur
        cur = cur.cause
        depth++
    }
    return null
}

internal fun collectMessages(error: Throwable): String = buildString {
    var cur: Throwable? = error
    var depth = 0
    while (cur != null && depth < 8) {
        cur.message?.let { append(it).append('\n') }
        cur = cur.cause
        depth++
    }
}

internal fun sanitizeNameHint(raw: String): String =
    raw.replace(SAFE_HINT_RE, "_").trim('_').take(40).ifBlank { "artifact" }
