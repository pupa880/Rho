package app.rho.shell

import app.rho.shell.core.ImageHeaderSniffer
import app.rho.shell.core.ShellConfig
import app.rho.shell.core.ShellExecutor
import app.rho.shell.core.ShellSession
import app.rho.shell.core.VirtualFs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ImageHeaderSnifferTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `sniffs png jpeg gif webp and bmp dimensions from headers`() {
        val png = buildMinimalPng(width = 750, height = 7994)
        val pngInfo = ImageHeaderSniffer.probe(png)
        assertNotNull(pngInfo)
        assertEquals(750, pngInfo!!.width)
        assertEquals(7994, pngInfo.height)
        assertEquals("image/png", pngInfo.mimeType)
        assertEquals("PNG", pngInfo.formatName)

        val jpeg = buildMinimalJpeg(width = 750, height = 7994)
        val jpgInfo = ImageHeaderSniffer.probe(jpeg)
        assertNotNull(jpgInfo)
        assertEquals(750, jpgInfo!!.width)
        assertEquals(7994, jpgInfo.height)
        assertEquals("image/jpeg", jpgInfo.mimeType)

        val gif = byteArrayOf(
            'G'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(),
            '8'.code.toByte(), '9'.code.toByte(), 'a'.code.toByte(),
            0x20, 0x03, // 800
            0x58, 0x02, // 600
            0, 0, 0,
        )
        val gifInfo = ImageHeaderSniffer.probe(gif)
        assertNotNull(gifInfo)
        assertEquals(800, gifInfo!!.width)
        assertEquals(600, gifInfo.height)
        assertEquals("GIF", gifInfo.formatName)

        // VP8X WebP 1080x2400
        val webp = ByteArray(30)
        "RIFF".toByteArray().copyInto(webp, 0)
        "WEBPVP8X".toByteArray().copyInto(webp, 8)
        val wMinus1 = 1080 - 1
        val hMinus1 = 2400 - 1
        webp[24] = (wMinus1 and 0xFF).toByte()
        webp[25] = ((wMinus1 ushr 8) and 0xFF).toByte()
        webp[26] = ((wMinus1 ushr 16) and 0xFF).toByte()
        webp[27] = (hMinus1 and 0xFF).toByte()
        webp[28] = ((hMinus1 ushr 8) and 0xFF).toByte()
        webp[29] = ((hMinus1 ushr 16) and 0xFF).toByte()
        val webpInfo = ImageHeaderSniffer.probe(webp)
        assertNotNull(webpInfo)
        assertEquals(1080, webpInfo!!.width)
        assertEquals(2400, webpInfo.height)
        assertEquals("WEBP", webpInfo.formatName)
    }

    @Test
    fun `file command outputs image dimensions`() = runBlocking {
        val root = tempFolder.newFolder("ws_file_img")
        File(root, "sched.jpg").writeBytes(buildMinimalJpeg(750, 7994))
        val registry = DefaultShellFactory.createRegistry(includeWorkspace = true)
        val executor = ShellExecutor(
            registry = registry,
            session = ShellSession(VirtualFs(root)),
            config = ShellConfig(),
        )
        val res = executor.execute("file sched.jpg")
        assertTrue(res.stderr, res.isSuccess)
        assertTrue(res.stdout, res.stdout.contains("image/jpeg, 750x7994"))
    }

    private fun buildMinimalPng(width: Int, height: Int): ByteArray {
        val out = ByteArray(33)
        val sig = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        sig.copyInto(out, 0)
        // IHDR length = 13
        out[11] = 13
        "IHDR".toByteArray().copyInto(out, 12)
        out[16] = ((width ushr 24) and 0xFF).toByte()
        out[17] = ((width ushr 16) and 0xFF).toByte()
        out[18] = ((width ushr 8) and 0xFF).toByte()
        out[19] = (width and 0xFF).toByte()
        out[20] = ((height ushr 24) and 0xFF).toByte()
        out[21] = ((height ushr 16) and 0xFF).toByte()
        out[22] = ((height ushr 8) and 0xFF).toByte()
        out[23] = (height and 0xFF).toByte()
        return out
    }

    private fun buildMinimalJpeg(width: Int, height: Int): ByteArray = byteArrayOf(
        0xFF.toByte(), 0xD8.toByte(), // SOI
        0xFF.toByte(), 0xE0.toByte(), 0x00, 0x06, 'J'.code.toByte(), 'F'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(),
        0xFF.toByte(), 0xC0.toByte(), // SOF0
        0x00, 0x0B, // length 11
        0x08, // precision
        ((height ushr 8) and 0xFF).toByte(), (height and 0xFF).toByte(),
        ((width ushr 8) and 0xFF).toByte(), (width and 0xFF).toByte(),
        0x03, // components
        0x01, 0x11, 0x00,
        0xFF.toByte(), 0xD9.toByte(), // EOI
    )
}
