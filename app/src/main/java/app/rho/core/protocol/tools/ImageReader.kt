package app.rho.core.protocol.tools

import app.rho.core.protocol.llm.ProtocolJson
import app.rho.core.protocol.llm.ToolImageAttachment
import app.rho.core.protocol.workspace.WorkspaceFs
import app.rho.shell.core.ImageHeaderSniffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.LinkedHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.min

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

data class ReadImageItem(
    val image: ToolImageAttachment,
    val width: Int,
    val height: Int,
    val byteSize: Int,
    val sliceIndex: Int? = null,
    val sourceRect: ImageRect? = null,
)

data class ReadImageResult(
    val image: ToolImageAttachment,
    val width: Int,
    val height: Int,
    val byteSize: Int,
    val summary: String,
    val items: List<ReadImageItem> = listOf(ReadImageItem(image, width, height, byteSize)),
    val origWidth: Int = width,
    val origHeight: Int = height,
    val totalSlices: Int = 1,
    val sourceLabel: String = image.sourceLabel,
)

internal enum class SliceAxis(val label: String) {
    VERTICAL("vertical"),
    HORIZONTAL("horizontal"),
}

internal data class LongImageSlicePlan(
    val axis: SliceAxis,
    val overlapPx: Int,
    val rects: List<ImageRect>,
)

/**
 * Fetches an HTTP/HTTPS image (with optional Referer), decodes a `data:image/...;base64,...` URI,
 * or reads a workspace image file, validates it, and prepares legible compressed image(s) for
 * vision-capable models (with automatic overlapping paginated slicing for long/wide images).
 */
