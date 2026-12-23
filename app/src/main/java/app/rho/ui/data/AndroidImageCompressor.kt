package app.rho.ui.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import app.rho.core.protocol.CompressedImageResult
import app.rho.core.protocol.ImageCompressor
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Android Bitmap-backed compressor resizing images so the long edge is <= [maxLongEdgePx]
 * and re-encoding as JPEG to keep vision token usage low and avoid WebP/format incompatibilities.
 */
object AndroidImageCompressor : ImageCompressor {
    override fun compress(
        bytes: ByteArray,
        sourceMimeType: String,
        maxLongEdgePx: Int,
        jpegQuality: Int,
    ): CompressedImageResult? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val rawW = bounds.outWidth
        val rawH = bounds.outHeight
        if (rawW <= 0 || rawH <= 0) return null

        var sampleSize = 1
        while (max(rawW / sampleSize, rawH / sampleSize) > maxLongEdgePx * 2) {
            sampleSize *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts) ?: return null
        var scaled: Bitmap? = null
        return try {
            val w = decoded.width
            val h = decoded.height
            val longEdge = max(w, h)
            val target = if (longEdge > maxLongEdgePx) {
                val ratio = maxLongEdgePx.toFloat() / longEdge.toFloat()
                val newW = (w * ratio).roundToInt().coerceAtLeast(1)
                val newH = (h * ratio).roundToInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(decoded, newW, newH, true).also { scaled = it }
            } else {
                decoded
            }
            val baos = ByteArrayOutputStream()
            target.compress(Bitmap.CompressFormat.JPEG, jpegQuality.coerceIn(30, 95), baos)
            val jpegBytes = baos.toByteArray()
            val encoded = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
            CompressedImageResult(
                dataUrl = "data:image/jpeg;base64,$encoded",
                mimeType = "image/jpeg",
                width = target.width,
                height = target.height,
                byteSize = jpegBytes.size,
            )
        } finally {
            if (scaled != null && scaled !== decoded) {
                scaled?.recycle()
            }
            decoded.recycle()
        }
    }
}
