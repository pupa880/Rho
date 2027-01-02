package app.rho.core.data

import app.rho.core.model.ToolImageRef
import app.rho.core.protocol.llm.ToolImageAttachment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Base64
import java.util.UUID

private val UNSAFE_PATH_CHARS_RE = Regex("""[^a-zA-Z0-9._-]""")

/**
 * Persists compressed images returned by built-in tool calls (e.g. `read_image`) under app-private
 * storage so conversation JSON stays compact while thumbnails and retry vision context survive restarts.
 */
internal class ToolImageStorage(
    private val rootDir: File,
) {
    suspend fun save(
        conversationId: String?,
        attachment: ToolImageAttachment,
        width: Int,
        height: Int,
        byteSize: Int,
    ): ToolImageRef? = withContext(Dispatchers.IO) {
        val bytes = decodeDataUrlBytes(attachment.dataUrl) ?: return@withContext null
        if (bytes.isEmpty()) return@withContext null
        runCatching {
            val scopeDirName = sanitizeSegment(conversationId?.takeIf { it.isNotBlank() } ?: UNSCOPED_DIR)
            val dir = File(rootDir, scopeDirName)
            if (!dir.exists() && !dir.mkdirs()) return@runCatching null
            val ext = extensionForMime(attachment.mimeType)
            val target = File(dir, "${UUID.randomUUID()}.$ext")
            val tmp = File(dir, "${target.name}.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            ToolImageRef(
                path = target.absolutePath,
                mimeType = attachment.mimeType,
                sourceLabel = attachment.sourceLabel,
                detail = attachment.detail,
                width = width,
                height = height,
                byteSize = if (byteSize > 0) byteSize else bytes.size,
            )
        }.getOrNull()
    }

    fun loadAsAttachment(ref: ToolImageRef): ToolImageAttachment? {
        return runCatching {
            val file = File(ref.path)
            if (!file.isFile) return@runCatching null
            val bytes = file.readBytes()
            if (bytes.isEmpty()) return@runCatching null
            val mime = ref.mimeType.ifBlank { "image/jpeg" }
            val b64 = Base64.getEncoder().encodeToString(bytes)
            ToolImageAttachment(
                dataUrl = "data:$mime;base64,$b64",
                mimeType = mime,
                sourceLabel = ref.sourceLabel,
                detail = ref.detail,
            )
        }.getOrNull()
    }

    fun deleteConversationImages(conversationId: String) {
        runCatching {
            val scopeDirName = sanitizeSegment(conversationId)
            if (scopeDirName == UNSCOPED_DIR) return@runCatching
            val dir = File(rootDir, scopeDirName)
            if (dir.exists()) dir.deleteRecursively()
        }
    }

    private fun decodeDataUrlBytes(dataUrl: String): ByteArray? {
        val commaIdx = dataUrl.indexOf(',')
        if (commaIdx <= 0) return null
        val payload = dataUrl.substring(commaIdx + 1).trim()
        if (payload.isEmpty()) return null
        return runCatching { Base64.getMimeDecoder().decode(payload) }.getOrNull()
    }

    private fun extensionForMime(mimeType: String): String =
        when (mimeType.lowercase().substringBefore(';').trim()) {
            "image/png" -> "png"
            "image/gif" -> "gif"
            "image/webp" -> "webp"
            "image/avif" -> "avif"
            else -> "jpg"
        }

    private fun sanitizeSegment(raw: String): String =
        raw.replace(UNSAFE_PATH_CHARS_RE, "_").take(80).ifBlank { UNSCOPED_DIR }

    companion object {
        private const val UNSCOPED_DIR = "_unscoped"
    }
}
