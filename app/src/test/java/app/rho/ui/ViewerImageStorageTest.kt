package app.rho.ui

import app.rho.ui.components.ImageViewerItem
import app.rho.ui.components.copyableImageLink
import app.rho.platform.SavedImageFormat
import app.rho.platform.savedImageFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ViewerImageStorageTest {
    @Test
    fun linkUsesTheUnmodifiedRemoteSourceAndNeverExposesLocalPathsOrData() {
        val url = "https://EXAMPLE.org:443/p%2Fa.png?sig=abc%2B%3D&x=2#preview"
        assertEquals(url, ImageViewerItem(url).copyableImageLink())
        assertEquals(url, ImageViewerItem("/cache/a", originalUrl = url).copyableImageLink())
        for (source in listOf("content://media/1", "/cache/a", "file:///tmp/a", "data:image/png;base64,AA==", "https://")) {
            assertNull(ImageViewerItem(source).copyableImageLink())
        }
    }

    @Test
    fun recognizesOriginalFormatsDespiteIncorrectServerHeaders() {
        val samples = mapOf(
            "GIF89a" to SavedImageFormat.GIF,
            "RIFF0000WEBP" to SavedImageFormat.WEBP,
            "\u0000\u0000\u0000 ftypavif" to SavedImageFormat.AVIF,
            "\u0000\u0000\u0000 ftypheic" to SavedImageFormat.HEIC,
            "<?xml version=\"1.0\"?>\n<svg " to SavedImageFormat.SVG,
            "<svg xmlns=" to SavedImageFormat.SVG,
        )
        for ((header, format) in samples) {
            assertEquals(format, savedImageFormat(header.toByteArray(), "image/png"))
        }
        assertEquals(SavedImageFormat.JPEG, savedImageFormat(byteArrayOf(-1, -40, -1), null))
        assertEquals(SavedImageFormat.PNG, savedImageFormat(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10), null))
    }

    @Test
    fun acceptsKnownMimeWithParametersAndRejectsUnknownData() {
        assertEquals(SavedImageFormat.SVG, savedImageFormat("<!-- logo -->".toByteArray(), "IMAGE/SVG+XML; charset=utf-8"))
        assertNull(savedImageFormat("<html>".toByteArray(), "text/html"))
    }
}
