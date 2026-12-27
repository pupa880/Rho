package app.rho.core.protocol

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * Compressed image payload ready to attach as a `data:` URL in vision LLM requests.
 */
data class CompressedImageResult(
    val dataUrl: String,
    val mimeType: String,
    val width: Int,
    val height: Int,
    val byteSize: Int,
)

/**
 * Platform-agnostic image compressor hook so `core/protocol` stays free of Android dependencies.
 */
fun interface ImageCompressor {
    fun compress(
        bytes: ByteArray,
        sourceMimeType: String,
        maxLongEdgePx: Int,
        jpegQuality: Int,
    ): CompressedImageResult?
}

data class ReadImageResult(
    val image: ToolImageAttachment,
    val width: Int,
    val height: Int,
    val byteSize: Int,
    val summary: String,
)

/**
 * Fetches an HTTP/HTTPS image (with optional Referer) or decodes a `data:image/...;base64,...` URI,
 * validates it as an image, and compresses it on-device for vision-capable models.
 */
class ImageReader(
    httpClient: OkHttpClient,
    private val compressor: ImageCompressor? = null,
    private val maxRawBytes: Int = MAX_RAW_IMAGE_BYTES,
    private val maxLongEdgePx: Int = DEFAULT_MAX_LONG_EDGE_PX,
    private val jpegQuality: Int = DEFAULT_JPEG_QUALITY,
) {
    private val client: OkHttpClient = httpClient.newBuilder()
        .callTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    suspend fun read(
        rawSource: String,
        defaultUserAgent: String,
        referer: String? = null,
        detail: String = "auto",
        workspaceFs: WorkspaceFs? = null,
    ): Result<ReadImageResult> = withContext(Dispatchers.IO) {
        runCatching {
            val source = rawSource.trim()
            require(source.isNotEmpty()) { "Missing required `url` argument." }

            val normalizedDetail = detail.trim().lowercase().let {
                if (it in setOf("low", "high", "auto")) it else "auto"
            }

            val (rawBytes, declaredMime, sourceLabel) = when {
                source.startsWith("data:", ignoreCase = true) -> decodeDataUrl(source)
                source.startsWith("http://", ignoreCase = true) || source.startsWith("https://", ignoreCase = true) ->
                    downloadHttpImage(source, defaultUserAgent, referer)
                workspaceFs != null -> readWorkspaceImage(source, workspaceFs)
                else -> downloadHttpImage(source, defaultUserAgent, referer)
            }

            val sniffedMime = sniffImageMime(rawBytes)
                ?: declaredMime.takeIf { it.startsWith("image/", ignoreCase = true) }
                ?: throw IllegalArgumentException("URL did not return a recognized image (content-type: $declaredMime).")

            val compressed = compressor?.compress(rawBytes, sniffedMime, maxLongEdgePx, jpegQuality)
            val finalDataUrl: String
            val finalMime: String
            val width: Int
            val height: Int
            val byteSize: Int

            if (compressed != null) {
                finalDataUrl = compressed.dataUrl
                finalMime = compressed.mimeType
                width = compressed.width
                height = compressed.height
                byteSize = compressed.byteSize
            } else {
                val b64 = Base64.getEncoder().encodeToString(rawBytes)
                finalDataUrl = "data:$sniffedMime;base64,$b64"
                finalMime = sniffedMime
                width = 0
                height = 0
                byteSize = rawBytes.size
            }

            val sizeKb = ((byteSize + 512) / 1024).coerceAtLeast(1)
            val dimText = if (width > 0 && height > 0) "${width}x${height}, " else ""
            val summary = "Loaded image ($dimText$finalMime, ${sizeKb}KB)"

            ReadImageResult(
                image = ToolImageAttachment(
                    dataUrl = finalDataUrl,
                    mimeType = finalMime,
                    sourceLabel = sourceLabel,
                    detail = normalizedDetail,
                ),
                width = width,
                height = height,
                byteSize = byteSize,
                summary = summary,
            )
        }
    }

    private fun readWorkspaceImage(rawPath: String, workspaceFs: WorkspaceFs): Triple<ByteArray, String, String> {
        val file = workspaceFs.resolve(rawPath)
        require(file.isFile) { "Workspace image file not found: $rawPath" }
        val bytes = workspaceFs.readBytes(rawPath, maxBytes = maxRawBytes.toLong())
        require(bytes.isNotEmpty()) { "Workspace image file is empty: $rawPath" }
        val mime = WorkspaceFs.sniffMimeFromBytes(bytes, file.name)
        val rel = workspaceFs.toRelativePath(file)
        return Triple(bytes, mime, rel)
    }

    private fun decodeDataUrl(dataUrl: String): Triple<ByteArray, String, String> {
        val commaIdx = dataUrl.indexOf(',')
        require(commaIdx > 5) { "Invalid data URL format." }
        val meta = dataUrl.substring(5, commaIdx)
        val payload = dataUrl.substring(commaIdx + 1).trim()
        require(meta.contains(";base64", ignoreCase = true)) { "Only base64 data URLs (`data:image/...;base64,...`) are supported." }
        val mime = meta.substringBefore(';').trim().lowercase().ifBlank { "image/png" }
        require(mime.startsWith("image/")) { "Unsupported data URL MIME type: $mime" }
        val cleaned = payload.filterNot { it.isWhitespace() }
        val estimatedBytes = (cleaned.length * 3L) / 4L
        require(estimatedBytes <= maxRawBytes) { "Decoded image exceeds ${maxRawBytes / (1024 * 1024)}MB limit." }
        val bytes = try {
            Base64.getDecoder().decode(cleaned)
        } catch (_: IllegalArgumentException) {
            throw IllegalArgumentException("Invalid base64 image payload.")
        }
        require(bytes.isNotEmpty()) { "Decoded image payload is empty." }
        return Triple(bytes, mime, "data-url ($mime)")
    }

    private fun downloadHttpImage(
        url: String,
        defaultUserAgent: String,
        referer: String?,
    ): Triple<ByteArray, String, String> {
        val parsed = url.toHttpUrlOrNull()
            ?: throw IllegalArgumentException("Invalid image URL: $url")
        require(parsed.scheme == "http" || parsed.scheme == "https") {
            "Only http:// and https:// image URLs (or data:image/...;base64,...) are supported."
        }
        val reqBuilder = Request.Builder()
            .url(parsed)
            .header("User-Agent", defaultUserAgent)
            .header("Accept", "image/avif,image/webp,image/png,image/jpeg,image/*;q=0.8,*/*;q=0.5")
        val ref = referer?.trim()?.takeIf { it.isNotEmpty() }
            ?: "${parsed.scheme}://${parsed.host}/"
        reqBuilder.header("Referer", ref)

        client.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("Image download failed (HTTP ${resp.code}).")
            }
            val body = resp.body
            val declaredLength = body.contentLength()
            if (declaredLength > maxRawBytes) {
                throw IllegalArgumentException("Image exceeds ${maxRawBytes / (1024 * 1024)}MB limit.")
            }
            val contentType = resp.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase().orEmpty()
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            body.byteStream().use { input ->
                var total = 0
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    total += read
                    if (total > maxRawBytes) {
                        throw IllegalArgumentException("Image exceeds ${maxRawBytes / (1024 * 1024)}MB limit.")
                    }
                    out.write(buffer, 0, read)
                }
            }
            val bytes = out.toByteArray()
            if (bytes.isEmpty()) throw IllegalStateException("Downloaded image is empty.")
            val shortLabel = parsed.encodedPath.substringAfterLast('/').take(40).ifBlank { parsed.host }
            return Triple(bytes, contentType, shortLabel)
        }
    }

    companion object {
        const val MAX_RAW_IMAGE_BYTES = 10 * 1024 * 1024
        const val DEFAULT_MAX_LONG_EDGE_PX = 1280
        const val DEFAULT_JPEG_QUALITY = 82
        private const val TIMEOUT_SECONDS = 20L

        internal fun sniffImageMime(bytes: ByteArray): String? {
            if (bytes.size >= 3 &&
                bytes[0] == 0xFF.toByte() &&
                bytes[1] == 0xD8.toByte() &&
                bytes[2] == 0xFF.toByte()
            ) return "image/jpeg"
            if (bytes.size >= 8 &&
                bytes[0] == 0x89.toByte() &&
                bytes[1] == 0x50.toByte() &&
                bytes[2] == 0x4E.toByte() &&
                bytes[3] == 0x47.toByte()
            ) return "image/png"
            if (bytes.size >= 6 &&
                bytes[0] == 'G'.code.toByte() &&
                bytes[1] == 'I'.code.toByte() &&
                bytes[2] == 'F'.code.toByte()
            ) return "image/gif"
            if (bytes.size >= 12 &&
                bytes[0] == 'R'.code.toByte() &&
                bytes[1] == 'I'.code.toByte() &&
                bytes[2] == 'F'.code.toByte() &&
                bytes[3] == 'F'.code.toByte() &&
                bytes[8] == 'W'.code.toByte() &&
                bytes[9] == 'E'.code.toByte() &&
                bytes[10] == 'B'.code.toByte() &&
                bytes[11] == 'P'.code.toByte()
            ) return "image/webp"
            return null
        }
    }
}
