package app.rho.platform

import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import app.rho.core.data.RhoRepository
import app.rho.core.data.TextAttachmentValidator
import app.rho.core.data.TextFileCheckResult
import app.rho.core.model.Attachment
import app.rho.core.model.AttachmentImportResult
import app.rho.core.model.Modality
import app.rho.core.model.WorkspaceUploadMetadata
import app.rho.core.protocol.tools.ImageOutputFormat
import app.rho.core.protocol.tools.ImageReader
import app.rho.core.protocol.tools.ImageReaderSupport
import app.rho.core.protocol.tools.ImageTransformRequest
import app.rho.core.protocol.workspace.WorkspaceFs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

private const val MAX_USER_IMAGE_LONG_EDGE_PX = 2048
private const val MAX_LONG_UPLOAD_SHORT_EDGE_PX = 2048
private const val MAX_LONG_UPLOAD_PIXELS = 24_000_000L
private const val MAX_PRESERVE_LONG_IMAGE_BYTES = 12 * 1024 * 1024
private const val MAX_INLINE_IMAGE_BYTES = 4 * 1024 * 1024
private const val USER_IMAGE_JPEG_QUALITY = 88
private const val MAX_RAW_GIF_BYTES = 5 * 1024 * 1024
private const val MAX_RAW_IMAGE_READ_BYTES = 25 * 1024 * 1024
private const val MAX_USER_FILE_READ_BYTES = 50 * 1024 * 1024
private const val MAX_LINE_COUNT_PROBE_BYTES = 5 * 1024 * 1024

