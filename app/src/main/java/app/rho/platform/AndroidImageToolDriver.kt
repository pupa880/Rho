package app.rho.platform

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Matrix
import android.graphics.Rect
import android.os.Build
import app.rho.core.protocol.tools.EncodedImageResult
import app.rho.core.protocol.tools.ImageBounds
import app.rho.core.protocol.tools.ImageOutputFormat
import app.rho.core.protocol.tools.ImageRect
import app.rho.core.protocol.tools.ImageToolDriver
import app.rho.core.protocol.tools.ImageTransformRequest
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Android [ImageToolDriver] backed by [BitmapRegionDecoder] (zero-OOM cropping/slicing of huge
 * vertical/horizontal images) and [Bitmap] / [Matrix] transformations.
 */
object AndroidImageToolDriver : ImageToolDriver {

    override fun probeBounds(bytes: ByteArray, fallbackMime: String): ImageBounds? {
        if (bytes.isEmpty()) return null
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        val w = opts.outWidth
        val h = opts.outHeight
        if (w <= 0 || h <= 0) return null
        val mime = opts.outMimeType?.takeIf { it.startsWith("image/") } ?: fallbackMime
        return ImageBounds(w, h, mime, mimeToFormatName(mime))
    }

    override fun probeFileBounds(file: File): ImageBounds? {
        if (!file.isFile || file.length() <= 0L) return null
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, opts)
        val w = opts.outWidth
        val h = opts.outHeight
        if (w <= 0 || h <= 0) return null
        val mime = opts.outMimeType?.takeIf { it.startsWith("image/") } ?: "image/jpeg"
        return ImageBounds(w, h, mime, mimeToFormatName(mime))
    }

    override fun transform(bytes: ByteArray, request: ImageTransformRequest): EncodedImageResult? {
        if (bytes.isEmpty()) return null
        val bounds = probeBounds(bytes) ?: return null
        val decoded = decodeCroppedOrFull(
            bounds = bounds,
            crop = request.crop,
            desiredMaxEdge = desiredDecodeMaxEdge(request),
            regionDecode = { rect, opts -> decodeRegionFromBytes(bytes, rect, opts) },
            fullDecode = { opts -> BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) },
        ) ?: return null
        return finishTransform(decoded, request)
    }

    override fun transformFile(file: File, request: ImageTransformRequest): EncodedImageResult? {
        if (!file.isFile || file.length() <= 0L) return null
        val bounds = probeFileBounds(file) ?: return null
        val decoded = decodeCroppedOrFull(
            bounds = bounds,
            crop = request.crop,
            desiredMaxEdge = desiredDecodeMaxEdge(request),
            regionDecode = { rect, opts -> decodeRegionFromFile(file, rect, opts) },
            fullDecode = { opts -> BitmapFactory.decodeFile(file.absolutePath, opts) },
        ) ?: return null
        return finishTransform(decoded, request)
    }

    private fun desiredDecodeMaxEdge(request: ImageTransformRequest): Int? {
        val explicit = max(request.targetWidth ?: 0, request.targetHeight ?: 0).takeIf { it > 0 }
        return explicit ?: request.maxLongEdgePx?.takeIf { it > 0 }
    }

    private fun decodeCroppedOrFull(
        bounds: ImageBounds,
        crop: ImageRect?,
        desiredMaxEdge: Int?,
        regionDecode: (Rect, BitmapFactory.Options) -> Bitmap?,
        fullDecode: (BitmapFactory.Options) -> Bitmap?,
    ): Bitmap? {
        val safeCrop = crop?.let { clampRect(it, bounds.width, bounds.height) }
        if (safeCrop != null) {
            val sample = computeInSampleSize(safeCrop.width(), safeCrop.height(), desiredMaxEdge)
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val regionBmp = regionDecode(safeCrop, opts)
            if (regionBmp != null) return regionBmp

            // Fallback for formats not supported by BitmapRegionDecoder (e.g. GIF/BMP)
            val fullSample = computeSafeFullDecodeSample(bounds.width, bounds.height)
            val full = fullDecode(BitmapFactory.Options().apply { inSampleSize = fullSample }) ?: return null
            return try {
                val scaleX = full.width.toFloat() / bounds.width.toFloat()
                val scaleY = full.height.toFloat() / bounds.height.toFloat()
                val x = (safeCrop.left * scaleX).roundToInt().coerceIn(0, (full.width - 1).coerceAtLeast(0))
                val y = (safeCrop.top * scaleY).roundToInt().coerceIn(0, (full.height - 1).coerceAtLeast(0))
                val w = (safeCrop.width() * scaleX).roundToInt().coerceIn(1, full.width - x)
                val h = (safeCrop.height() * scaleY).roundToInt().coerceIn(1, full.height - y)
                Bitmap.createBitmap(full, x, y, w, h)
            } finally {
                full.recycle()
            }
        }

        val sample = max(
            computeInSampleSize(bounds.width, bounds.height, desiredMaxEdge),
            computeSafeFullDecodeSample(bounds.width, bounds.height),
        )
        return fullDecode(BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun finishTransform(initial: Bitmap, request: ImageTransformRequest): EncodedImageResult {
        var current = initial
        try {
            // 1) Resize if requested (exact target dimensions or maxLongEdgePx)
            val resizedTarget = computeResizeDimensions(
                w = current.width,
                h = current.height,
                targetW = request.targetWidth,
                targetH = request.targetHeight,
                maxLongEdgePx = request.maxLongEdgePx,
            )
            if (resizedTarget != null && (resizedTarget.first != current.width || resizedTarget.second != current.height)) {
                val next = Bitmap.createScaledBitmap(current, resizedTarget.first, resizedTarget.second, true)
                if (next !== current) {
                    current.recycle()
                    current = next
                }
            }

            // 2) Rotate / flip / flop
            val hasMatrixOp = (request.rotateDegrees % 360f) != 0f || request.flipVertical || request.flopHorizontal
            if (hasMatrixOp) {
                val matrix = Matrix()
                if (request.flopHorizontal || request.flipVertical) {
                    matrix.postScale(
                        if (request.flopHorizontal) -1f else 1f,
                        if (request.flipVertical) -1f else 1f,
                    )
                }
                if ((request.rotateDegrees % 360f) != 0f) {
                    matrix.postRotate(request.rotateDegrees)
                }
                val next = Bitmap.createBitmap(current, 0, 0, current.width, current.height, matrix, true)
                if (next !== current) {
                    current.recycle()
                    current = next
                }
            }

            // 3) Encode
            val baos = ByteArrayOutputStream()
            val quality = request.quality.coerceIn(10, 100)
            val compressFormat = when (request.outputFormat) {
                ImageOutputFormat.PNG -> Bitmap.CompressFormat.PNG
                ImageOutputFormat.WEBP -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Bitmap.CompressFormat.WEBP_LOSSY
                } else {
                    @Suppress("DEPRECATION")
                    Bitmap.CompressFormat.WEBP
                }
                ImageOutputFormat.JPEG -> Bitmap.CompressFormat.JPEG
            }
            current.compress(compressFormat, quality, baos)
            return EncodedImageResult(
                bytes = baos.toByteArray(),
                mimeType = request.outputFormat.mimeType,
                width = current.width,
                height = current.height,
            )
        } finally {
            current.recycle()
        }
    }

    private fun computeResizeDimensions(
        w: Int,
        h: Int,
        targetW: Int?,
        targetH: Int?,
        maxLongEdgePx: Int?,
    ): Pair<Int, Int>? {
        if (w <= 0 || h <= 0) return null
        if (targetW != null && targetH != null) {
            return targetW.coerceAtLeast(1) to targetH.coerceAtLeast(1)
        }
        if (targetW != null) {
            val ratio = targetW.toFloat() / w.toFloat()
            return targetW.coerceAtLeast(1) to (h * ratio).roundToInt().coerceAtLeast(1)
        }
        if (targetH != null) {
            val ratio = targetH.toFloat() / h.toFloat()
            return (w * ratio).roundToInt().coerceAtLeast(1) to targetH.coerceAtLeast(1)
        }
        val cap = maxLongEdgePx?.takeIf { it > 0 } ?: return null
        val longEdge = max(w, h)
        if (longEdge <= cap) return null
        val ratio = cap.toFloat() / longEdge.toFloat()
        return (w * ratio).roundToInt().coerceAtLeast(1) to (h * ratio).roundToInt().coerceAtLeast(1)
    }

    private fun clampRect(crop: ImageRect, imgW: Int, imgH: Int): Rect? {
        val left = crop.x.coerceIn(0, (imgW - 1).coerceAtLeast(0))
        val top = crop.y.coerceIn(0, (imgH - 1).coerceAtLeast(0))
        val right = (crop.x + crop.width).coerceIn(left + 1, imgW)
        val bottom = (crop.y + crop.height).coerceIn(top + 1, imgH)
        if (right <= left || bottom <= top) return null
        return Rect(left, top, right, bottom)
    }

    private fun computeInSampleSize(w: Int, h: Int, desiredMaxEdge: Int?): Int {
        val cap = desiredMaxEdge?.takeIf { it > 0 } ?: return 1
        var sample = 1
        while (max(w / sample, h / sample) > cap * 2) {
            sample *= 2
        }
        return sample
    }

    /** Caps full-image decode memory to ~36 megapixels (~144MB ARGB_8888 worst case -> usually much less). */
    private fun computeSafeFullDecodeSample(w: Int, h: Int): Int {
        var sample = 1
        while ((w.toLong() / sample) * (h.toLong() / sample) > MAX_FULL_DECODE_PIXELS) {
            sample *= 2
        }
        return sample
    }

    private fun decodeRegionFromBytes(bytes: ByteArray, rect: Rect, opts: BitmapFactory.Options): Bitmap? =
        runCatching {
            val decoder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                BitmapRegionDecoder.newInstance(bytes, 0, bytes.size)
            } else {
                @Suppress("DEPRECATION")
                BitmapRegionDecoder.newInstance(bytes, 0, bytes.size, false)
            }
            try {
                decoder.decodeRegion(rect, opts)
            } finally {
                decoder.recycle()
            }
        }.getOrNull()

    private fun decodeRegionFromFile(file: File, rect: Rect, opts: BitmapFactory.Options): Bitmap? =
        runCatching {
            val decoder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                BitmapRegionDecoder.newInstance(file.absolutePath)
            } else {
                @Suppress("DEPRECATION")
                BitmapRegionDecoder.newInstance(file.absolutePath, false)
            }
            try {
                decoder.decodeRegion(rect, opts)
            } finally {
                decoder.recycle()
            }
        }.getOrNull()

    private fun mimeToFormatName(mime: String): String = when (mime.lowercase().substringBefore(';').trim()) {
        "image/png" -> "PNG"
        "image/webp" -> "WEBP"
        "image/gif" -> "GIF"
        "image/bmp" -> "BMP"
        else -> "JPEG"
    }

    private const val MAX_FULL_DECODE_PIXELS = 24_000_000L
}
