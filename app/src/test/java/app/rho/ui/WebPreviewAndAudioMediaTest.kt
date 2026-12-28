package app.rho.ui

import app.rho.core.model.WebPreviewNetworkPolicy
import app.rho.ui.components.ResolvedMarkdownMedia
import app.rho.ui.components.resolveSafeMarkdownMedia
import app.rho.ui.components.widget.ByteRange
import app.rho.ui.components.widget.PREVIEW_BASE_URL
import app.rho.ui.components.widget.WIDGET_BASE_URL
import app.rho.ui.components.widget.WIDGET_CHARTJS_SCRIPT_URL
import app.rho.ui.components.widget.WIDGET_RUNTIME_SCRIPT_URL
import app.rho.ui.components.widget.WebPreviewRequestDecision
import app.rho.ui.components.widget.buildWidgetCspPolicy
import app.rho.ui.components.widget.decideWebPreviewRequest
import app.rho.ui.components.widget.parseSingleByteRange
import app.rho.ui.components.widget.percentDecodePath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class WebPreviewAndAudioMediaTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `decideWebPreviewRequest maps workspace paths and bundled scripts`() {
        val runtime = decideWebPreviewRequest(
            url = WIDGET_RUNTIME_SCRIPT_URL,
            baseUrl = WIDGET_BASE_URL,
            networkPolicy = WebPreviewNetworkPolicy.BLOCK,
            sessionDecision = null,
            serveBundledWidgetAssets = true,
        )
        assertTrue(runtime is WebPreviewRequestDecision.BundledAsset)

        val chart = decideWebPreviewRequest(
            url = WIDGET_CHARTJS_SCRIPT_URL,
            baseUrl = WIDGET_BASE_URL,
            networkPolicy = WebPreviewNetworkPolicy.BLOCK,
            sessionDecision = null,
            serveBundledWidgetAssets = true,
        )
        assertTrue(chart is WebPreviewRequestDecision.BundledAsset)

        val wsMedia = decideWebPreviewRequest(
            url = "${WIDGET_BASE_URL}media/fairy_lights.mp3?v=1",
            baseUrl = WIDGET_BASE_URL,
            networkPolicy = WebPreviewNetworkPolicy.BLOCK,
            sessionDecision = null,
            serveBundledWidgetAssets = true,
        )
        assertEquals(WebPreviewRequestDecision.WorkspaceFile("media/fairy_lights.mp3"), wsMedia)

        val htmlPreviewMedia = decideWebPreviewRequest(
            url = "${PREVIEW_BASE_URL}uploads/%E9%9F%B3%E9%A2%91+1.ogg",
            baseUrl = PREVIEW_BASE_URL,
            networkPolicy = WebPreviewNetworkPolicy.BLOCK,
            sessionDecision = null,
            serveBundledWidgetAssets = false,
        )
        assertEquals(WebPreviewRequestDecision.WorkspaceFile("uploads/音频+1.ogg"), htmlPreviewMedia)
    }

    @Test
    fun `decideWebPreviewRequest enforces ALLOW, ASK, and BLOCK policies`() {
        val extUrl = "https://cdn.example.com/audio/demo.mp3"

        assertEquals(
            WebPreviewRequestDecision.AllowNative,
            decideWebPreviewRequest(extUrl, WIDGET_BASE_URL, WebPreviewNetworkPolicy.ALLOW, null, true),
        )
        assertEquals(
            WebPreviewRequestDecision.BlockExternal(promptHost = null),
            decideWebPreviewRequest(extUrl, WIDGET_BASE_URL, WebPreviewNetworkPolicy.BLOCK, null, true),
        )
        assertEquals(
            WebPreviewRequestDecision.BlockExternal(promptHost = "cdn.example.com"),
            decideWebPreviewRequest(extUrl, WIDGET_BASE_URL, WebPreviewNetworkPolicy.ASK, null, true),
        )
        assertEquals(
            WebPreviewRequestDecision.AllowNative,
            decideWebPreviewRequest(extUrl, WIDGET_BASE_URL, WebPreviewNetworkPolicy.ASK, true, true),
        )
        assertEquals(
            WebPreviewRequestDecision.BlockExternal(promptHost = null),
            decideWebPreviewRequest(extUrl, WIDGET_BASE_URL, WebPreviewNetworkPolicy.ASK, false, true),
        )

        // Forbidden local schemes remain blocked even when ALLOW is enabled.
        assertEquals(
            WebPreviewRequestDecision.BlockForbidden,
            decideWebPreviewRequest("file:///etc/passwd", WIDGET_BASE_URL, WebPreviewNetworkPolicy.ALLOW, true, true),
        )
        assertEquals(
            WebPreviewRequestDecision.BlockForbidden,
            decideWebPreviewRequest("content://media/external/audio/1", PREVIEW_BASE_URL, WebPreviewNetworkPolicy.ALLOW, true, false),
        )
    }

    @Test
    fun `parseSingleByteRange handles standard, open-ended, suffix, and invalid ranges`() {
        assertEquals(ByteRange(0L, 99L), parseSingleByteRange("bytes=0-99", 1000L))
        assertEquals(ByteRange(500L, 999L), parseSingleByteRange("bytes=500-", 1000L))
        assertEquals(ByteRange(800L, 999L), parseSingleByteRange("bytes=-200", 1000L))
        assertEquals(ByteRange(900L, 999L), parseSingleByteRange("bytes=900-5000", 1000L))
        assertEquals(ByteRange(-1L, -1L), parseSingleByteRange("bytes=1000-1200", 1000L))
        assertNull(parseSingleByteRange("items=0-10", 1000L))
    }

    @Test
    fun `percentDecodePath preserves literal plus signs and decodes utf8`() {
        assertEquals("media/a+b 测试.mp3", percentDecodePath("media/a+b%20%E6%B5%8B%E8%AF%95.mp3"))
    }

    @Test
    fun `buildWidgetCspPolicy includes same-origin media-src and toggles external network`() {
        val offline = buildWidgetCspPolicy(allowExternalNetworkInCsp = false)
        assertTrue(offline.contains("media-src https://rho-widget.local data: blob:"))
        assertTrue(offline.contains("img-src https://rho-widget.local data: blob:"))
        assertTrue(!offline.contains("https: http:"))

        val network = buildWidgetCspPolicy(allowExternalNetworkInCsp = true)
        assertTrue(network.contains("media-src https://rho-widget.local https: http: data: blob:"))
        assertTrue(network.contains("connect-src https://rho-widget.local https: http: data: blob:"))
    }

    @Test
    fun `resolveSafeMarkdownMedia resolves workspace audio and blocks traversal`() {
        val ws = tempFolder.newFolder("ws")
        val mediaDir = File(ws, "media").apply { mkdirs() }
        val mp3 = File(mediaDir, "fairy_lights.mp3").apply { writeBytes(byteArrayOf(0x49, 0x44, 0x33)) }
        val ogg = File(mediaDir, "fairylightsmix.ogg").apply { writeBytes(byteArrayOf(0x4F, 0x67, 0x67, 0x53)) }
        File(tempFolder.root, "outside.mp3").writeBytes(byteArrayOf(0x49, 0x44, 0x33))

        val resolvedMp3 = resolveSafeMarkdownMedia("media/fairy_lights.mp3", ws)
        assertTrue(resolvedMp3 is ResolvedMarkdownMedia.LocalAudio)
        assertEquals(mp3.canonicalFile, (resolvedMp3 as ResolvedMarkdownMedia.LocalAudio).file.canonicalFile)

        val resolvedOgg = resolveSafeMarkdownMedia("media/fairylightsmix.ogg", ws)
        assertTrue(resolvedOgg is ResolvedMarkdownMedia.LocalAudio)
        assertEquals(ogg.canonicalFile, (resolvedOgg as ResolvedMarkdownMedia.LocalAudio).file.canonicalFile)

        assertNull(resolveSafeMarkdownMedia("../outside.mp3", ws))
        assertNull(resolveSafeMarkdownMedia("file://${mp3.absolutePath}", ws))
    }
}
