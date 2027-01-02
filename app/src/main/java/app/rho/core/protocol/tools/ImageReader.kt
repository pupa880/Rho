package app.rho.core.protocol.tools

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
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import app.rho.core.protocol.llm.ProtocolJson
import app.rho.core.protocol.llm.ToolImageAttachment
import app.rho.core.protocol.workspace.WorkspaceFs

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
                source.startsWith("data:", ignoreCase = true) -> decodeDataUrl(source)
                source.startsWith("http://", ignoreCase = true) || source.startsWith("https://", ignoreCase = true) ->
                    downloadHttpImageCached(source, defaultUserAgent, referer)
                workspaceFs != null -> readWorkspaceImage(source, workspaceFs)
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
                )
            )
            lineDescriptions.add("- slice $sliceNum/$total: $coordLabel -> ${encoded.width}x${encoded.height} (${sizeKb}KB)")
        }

        val first = items.first()
        val returnedRange = formatSliceList(selectedIndices)
        val summary = buildString {
            appendLine(
                "Loaded slices $returnedRange of $total (orig ${origW}x${origH}, ${plan.axis.label}, ${plan.overlapPx}px overlap):"
            )
            for (line in lineDescriptions) appendLine(line)
            if (remainingRequested.isNotEmpty()) {
                val nextRange = formatSliceList(remainingRequested.take(MAX_SLICES_PER_CALL))
                append(
                    "Truncated request to $MAX_SLICES_PER_CALL slices/call. Remaining requested: ${formatSliceList(remainingRequested)}. Continue with slices=\"$nextRange\"."
                )
            } else {
                val lastReturned = selectedIndices.max()
                if (lastReturned < total) {
                    val nextStart = lastReturned + 1
                    val nextEnd = min(total, nextStart + MAX_SLICES_PER_CALL - 1)
                    val nextHint = if (nextStart == nextEnd) "$nextStart" else "$nextStart-$nextEnd"
                    append(
                        "More slices: $nextStart-$total of $total. Continue with slices=\"$nextHint\" (up to $MAX_SLICES_PER_CALL slices per call)."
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

        internal fun shouldAutoSlice(origW: Int, origH: Int, singleMaxEdge: Int): Boolean {
            if (origW <= 0 || origH <= 0 || singleMaxEdge <= 0) return false
            val longEdge = max(origW, origH)
            val shortEdge = min(origW, origH)
            if (longEdge <= singleMaxEdge) return false
            val aspect = longEdge.toDouble() / shortEdge.toDouble()
            if (aspect <= LONG_IMAGE_ASPECT_THRESHOLD) return false
            val scaledShortEdge = shortEdge.toDouble() * singleMaxEdge.toDouble() / longEdge.toDouble()
            return scaledShortEdge < LONG_IMAGE_MIN_READABLE_SHORT_EDGE_PX
        }

        internal fun planLongImageSlices(
            origW: Int,
            origH: Int,
            tileMaxEdge: Int = DEFAULT_TILE_MAX_LONG_EDGE_PX,
        ): LongImageSlicePlan {
            val isVertical = origH >= origW
            val axis = if (isVertical) SliceAxis.VERTICAL else SliceAxis.HORIZONTAL
            val longEdge = max(origW, origH)
            val shortEdge = min(origW, origH)

            var sliceSpan = if (shortEdge <= tileMaxEdge) {
                (shortEdge * 1.6).roundToInt().coerceIn(shortEdge, tileMaxEdge)
            } else {
                (shortEdge * 1.25).roundToInt().coerceAtLeast(shortEdge)
            }
            sliceSpan = sliceSpan.coerceIn(1, longEdge)

            var overlap = (sliceSpan * SLICE_OVERLAP_RATIO).roundToInt().coerceIn(48, (sliceSpan / 4).coerceAtLeast(1))
            var step = (sliceSpan - overlap).coerceAtLeast(1)

            // Guard against pathological extreme aspect ratios (e.g. 100:1) by capping total slices.
            val estimatedCount = 1 + ((longEdge - sliceSpan).coerceAtLeast(0) + step - 1) / step
            if (estimatedCount > MAX_TOTAL_SLICES) {
                val targetStep = ((longEdge.toDouble() / MAX_TOTAL_SLICES) * 1.14).roundToInt().coerceAtLeast(1)
                sliceSpan = (targetStep / (1.0 - SLICE_OVERLAP_RATIO)).roundToInt().coerceIn(sliceSpan, longEdge)
                overlap = (sliceSpan * SLICE_OVERLAP_RATIO).roundToInt().coerceIn(48, (sliceSpan / 4).coerceAtLeast(1))
                step = (sliceSpan - overlap).coerceAtLeast(1)
            }

            val rects = ArrayList<ImageRect>()
            var pos = 0
            while (pos < longEdge && rects.size < MAX_TOTAL_SLICES) {
                val end = min(pos + sliceSpan, longEdge)
                val span = end - pos
                val rect = if (isVertical) {
                    ImageRect(x = 0, y = pos, width = origW, height = span)
                } else {
                    ImageRect(x = pos, y = 0, width = span, height = origH)
                }
                rects.add(rect)
                if (end >= longEdge) break
                val nextPos = end - overlap
                if (nextPos <= pos) break
                // If only a tiny sliver (< overlap) remains, extend the current slice to the end.
                if (longEdge - end < overlap && rects.size < MAX_TOTAL_SLICES) {
                    val mergedSpan = longEdge - pos
                    rects[rects.lastIndex] = if (isVertical) {
                        ImageRect(x = 0, y = pos, width = origW, height = mergedSpan)
                    } else {
                        ImageRect(x = pos, y = 0, width = mergedSpan, height = origH)
                    }
                    break
                }
                pos = nextPos
            }

            return LongImageSlicePlan(axis = axis, overlapPx = overlap, rects = rects)
        }

        internal fun parseSliceIndices(spec: String, totalSlices: Int): Result<List<Int>> = runCatching {
            val cleaned = spec.trim()
            require(cleaned.isNotEmpty()) { "Empty `slices` argument." }
            val result = LinkedHashSet<Int>()
            for (part in cleaned.split(',')) {
                val token = part.trim()
                if (token.isEmpty()) continue
                val dash = token.indexOf('-')
                if (dash < 0) {
                    val idx = token.toIntOrNull()?.takeIf { it in 1..totalSlices }
                        ?: throw IllegalArgumentException("Invalid slice `$token` (valid 1..$totalSlices).")
                    result.add(idx)
                } else {
                    val startStr = token.substring(0, dash).trim()
                    val endStr = token.substring(dash + 1).trim()
                    val start = (if (startStr.isEmpty()) 1 else startStr.toIntOrNull())
                        ?.takeIf { it in 1..totalSlices }
                        ?: throw IllegalArgumentException("Invalid slice range `$token` (valid 1..$totalSlices).")
                    val end = (if (endStr.isEmpty()) totalSlices else endStr.toIntOrNull())
                        ?.takeIf { it in start..totalSlices }
                        ?: throw IllegalArgumentException("Invalid slice range `$token` (valid 1..$totalSlices).")
                    for (i in start..end) result.add(i)
                }
            }
            require(result.isNotEmpty()) { "No valid slice indices specified in `$spec`." }
            result.toList()
        }

        internal fun formatSliceList(indices: List<Int>): String {
            if (indices.isEmpty()) return ""
            val ranges = ArrayList<String>()
            var start = indices[0]
            var prev = indices[0]
            for (i in 1 until indices.size) {
                val cur = indices[i]
                if (cur == prev + 1) {
                    prev = cur
                } else {
                    ranges.add(if (start == prev) "$start" else "$start-$prev")
                    start = cur
                    prev = cur
                }
            }
            ranges.add(if (start == prev) "$start" else "$start-$prev")
            return ranges.joinToString(",")
        }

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
