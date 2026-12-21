package app.rho.ui

import app.rho.ui.components.buildCodeFileName
import app.rho.ui.components.extractHtmlTitle
import app.rho.ui.components.fileExtensionForLanguage
import app.rho.ui.components.formatSaveDirLabel
import app.rho.ui.components.isHtmlCodeBlock
import app.rho.ui.components.mimeTypeForExtension
import app.rho.ui.components.prepareHtmlForPreview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CodeExportTest {

    @Test
    fun detectsHtmlByLanguageAndContent() {
        assertTrue(isHtmlCodeBlock("html", "<div>hi</div>"))
        assertTrue(isHtmlCodeBlock("HTML", "<p>hello</p>"))
        assertTrue(isHtmlCodeBlock("html title=\"demo.html\"", "<div>hi</div>"))
        assertTrue(isHtmlCodeBlock("xhtml", "<html></html>"))
        assertTrue(isHtmlCodeBlock("", "<!DOCTYPE html><html><body>hi</body></html>"))
        assertTrue(isHtmlCodeBlock("xml", "<html><body>hi</body></html>"))

        assertFalse(isHtmlCodeBlock("kotlin", "fun main() {}"))
        assertFalse(isHtmlCodeBlock("xml", "<svg><circle/></svg>"))
        assertFalse(isHtmlCodeBlock("", "plain text"))
    }

    @Test
    fun extractsTitleWithFallbackAndUnescaping() {
        assertEquals("My App & Demo", extractHtmlTitle("<html><head><title>  My App &amp; Demo  </title></head></html>"))
        assertEquals("HTML 预览", extractHtmlTitle("<html><body>No title</body></html>"))
        assertEquals("HTML 预览", extractHtmlTitle("<title>   </title>"))
    }

    @Test
    fun preparesViewportAndWrapsSnippets() {
        val fullWithViewport = "<!DOCTYPE html><html><head><meta name=\"viewport\" content=\"width=device-width\"></head><body>ok</body></html>"
        assertEquals(fullWithViewport, prepareHtmlForPreview(fullWithViewport))

        val fullWithoutViewport = "<!DOCTYPE html><html><head><title>Hi</title></head><body>ok</body></html>"
        val injected = prepareHtmlForPreview(fullWithoutViewport)
        assertTrue(injected.contains("name=\"viewport\""))
        assertTrue(injected.contains("<title>Hi</title>"))

        val snippet = "<button>Click me</button>"
        val wrapped = prepareHtmlForPreview(snippet)
        assertTrue(wrapped.contains("<!DOCTYPE html>"))
        assertTrue(wrapped.contains("name=\"viewport\""))
        assertTrue(wrapped.contains(snippet))
    }

    @Test
    fun mapsExtensionsMimeTypesAndFileNames() {
        assertEquals("html", fileExtensionForLanguage("HTML"))
        assertEquals("kt", fileExtensionForLanguage("kotlin"))
        assertEquals("py", fileExtensionForLanguage("python"))
        assertEquals("svg", fileExtensionForLanguage("svg"))
        assertEquals("txt", fileExtensionForLanguage(""))
        assertEquals("js", fileExtensionForLanguage("javascript file.js"))

        assertEquals("text/html", mimeTypeForExtension("html"))
        assertEquals("image/svg+xml", mimeTypeForExtension("svg"))
        assertEquals("application/json", mimeTypeForExtension("json"))
        assertEquals("text/plain", mimeTypeForExtension("kt"))

        val fileName = buildCodeFileName("html", timestampMillis = 1700000000000L)
        assertTrue(fileName.startsWith("rho_") && fileName.endsWith(".html"))

        assertEquals("下载", formatSaveDirLabel(null))
        assertEquals("下载", formatSaveDirLabel("   "))
        assertEquals("MyCode", formatSaveDirLabel(" MyCode "))
    }
}
