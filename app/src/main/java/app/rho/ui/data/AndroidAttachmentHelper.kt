package app.rho.ui.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import app.rho.core.data.RhoRepository
import app.rho.core.data.TextAttachmentValidator
import app.rho.core.data.TextFileCheckResult
import app.rho.core.model.Attachment
import app.rho.core.model.Modality
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

private const val MAX_USER_IMAGE_LONG_EDGE_PX = 2048
private const val USER_IMAGE_JPEG_QUALITY = 88
private const val MAX_RAW_GIF_BYTES = 5 * 1024 * 1024
private const val MAX_RAW_IMAGE_READ_BYTES = 25 * 1024 * 1024

sealed interface AttachmentImportResult {
    data class Success(val attachment: Attachment) : AttachmentImportResult
    data class Unsupported(val title: String, val message: String) : AttachmentImportResult
}

/**
 * Handles importing user-picked images and text files into app-private storage, validating
 * text formats explicitly, and resolving persisted/legacy attachments for LLM requests.
 */
internal class AndroidAttachmentHelper(
    private val context: Context,
    private val repository: RhoRepository,
) {
    suspend fun importFromUri(
        uri: Uri,
        conversationId: String?,
        deleteSourceCacheFile: Boolean = false,
    ): AttachmentImportResult = withContext(Dispatchers.IO) {
        val cr = context.contentResolver
        val rawMime = cr.getType(uri).orEmpty()
        val displayName = queryDisplayName(uri) ?: uri.lastPathSegment ?: "附件"
        val isImage = TextAttachmentValidator.isImageMimeOrExtension(displayName, rawMime)

        try {
            if (isImage) {
                importImage(uri, rawMime, displayName, conversationId)
            } else {
                importTextFile(uri, rawMime, displayName, conversationId)
            }
        } finally {
            if (deleteSourceCacheFile) {
                deleteTempCameraCacheFile(uri)
            }
        }
    }

    fun encodeImageToDataUrl(attachment: Attachment): String? {
        if (attachment.modality != Modality.IMAGE) return null
        return runCatching {
            val bytes = readAttachmentBytes(attachment.uri) ?: return null
            if (bytes.isEmpty()) return null
            val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
            val mime = attachment.mimeType.ifBlank { "image/jpeg" }
            "data:$mime;base64,$b64"
        }.getOrNull()
    }

    fun resolveTextContent(attachment: Attachment): String? {
        if (attachment.modality != Modality.FILE) return null
        repository.readStoredAttachmentText(attachment.uri)?.let { return it }
        return runCatching {
            val uri = Uri.parse(attachment.uri)
            val bytes = context.contentResolver.openInputStream(uri)?.use {
                readBounded(it, TextAttachmentValidator.MAX_TEXT_FILE_BYTES + 1)
            } ?: return null
            when (val check = TextAttachmentValidator.validateTextFile(attachment.displayName, attachment.mimeType, bytes)) {
                is TextFileCheckResult.ValidText -> check.textContent
                is TextFileCheckResult.Unsupported -> null
            }
        }.getOrNull()
    }

    fun queryDisplayName(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
    }.getOrNull()

    private fun importImage(
        uri: Uri,
        rawMime: String,
        displayName: String,
        conversationId: String?,
    ): AttachmentImportResult {
        val rawBytes = runCatching {
            context.contentResolver.openInputStream(uri)?.use {
                readBounded(it, MAX_RAW_IMAGE_READ_BYTES + 1)
            }
        }.getOrNull() ?: return AttachmentImportResult.Unsupported(
            title = "无法读取图片",
            message = "无法读取「$displayName」，请重试或重新选择。",
        )
        if (rawBytes.isEmpty()) {
            return AttachmentImportResult.Unsupported(
                title = "无法读取图片",
                message = "「$displayName」内容为空。",
            )
        }
        if (rawBytes.size > MAX_RAW_IMAGE_READ_BYTES) {
            return AttachmentImportResult.Unsupported(
                title = "图片过大",
                message = "「$displayName」超过 25 MB，请压缩后再上传。",
            )
        }

        val cleanMime = rawMime.lowercase().substringBefore(';').trim().ifBlank { "image/jpeg" }
        val keepRawGif = cleanMime == "image/gif" && rawBytes.size <= MAX_RAW_GIF_BYTES
        val compressed = if (keepRawGif) {
            null
        } else {
            AndroidImageCompressor.compressToBytes(
                bytes = rawBytes,
                maxLongEdgePx = MAX_USER_IMAGE_LONG_EDGE_PX,
                jpegQuality = USER_IMAGE_JPEG_QUALITY,
            )
        }
        val finalBytes = compressed?.bytes ?: rawBytes
        val finalMime = compressed?.mimeType ?: cleanMime
        val saved = repository.saveUserAttachmentBytes(
            scopeId = conversationId,
            bytes = finalBytes,
            modality = Modality.IMAGE,
            displayName = displayName,
            mimeType = finalMime,
        ) ?: return AttachmentImportResult.Unsupported(
            title = "保存图片失败",
            message = "无法将「$displayName」保存到本地存储，请检查可用空间。",
        )
        return AttachmentImportResult.Success(saved)
    }

    private fun importTextFile(
        uri: Uri,
        rawMime: String,
        displayName: String,
        conversationId: String?,
    ): AttachmentImportResult {
        val maxRead = TextAttachmentValidator.MAX_TEXT_FILE_BYTES + 1
        val rawBytes = runCatching {
            context.contentResolver.openInputStream(uri)?.use { readBounded(it, maxRead) }
        }.getOrNull() ?: return AttachmentImportResult.Unsupported(
            title = "无法读取文件",
            message = "无法读取「$displayName」，请重试或重新选择。",
        )

        return when (val check = TextAttachmentValidator.validateTextFile(displayName, rawMime, rawBytes)) {
            is TextFileCheckResult.Unsupported -> AttachmentImportResult.Unsupported(
                title = check.title,
                message = check.message,
            )

            is TextFileCheckResult.ValidText -> {
                val utf8Bytes = check.textContent.toByteArray(Charsets.UTF_8)
                val saved = repository.saveUserAttachmentBytes(
                    scopeId = conversationId,
                    bytes = utf8Bytes,
                    modality = Modality.FILE,
                    displayName = displayName,
                    mimeType = check.normalizedMimeType,
                ) ?: return AttachmentImportResult.Unsupported(
                    title = "保存文件失败",
                    message = "无法将「$displayName」保存到本地存储，请检查可用空间。",
                )
                AttachmentImportResult.Success(saved)
            }
        }
    }

    private fun readAttachmentBytes(uriOrPath: String): ByteArray? {
        repository.readStoredAttachmentBytes(uriOrPath)?.let { return it }
        val uri = Uri.parse(uriOrPath)
        return context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
    }

    private fun readBounded(stream: java.io.InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (total < maxBytes) {
            val toRead = minOf(buf.size, maxBytes - total)
            val n = stream.read(buf, 0, toRead)
            if (n <= 0) break
            out.write(buf, 0, n)
            total += n
        }
        return out.toByteArray()
    }

    private fun deleteTempCameraCacheFile(uri: Uri) {
        runCatching {
            val name = uri.lastPathSegment ?: return@runCatching
            val cameraDir = File(context.cacheDir, "camera")
            val candidate = File(cameraDir, name)
            if (candidate.canonicalPath.startsWith(cameraDir.canonicalPath + File.separator) && candidate.isFile) {
                candidate.delete()
            }
        }
    }
}
