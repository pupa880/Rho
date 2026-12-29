package app.rho.shell.core

import java.io.File
import java.io.RandomAccessFile

data class ImageHeaderInfo(
    val width: Int,
    val height: Int,
    val mimeType: String,
    val formatName: String,
)

/**
 * Pure-Kotlin image header parser extracting pixel dimensions and format from PNG, JPEG, GIF,
 * WebP (VP8/VP8L/VP8X), and BMP without decoding pixel buffers or depending on Android SDKs.
 */
object ImageHeaderSniffer {
    private const val MAX_HEADER_SCAN_BYTES = 256 * 1024

    fun probe(file: File): ImageHeaderInfo? {
        if (!file.isFile || file.length() < 12L) return null
        val toRead = minOf(file.length(), MAX_HEADER_SCAN_BYTES.toLong()).toInt()
        val buf = ByteArray(toRead)
        val n = runCatching {
            RandomAccessFile(file, "r").use { raf ->
                raf.read(buf, 0, toRead)
            }
        }.getOrDefault(-1)
        if (n < 12) return null
        val actual = if (n == buf.size) buf else buf.copyOf(n)
        return probe(actual)
    }

    fun probe(bytes: ByteArray): ImageHeaderInfo? {
        if (bytes.size < 12) return null
        return probePng(bytes)
            ?: probeJpeg(bytes)
            ?: probeGif(bytes)
            ?: probeWebp(bytes)
            ?: probeBmp(bytes)
    }

    private fun probePng(b: ByteArray): ImageHeaderInfo? {
        if (b.size < 24) return null
        if (b[0] != 0x89.toByte() || b[1] != 0x50.toByte() || b[2] != 0x4E.toByte() || b[3] != 0x47.toByte()) {
            return null
        }
        val w = readBe32(b, 16)
        val h = readBe32(b, 20)
        if (w <= 0 || h <= 0) return null
        return ImageHeaderInfo(width = w, height = h, mimeType = "image/png", formatName = "PNG")
    }

    private fun probeGif(b: ByteArray): ImageHeaderInfo? {
        if (b.size < 10) return null
        if (b[0] != 'G'.code.toByte() || b[1] != 'I'.code.toByte() || b[2] != 'F'.code.toByte()) {
            return null
        }
        val w = readLe16(b, 6)
        val h = readLe16(b, 8)
        if (w <= 0 || h <= 0) return null
        return ImageHeaderInfo(width = w, height = h, mimeType = "image/gif", formatName = "GIF")
    }

    private fun probeBmp(b: ByteArray): ImageHeaderInfo? {
        if (b.size < 26) return null
        if (b[0] != 'B'.code.toByte() || b[1] != 'M'.code.toByte()) return null
        val w = readLe32(b, 18)
        val hRaw = readLe32(b, 22)
        val h = kotlin.math.abs(hRaw)
        if (w <= 0 || h <= 0) return null
        return ImageHeaderInfo(width = w, height = h, mimeType = "image/bmp", formatName = "BMP")
    }

    private fun probeWebp(b: ByteArray): ImageHeaderInfo? {
        if (b.size < 30) return null
        if (b[0] != 'R'.code.toByte() || b[1] != 'I'.code.toByte() ||
            b[2] != 'F'.code.toByte() || b[3] != 'F'.code.toByte() ||
            b[8] != 'W'.code.toByte() || b[9] != 'E'.code.toByte() ||
            b[10] != 'B'.code.toByte() || b[11] != 'P'.code.toByte()
        ) {
            return null
        }
        val chunk = String(b, 12, 4, Charsets.US_ASCII)
        return when (chunk) {
            "VP8X" -> {
                if (b.size < 30) return null
                val w = 1 + (u8(b[24]) or (u8(b[25]) shl 8) or (u8(b[26]) shl 16))
                val h = 1 + (u8(b[27]) or (u8(b[28]) shl 8) or (u8(b[29]) shl 16))
                if (w > 0 && h > 0) ImageHeaderInfo(w, h, "image/webp", "WEBP") else null
            }
            "VP8L" -> {
                if (b.size < 25 || b[20] != 0x2F.toByte()) return null
                val bits = readLe32(b, 21)
                val w = (bits and 0x3FFF) + 1
                val h = ((bits ushr 14) and 0x3FFF) + 1
                if (w > 0 && h > 0) ImageHeaderInfo(w, h, "image/webp", "WEBP") else null
            }
            "VP8 " -> {
                if (b.size < 30) return null
                if (u8(b[23]) != 0x9D || u8(b[24]) != 0x01 || u8(b[25]) != 0x2A) return null
                val w = readLe16(b, 26) and 0x3FFF
                val h = readLe16(b, 28) and 0x3FFF
                if (w > 0 && h > 0) ImageHeaderInfo(w, h, "image/webp", "WEBP") else null
            }
            else -> null
        }
    }

    private fun probeJpeg(b: ByteArray): ImageHeaderInfo? {
        if (b.size < 4 || b[0] != 0xFF.toByte() || b[1] != 0xD8.toByte()) return null
        var i = 2
        while (i + 1 < b.size) {
            if (b[i] != 0xFF.toByte()) {
                i++
                continue
            }
            while (i < b.size && b[i] == 0xFF.toByte()) i++
            if (i >= b.size) break
            val marker = u8(b[i])
            i++
            if (marker == 0xD8 || marker == 0xD9 || marker == 0x01 || marker in 0xD0..0xD7) {
                continue
            }
            if (marker == 0xDA) {
                // Start of Scan: SOF should appear before SOS.
                break
            }
            if (i + 1 >= b.size) break
            val segLen = readBe16(b, i)
            if (segLen < 2) break
            val isSof = marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC
            if (isSof) {
                if (i + 6 >= b.size) break
                val h = readBe16(b, i + 3)
                val w = readBe16(b, i + 5)
                if (w > 0 && h > 0) {
                    return ImageHeaderInfo(width = w, height = h, mimeType = "image/jpeg", formatName = "JPEG")
                }
                return null
            }
            i += segLen
        }
        return null
    }

    private fun u8(v: Byte): Int = v.toInt() and 0xFF
    private fun readBe16(b: ByteArray, off: Int): Int = (u8(b[off]) shl 8) or u8(b[off + 1])
    private fun readLe16(b: ByteArray, off: Int): Int = u8(b[off]) or (u8(b[off + 1]) shl 8)
    private fun readBe32(b: ByteArray, off: Int): Int =
        (u8(b[off]) shl 24) or (u8(b[off + 1]) shl 16) or (u8(b[off + 2]) shl 8) or u8(b[off + 3])
    private fun readLe32(b: ByteArray, off: Int): Int =
        u8(b[off]) or (u8(b[off + 1]) shl 8) or (u8(b[off + 2]) shl 16) or (u8(b[off + 3]) shl 24)
}