class ImageReader(
    httpClient: OkHttpClient,
    private val compressor: ImageCompressor? = null,
    private val imageDriver: ImageToolDriver? = null,
    private val maxRawBytes: Int = MAX_RAW_IMAGE_BYTES,
    private val maxLongEdgePx: Int = DEFAULT_MAX_LONG_EDGE_PX,
    private val highDetailMaxLongEdgePx: Int = HIGH_DETAIL_MAX_LONG_EDGE_PX,
    private val jpegQuality: Int = DEFAULT_JPEG_QUALITY,
    private val nowProvider: () -> Long = { System.currentTimeMillis() },
) {
    private val client: OkHttpClient = httpClient.newBuilder()
        .callTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private data class CachedRawImage(
        val bytes: ByteArray,
        val declaredMime: String,
        val sourceLabel: String,
        val cachedAtMs: Long,
    )

    private val rawCacheLock = Any()
    private val rawCache = LinkedHashMap<String, CachedRawImage>(RAW_CACHE_MAX_ENTRIES + 1, 0.75f, true)
    private var rawCacheTotalBytes: Long = 0L

    suspend fun read(
        rawSource: String,
        defaultUserAgent: String,
        referer: String? = null,
        detail: String = "auto",
        workspaceFs: WorkspaceFs? = null,
        slices: String? = null,
    ): Result<ReadImageResult> = withContext(Dispatchers.IO) {
        ProtocolJson.cancellableRunCatching {
            val source = rawSource.trim()
            require(source.isNotEmpty()) { "Missing required `url` argument." }

            val normalizedDetail = detail.trim().lowercase().let {
                if (it in setOf("low", "high", "auto")) it else "auto"
            }
            val cleanSlicesSpec = slices?.trim()?.takeIf { it.isNotEmpty() }

            val (rawBytes, declaredMime, sourceLabel) = when {
                source.startsWith("data:", ignoreCase = true) ->
                    ImageReaderSupport.decodeDataUrl(source, maxRawBytes)
                source.startsWith("http://", ignoreCase = true) || source.startsWith("https://", ignoreCase = true) ->
                    downloadHttpImageCached(source, defaultUserAgent, referer)
                workspaceFs != null ->
                    ImageReaderSupport.readWorkspaceImage(source, workspaceFs, maxRawBytes)
                else -> downloadHttpImageCached(source, defaultUserAgent, referer)
            }

            processRawImage(
                rawBytes = rawBytes,
                declaredMime = declaredMime,
                sourceLabel = sourceLabel,
                normalizedDetail = normalizedDetail,
                cleanSlicesSpec = cleanSlicesSpec,
            )
        }
    }

    suspend fun readFromBytes(
        rawBytes: ByteArray,
        declaredMime: String,
        sourceLabel: String,
        detail: String = "auto",
    ): Result<ReadImageResult> = withContext(Dispatchers.IO) {
        runCatching {
            require(rawBytes.isNotEmpty()) { "Image payload is empty." }
            require(rawBytes.size <= maxRawBytes) {
                "Image exceeds ${maxRawBytes / (1024 * 1024)}MB limit."
            }
            val normalizedDetail = detail.trim().lowercase().let {
                if (it in setOf("low", "high", "auto")) it else "auto"
            }
            processRawImage(
                rawBytes = rawBytes,
                declaredMime = declaredMime,
                sourceLabel = sourceLabel,
                normalizedDetail = normalizedDetail,
                cleanSlicesSpec = null,
            )
        }
    }

    private fun processRawImage(
        rawBytes: ByteArray,
        declaredMime: String,
        sourceLabel: String,
        normalizedDetail: String,
        cleanSlicesSpec: String?,
    ): ReadImageResult {
        val sniffedMime = sniffImageMime(rawBytes)
            ?: declaredMime.takeIf { it.startsWith("image/", ignoreCase = true) }
            ?: throw IllegalArgumentException("Payload did not contain a recognized image (content-type: $declaredMime).")

        val bounds = probeOriginalBounds(rawBytes, sniffedMime)
        val origW = bounds?.width ?: 0
        val origH = bounds?.height ?: 0

        val singleMaxEdge = when (normalizedDetail) {
            "low" -> min(maxLongEdgePx, LOW_DETAIL_MAX_LONG_EDGE_PX)
            "high" -> highDetailMaxLongEdgePx
            else -> maxLongEdgePx
        }
        val tileMaxEdge = when (normalizedDetail) {
            "high" -> HIGH_DETAIL_TILE_MAX_LONG_EDGE_PX
            else -> DEFAULT_TILE_MAX_LONG_EDGE_PX
        }

        val isLong = shouldAutoSlice(origW, origH, singleMaxEdge)
        return if (isLong && normalizedDetail != "low" && imageDriver != null) {
            readLongImageSlices(
                rawBytes = rawBytes,
                origW = origW,
                origH = origH,
                sourceLabel = sourceLabel,
                detail = normalizedDetail,
                tileMaxEdge = tileMaxEdge,
                slicesSpec = cleanSlicesSpec,
            )
        } else {
            // Validate slices syntax even on non-long images so malformed arguments fail clearly.
            if (cleanSlicesSpec != null) {
                parseSliceIndices(cleanSlicesSpec, totalSlices = 1).exceptionOrNull()?.let { throw it }
            }
            readSingleImage(
                rawBytes = rawBytes,
                sniffedMime = sniffedMime,
                origW = origW,
                origH = origH,
                sourceLabel = sourceLabel,
                detail = normalizedDetail,
                singleMaxEdge = singleMaxEdge,
                slicesRequestedOnNonLong = cleanSlicesSpec != null && !isLong,
            )
        }
    }

    private fun readLongImageSlices(
        rawBytes: ByteArray,
        origW: Int,
        origH: Int,
        sourceLabel: String,
        detail: String,
        tileMaxEdge: Int,
        slicesSpec: String?,
    ): ReadImageResult {
        val driver = requireNotNull(imageDriver)
        val plan = planLongImageSlices(origW, origH, tileMaxEdge)
        val total = plan.rects.size

        val requestedIndices: List<Int> = if (slicesSpec == null) {
            (1..min(DEFAULT_AUTO_SLICE_BATCH, total)).toList()
        } else {
            parseSliceIndices(slicesSpec, total).getOrThrow()
        }
        val cap = if (slicesSpec == null) DEFAULT_AUTO_SLICE_BATCH else MAX_SLICES_PER_CALL
        val selectedIndices = requestedIndices.take(cap)
        val remainingRequested = if (requestedIndices.size > cap) requestedIndices.drop(cap) else emptyList()

        val items = ArrayList<ReadImageItem>(selectedIndices.size)
        val lineDescriptions = ArrayList<String>(selectedIndices.size)

        for (sliceNum in selectedIndices) {
            val rect = plan.rects[sliceNum - 1]
            val encoded = driver.transform(
                bytes = rawBytes,
                request = ImageTransformRequest(
                    crop = rect,
                    maxLongEdgePx = tileMaxEdge,
                    outputFormat = ImageOutputFormat.JPEG,
                    quality = jpegQuality,
                ),
            ) ?: throw IllegalStateException("Failed to decode slice $sliceNum/$total of image.")

            val coordLabel = when (plan.axis) {
                SliceAxis.VERTICAL -> "y=${rect.y}..${rect.y + rect.height}"
                SliceAxis.HORIZONTAL -> "x=${rect.x}..${rect.x + rect.width}"
            }
            val b64 = Base64.getEncoder().encodeToString(encoded.bytes)
            val dataUrl = "data:${encoded.mimeType};base64,$b64"
            val itemLabel = "$sourceLabel [slice $sliceNum/$total $coordLabel]"
            val sizeKb = ((encoded.bytes.size + 512) / 1024).coerceAtLeast(1)

            items.add(
                ReadImageItem(
                    image = ToolImageAttachment(
                        dataUrl = dataUrl,
                        mimeType = encoded.mimeType,
                        sourceLabel = itemLabel,
                        detail = detail,
                    ),
                    width = encoded.width,
                    height = encoded.height,
                    byteSize = encoded.bytes.size,
                    sliceIndex = sliceNum,
                    sourceRect = rect,
                ),
            )
            lineDescriptions.add("- slice $sliceNum/$total: $coordLabel -> ${encoded.width}x${encoded.height} (${sizeKb}KB)")
        }

        val first = items.first()
        val returnedRange = formatSliceList(selectedIndices)
        val summary = buildString {
            appendLine(
                "Loaded slices $returnedRange of $total (orig ${origW}x${origH}, ${plan.axis.label}, ${plan.overlapPx}px overlap):",
            )
            for (line in lineDescriptions) appendLine(line)
            if (remainingRequested.isNotEmpty()) {
                val nextRange = formatSliceList(remainingRequested.take(MAX_SLICES_PER_CALL))
                append(
                    "Truncated request to $MAX_SLICES_PER_CALL slices/call. Remaining requested: ${formatSliceList(remainingRequested)}. Continue with slices=\"$nextRange\".",
                )
            } else {
                val lastReturned = selectedIndices.max()
                if (lastReturned < total) {
                    val nextStart = lastReturned + 1
                    val nextEnd = min(total, nextStart + MAX_SLICES_PER_CALL - 1)
                    val nextHint = if (nextStart == nextEnd) "$nextStart" else "$nextStart-$nextEnd"
                    append(
                        "More slices: $nextStart-$total of $total. Continue with slices=\"$nextHint\" (up to $MAX_SLICES_PER_CALL slices per call).",
                    )
                } else {
                    append("All slices through $total/$total loaded.")
                }
            }
        }.trimEnd()

        return ReadImageResult(
            image = first.image,
            width = first.width,
            height = first.height,
            byteSize = first.byteSize,
            summary = summary,
            items = items,
            origWidth = origW,
            origHeight = origH,
            totalSlices = total,
            sourceLabel = sourceLabel,
        )
    }

    private fun readSingleImage(
        rawBytes: ByteArray,
        sniffedMime: String,
        origW: Int,
        origH: Int,
        sourceLabel: String,
        detail: String,
        singleMaxEdge: Int,
        slicesRequestedOnNonLong: Boolean,
    ): ReadImageResult {
        val compressed: CompressedImageResult? = if (imageDriver != null) {
            imageDriver.transform(
                bytes = rawBytes,
                request = ImageTransformRequest(
                    maxLongEdgePx = singleMaxEdge,
                    outputFormat = ImageOutputFormat.JPEG,
                    quality = jpegQuality,
                ),
            )?.let { enc ->
                val b64 = Base64.getEncoder().encodeToString(enc.bytes)
                CompressedImageResult(
                    dataUrl = "data:${enc.mimeType};base64,$b64",
                    mimeType = enc.mimeType,
                    width = enc.width,
                    height = enc.height,
                    byteSize = enc.bytes.size,
                )
            }
        } else {
            compressor?.compress(rawBytes, sniffedMime, singleMaxEdge, jpegQuality)
        }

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
            width = origW
            height = origH
            byteSize = rawBytes.size
        }

        val sizeKb = ((byteSize + 512) / 1024).coerceAtLeast(1)
        val dimText = if (width > 0 && height > 0) "${width}x${height}, " else ""
        val origText = if (origW > 0 && origH > 0 && (origW != width || origH != height)) {
            "orig ${origW}x${origH}, "
        } else {
            ""
        }
        val extraNote = if (slicesRequestedOnNonLong) " (not a long image; returned full image)" else ""
        val summary = "Loaded image ($dimText$origText$finalMime, ${sizeKb}KB)$extraNote"
        val attachment = ToolImageAttachment(
            dataUrl = finalDataUrl,
            mimeType = finalMime,
            sourceLabel = sourceLabel,
            detail = detail,
        )

        return ReadImageResult(
            image = attachment,
            width = width,
            height = height,
            byteSize = byteSize,
            summary = summary,
            items = listOf(ReadImageItem(attachment, width, height, byteSize)),
            origWidth = if (origW > 0) origW else width,
            origHeight = if (origH > 0) origH else height,
            totalSlices = 1,
            sourceLabel = sourceLabel,
        )
    }

    private fun probeOriginalBounds(bytes: ByteArray, sniffedMime: String): ImageBounds? {
        imageDriver?.probeBounds(bytes, sniffedMime)?.let { return it }
        return ImageHeaderSniffer.probe(bytes)?.let {
            ImageBounds(it.width, it.height, it.mimeType, it.formatName)
        }
    }

    private suspend fun downloadHttpImageCached(
        url: String,
        defaultUserAgent: String,
        referer: String?,
    ): Triple<ByteArray, String, String> {
        val cacheKey = "$url\n${referer?.trim().orEmpty()}"
        val now = nowProvider()
        synchronized(rawCacheLock) {
            val hit = rawCache[cacheKey]
            if (hit != null) {
                if (now - hit.cachedAtMs <= RAW_CACHE_TTL_MS) {
                    return Triple(hit.bytes, hit.declaredMime, hit.sourceLabel)
                }
                rawCache.remove(cacheKey)
                rawCacheTotalBytes = (rawCacheTotalBytes - hit.bytes.size).coerceAtLeast(0L)
            }
        }

        val downloaded = downloadHttpImage(url, defaultUserAgent, referer)
        val (bytes, mime, label) = downloaded
        if (bytes.size <= RAW_CACHE_MAX_BYTES) {
            synchronized(rawCacheLock) {
                rawCache.remove(cacheKey)?.let { old ->
                    rawCacheTotalBytes = (rawCacheTotalBytes - old.bytes.size).coerceAtLeast(0L)
                }
                val entry = CachedRawImage(bytes, mime, label, nowProvider())
                rawCache[cacheKey] = entry
                rawCacheTotalBytes += bytes.size
                val it = rawCache.entries.iterator()
                while (it.hasNext() && (rawCache.size > RAW_CACHE_MAX_ENTRIES || rawCacheTotalBytes > RAW_CACHE_MAX_BYTES)) {
                    val eldest = it.next()
                    if (eldest.key == cacheKey) continue
                    rawCacheTotalBytes = (rawCacheTotalBytes - eldest.value.bytes.size).coerceAtLeast(0L)
                    it.remove()
                }
            }
        }
        return downloaded
    }

    private suspend fun downloadHttpImage(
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

        ProtocolJson.executeCancellable(client.newCall(reqBuilder.build())) { resp ->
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
                    currentCoroutineContext().ensureActive()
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
        const val MAX_RAW_IMAGE_BYTES = 25 * 1024 * 1024
        const val DEFAULT_MAX_LONG_EDGE_PX = 1280
        const val HIGH_DETAIL_MAX_LONG_EDGE_PX = 2048
        const val LOW_DETAIL_MAX_LONG_EDGE_PX = 1024
        const val DEFAULT_TILE_MAX_LONG_EDGE_PX = 1280
        const val HIGH_DETAIL_TILE_MAX_LONG_EDGE_PX = 1536
        const val DEFAULT_JPEG_QUALITY = 82

        const val LONG_IMAGE_ASPECT_THRESHOLD = 2.5
        const val LONG_IMAGE_MIN_READABLE_SHORT_EDGE_PX = 512.0
        const val SLICE_OVERLAP_RATIO = 0.12
        const val DEFAULT_AUTO_SLICE_BATCH = 4
        const val MAX_SLICES_PER_CALL = 8
        const val MAX_TOTAL_SLICES = 40

        private const val RAW_CACHE_MAX_ENTRIES = 4
        private const val RAW_CACHE_MAX_BYTES = 30L * 1024L * 1024L
        private const val RAW_CACHE_TTL_MS = 10L * 60L * 1000L
        private const val TIMEOUT_SECONDS = 20L

        internal fun shouldAutoSlice(origW: Int, origH: Int, singleMaxEdge: Int): Boolean =
            ImageReaderSupport.shouldAutoSlice(origW, origH, singleMaxEdge)

        internal fun planLongImageSlices(
            origW: Int,
            origH: Int,
            tileMaxEdge: Int = DEFAULT_TILE_MAX_LONG_EDGE_PX,
        ): LongImageSlicePlan = ImageReaderSupport.planLongImageSlices(origW, origH, tileMaxEdge)

        internal fun parseSliceIndices(spec: String, totalSlices: Int): Result<List<Int>> =
            ImageReaderSupport.parseSliceIndices(spec, totalSlices)

        internal fun formatSliceList(indices: List<Int>): String =
            ImageReaderSupport.formatSliceList(indices)

        internal fun sniffImageMime(bytes: ByteArray): String? =
            ImageReaderSupport.sniffImageMime(bytes)
    }
}
