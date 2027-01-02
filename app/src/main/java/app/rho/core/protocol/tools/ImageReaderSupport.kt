package app.rho.core.protocol.tools

import app.rho.core.protocol.workspace.WorkspaceFs
import java.util.Base64
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal object ImageReaderSupport {

    fun readWorkspaceImage(
        rawPath: String,
        workspaceFs: WorkspaceFs,
        maxRawBytes: Int,
    ): Triple<ByteArray, String, String> {
        val file = workspaceFs.resolve(rawPath)
        require(file.isFile) { "Workspace image file not found: $rawPath" }
        val bytes = workspaceFs.readBytes(rawPath, maxBytes = maxRawBytes.toLong())
        require(bytes.isNotEmpty()) { "Workspace image file is empty: $rawPath" }
        val mime = WorkspaceFs.sniffMimeFromBytes(bytes, file.name)
        val rel = workspaceFs.toRelativePath(file)
        return Triple(bytes, mime, rel)
    }

    fun decodeDataUrl(dataUrl: String, maxRawBytes: Int): Triple<ByteArray, String, String> {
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

    fun shouldAutoSlice(origW: Int, origH: Int, singleMaxEdge: Int): Boolean {
        if (origW <= 0 || origH <= 0 || singleMaxEdge <= 0) return false
        val longEdge = max(origW, origH)
        val shortEdge = min(origW, origH)
        if (longEdge <= singleMaxEdge) return false
        val aspect = longEdge.toDouble() / shortEdge.toDouble()
        if (aspect <= ImageReader.LONG_IMAGE_ASPECT_THRESHOLD) return false
        val scaledShortEdge = shortEdge.toDouble() * singleMaxEdge.toDouble() / longEdge.toDouble()
        return scaledShortEdge < ImageReader.LONG_IMAGE_MIN_READABLE_SHORT_EDGE_PX
    }

    fun planLongImageSlices(
        origW: Int,
        origH: Int,
        tileMaxEdge: Int = ImageReader.DEFAULT_TILE_MAX_LONG_EDGE_PX,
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

        var overlap = (sliceSpan * ImageReader.SLICE_OVERLAP_RATIO)
            .roundToInt()
            .coerceIn(48, (sliceSpan / 4).coerceAtLeast(1))
        var step = (sliceSpan - overlap).coerceAtLeast(1)

        // Guard against pathological extreme aspect ratios (e.g. 100:1) by capping total slices.
        val estimatedCount = 1 + ((longEdge - sliceSpan).coerceAtLeast(0) + step - 1) / step
        if (estimatedCount > ImageReader.MAX_TOTAL_SLICES) {
            val targetStep = ((longEdge.toDouble() / ImageReader.MAX_TOTAL_SLICES) * 1.14).roundToInt().coerceAtLeast(1)
            sliceSpan = (targetStep / (1.0 - ImageReader.SLICE_OVERLAP_RATIO)).roundToInt().coerceIn(sliceSpan, longEdge)
            overlap = (sliceSpan * ImageReader.SLICE_OVERLAP_RATIO)
                .roundToInt()
                .coerceIn(48, (sliceSpan / 4).coerceAtLeast(1))
            step = (sliceSpan - overlap).coerceAtLeast(1)
        }

        val rects = ArrayList<ImageRect>()
        var pos = 0
        while (pos < longEdge && rects.size < ImageReader.MAX_TOTAL_SLICES) {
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
            if (longEdge - end < overlap && rects.size < ImageReader.MAX_TOTAL_SLICES) {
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

    fun parseSliceIndices(spec: String, totalSlices: Int): Result<List<Int>> = runCatching {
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

    fun formatSliceList(indices: List<Int>): String {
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

    fun sniffImageMime(bytes: ByteArray): String? {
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
