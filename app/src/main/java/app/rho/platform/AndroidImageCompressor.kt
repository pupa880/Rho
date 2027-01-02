package app.rho.platform

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import app.rho.core.protocol.tools.CompressedImageResult
import app.rho.core.protocol.tools.ImageCompressor
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

data class CompressedImageBytes(
    val bytes: ByteArray,
    val mimeType: String,
    val width: Int,
    val height: Int,
)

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
        val compressed = compressToBytes(
            bytes = bytes,
            maxLongEdgePx = maxLongEdgePx,
            jpegQuality = jpegQuality,
        ) ?: return null
        val encoded = Base64.encodeToString(compressed.bytes, Base64.NO_WRAP)
        return CompressedImageResult(
            dataUrl = "data:${compressed.mimeType};base64,$encoded",
            mimeType = compressed.mimeType,
            width = compressed.width,
            height = compressed.height,
            byteSize = compressed.bytes.size,
        )
    }

    fun compressToBytes(
        bytes: ByteArray,
        maxLongEdgePx: Int,
        jpegQuality: Int,
    ): CompressedImageBytes? {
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
            CompressedImageBytes(
                bytes = baos.toByteArray(),
                mimeType = "image/jpeg",
                width = target.width,
                height = target.height,
            )
        } finally {
            if (scaled != null && scaled !== decoded) {
                scaled.recycle()
            }
            decoded.recycle()
        }
    }
}