/**
 * Handles importing user-picked images and arbitrary files (up to 50 MB) into the conversation's
 * sandboxed workspace directory (`workspaces/<convId>/uploads/`), probing lightweight metadata,
 * and resolving persisted/legacy attachments for fallback non-tool requests.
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
                importGeneralFile(uri, rawMime, displayName, conversationId)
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
            val rawBytes = readAttachmentBytes(attachment.uri) ?: return null
            if (rawBytes.isEmpty()) return null
            val mime = attachment.mimeType.ifBlank { "image/jpeg" }
            val sendBytes: ByteArray
            val sendMime: String
            if (mime != "image/gif" && rawBytes.size > MAX_INLINE_IMAGE_BYTES) {
                val compressed = AndroidImageCompressor.compressToBytes(
                    bytes = rawBytes,
                    maxLongEdgePx = MAX_USER_IMAGE_LONG_EDGE_PX,
                    jpegQuality = USER_IMAGE_JPEG_QUALITY,
                )
                sendBytes = compressed?.bytes ?: rawBytes
                sendMime = compressed?.mimeType ?: mime
            } else {
                sendBytes = rawBytes
                sendMime = mime
            }
            val b64 = Base64.encodeToString(sendBytes, Base64.NO_WRAP)
            "data:$sendMime;base64,$b64"
        }.getOrNull()
    }

    /**
     * Fallback inline text resolver used ONLY when workspace tools are disabled or the active model
     * does not support tools. Guards against inlining large or binary files.
     */
    fun resolveTextContent(attachment: Attachment): String? {
        if (attachment.modality != Modality.FILE) return null
        val localBytes = repository.conversationStore.readStoredAttachmentBytes(attachment.uri)
        if (localBytes != null) {
            if (localBytes.size > TextAttachmentValidator.MAX_TEXT_FILE_BYTES) return null
            return when (val check = TextAttachmentValidator.validateTextFile(attachment.displayName, attachment.mimeType, localBytes)) {
                is TextFileCheckResult.ValidText -> check.textContent
                is TextFileCheckResult.Unsupported -> null
            }
        }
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

        val cleanMime = ImageReaderSupport.sniffImageMime(rawBytes)
            ?: rawMime.lowercase().substringBefore(';').trim().ifBlank { "image/jpeg" }
        val keepRawGif = cleanMime == "image/gif" && rawBytes.size <= MAX_RAW_GIF_BYTES
        val rawBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, rawBounds) }
        val rawW = rawBounds.outWidth
        val rawH = rawBounds.outHeight
        val isLongImage = rawW > 0 && rawH > 0 &&
            (max(rawW, rawH).toDouble() / min(rawW, rawH).toDouble()) > ImageReader.LONG_IMAGE_ASPECT_THRESHOLD

        val finalBytes: ByteArray
        val finalMime: String
        var width: Int? = rawW.takeIf { it > 0 }
        var height: Int? = rawH.takeIf { it > 0 }

        when {
            keepRawGif -> {
                finalBytes = rawBytes
                finalMime = cleanMime
            }
            isLongImage -> {
                val shortEdge = min(rawW, rawH)
                val totalPixels = rawW.toLong() * rawH.toLong()
                val standardFormat = cleanMime in setOf("image/jpeg", "image/png", "image/webp")
                if (standardFormat &&
                    shortEdge <= MAX_LONG_UPLOAD_SHORT_EDGE_PX &&
                    totalPixels <= MAX_LONG_UPLOAD_PIXELS &&
                    rawBytes.size <= MAX_PRESERVE_LONG_IMAGE_BYTES
                ) {
                    // Preserve native pixels so on-demand `read_image` slicing and `magick` stay sharp.
                    finalBytes = rawBytes
                    finalMime = cleanMime
                } else {
                    var scale = 1.0
                    if (shortEdge > MAX_LONG_UPLOAD_SHORT_EDGE_PX) {
                        scale = min(scale, MAX_LONG_UPLOAD_SHORT_EDGE_PX.toDouble() / shortEdge.toDouble())
                    }
                    if (totalPixels * scale * scale > MAX_LONG_UPLOAD_PIXELS) {
                        scale = min(scale, sqrt(MAX_LONG_UPLOAD_PIXELS.toDouble() / totalPixels.toDouble()))
                    }
                    val targetW = (rawW * scale).roundToInt().coerceAtLeast(1)
                    val targetH = (rawH * scale).roundToInt().coerceAtLeast(1)
                    val encoded = AndroidImageToolDriver.transform(
                        bytes = rawBytes,
                        request = ImageTransformRequest(
                            targetWidth = targetW,
                            targetHeight = targetH,
                            outputFormat = ImageOutputFormat.JPEG,
                            quality = USER_IMAGE_JPEG_QUALITY,
                        ),
                    )
                    finalBytes = encoded?.bytes ?: rawBytes
                    finalMime = encoded?.mimeType ?: cleanMime
                    width = encoded?.width?.takeIf { it > 0 } ?: width
                    height = encoded?.height?.takeIf { it > 0 } ?: height
                }
            }
            else -> {
                val compressed = AndroidImageCompressor.compressToBytes(
                    bytes = rawBytes,
                    maxLongEdgePx = MAX_USER_IMAGE_LONG_EDGE_PX,
                    jpegQuality = USER_IMAGE_JPEG_QUALITY,
                )
                finalBytes = compressed?.bytes ?: rawBytes
                finalMime = compressed?.mimeType ?: cleanMime
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                runCatching { BitmapFactory.decodeByteArray(finalBytes, 0, finalBytes.size, bounds) }
                width = compressed?.width?.takeIf { it > 0 } ?: bounds.outWidth.takeIf { it > 0 }
                height = compressed?.height?.takeIf { it > 0 } ?: bounds.outHeight.takeIf { it > 0 }
            }
        }

        val saved = repository.conversationStore.saveWorkspaceUploadBytes(
            scopeId = conversationId,
            bytes = finalBytes,
            modality = Modality.IMAGE,
            displayName = displayName,
            mimeType = finalMime,
            metadata = WorkspaceUploadMetadata(width = width, height = height),
        ) ?: return AttachmentImportResult.Unsupported(
            title = "保存图片失败",
            message = "无法将「$displayName」保存到会话工作区，请检查空间配额或可用存储。",
        )
        return AttachmentImportResult.Success(saved)
    }

    private fun importGeneralFile(
        uri: Uri,
        rawMime: String,
        displayName: String,
        conversationId: String?,
    ): AttachmentImportResult {
        val rawBytes = runCatching {
            context.contentResolver.openInputStream(uri)?.use {
                readBounded(it, MAX_USER_FILE_READ_BYTES + 1)
            }
        }.getOrNull() ?: return AttachmentImportResult.Unsupported(
            title = "无法读取文件",
            message = "无法读取「$displayName」，请重试或重新选择。",
        )
        if (rawBytes.size > MAX_USER_FILE_READ_BYTES) {
            return AttachmentImportResult.Unsupported(
                title = "文件过大",
                message = "「$displayName」超过 50 MB 的单文件上限，请拆分或压缩后再上传。",
            )
        }

        val sniffedMime = WorkspaceFs.sniffMimeFromBytes(rawBytes, displayName)
        val cleanRawMime = rawMime.lowercase().substringBefore(';').trim()
        val effectiveMime = when {
            sniffedMime != "application/octet-stream" && sniffedMime != "text/plain" -> sniffedMime
            cleanRawMime.isNotBlank() && cleanRawMime != "application/octet-stream" -> cleanRawMime
            else -> sniffedMime
        }

        val lineCount = if (rawBytes.size <= MAX_LINE_COUNT_PROBE_BYTES && !WorkspaceFs.isLikelyBinary(rawBytes)) {
            countLines(rawBytes)
        } else {
            null
        }

        val saved = repository.conversationStore.saveWorkspaceUploadBytes(
            scopeId = conversationId,
            bytes = rawBytes,
            modality = Modality.FILE,
            displayName = displayName,
            mimeType = effectiveMime,
            metadata = WorkspaceUploadMetadata(lineCount = lineCount),
        ) ?: return AttachmentImportResult.Unsupported(
            title = "保存文件失败",
            message = "无法将「$displayName」保存到会话工作区，请检查工作区配额（单会话上限 200 MB）或可用空间。",
        )

        val savedFile = File(saved.uri)
        val enriched = when {
            effectiveMime == "application/pdf" -> {
                val pages = repository.conversationStore.probePdfPageCount(savedFile)
                if (pages != null) saved.copy(pageCount = pages) else saved
            }
            effectiveMime.startsWith("video/") -> {
                probeVideoMetadata(savedFile)?.let { (w, h, dur) ->
                    saved.copy(width = w, height = h, durationMs = dur)
                } ?: saved
            }
            effectiveMime.startsWith("audio/") -> {
                val dur = probeAudioDurationMs(savedFile)
                if (dur != null) saved.copy(durationMs = dur) else saved
            }
            else -> saved
        }
        return AttachmentImportResult.Success(enriched)
    }

    private fun countLines(bytes: ByteArray): Int {
        if (bytes.isEmpty()) return 0
        var count = 0
        for (b in bytes) {
            if (b == '\n'.code.toByte()) count++
        }
        if (bytes.last() != '\n'.code.toByte()) count++
        return count
    }

    private fun probeVideoMetadata(file: File): Triple<Int?, Int?, Long?>? = runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
            val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
            val rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val dur = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            if (rot == 90 || rot == 270) Triple(h, w, dur) else Triple(w, h, dur)
        } finally {
            runCatching { retriever.release() }
        }
    }.getOrNull()

    private fun probeAudioDurationMs(file: File): Long? = runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?.takeIf { it > 0L }
        } finally {
            try {
                retriever.release()
            } catch (_: Throwable) {
            }
        }
    }.getOrNull()

    private fun readAttachmentBytes(uriOrPath: String): ByteArray? {
        repository.conversationStore.readStoredAttachmentBytes(uriOrPath)?.let { return it }
        val uri = Uri.parse(uriOrPath)
        return context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
    }

    private fun readBounded(stream: java.io.InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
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
