package app.rho.ui

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import app.rho.ui.components.FastMarkdownMediaLookup
import app.rho.ui.components.ResolvedMarkdownMedia
import app.rho.ui.components.createRhoMarkdownAnnotator
import app.rho.ui.components.markdown.MarkdownImageTarget
import app.rho.ui.components.markdown.cacheImageAspectRatio
import app.rho.ui.components.markdown.cachedImageAspectRatio
import app.rho.ui.components.markdown.decodeMarkdownImageKey
import app.rho.ui.components.markdown.extractMarkdownImageTarget
import app.rho.ui.components.markdown.inlineKey
import app.rho.ui.components.normalizeImageReferer
import app.rho.ui.components.parseMarkdownToState
import app.rho.ui.components.resolveFastMarkdownMedia
import app.rho.ui.components.resolveSafeMarkdownMedia
import java.nio.file.Files
import com.mikepenz.markdown.utils.MARKDOWN_TAG_IMAGE_URL
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.ast.ASTNode
import org.junit.Assert.*
import org.junit.Test

class MarkdownImageRefererTest {
    private val url = "https://wx1.sinaimg.cn/photo.jpg?size=large#preview"
    private val referer = "https://weibo.com/"

    private fun images(node: ASTNode): List<ASTNode> =
        if (node.type == MarkdownElementTypes.IMAGE) listOf(node) else node.children.flatMap(::images)

    private fun target(markdown: String): MarkdownImageTarget {
        val state = parseMarkdownToState(markdown)
        return requireNotNull(extractMarkdownImageTarget(markdown, images(state.node).single(), state.referenceLinkHandler))
    }

    @Test
    fun extractsOptionalTitleWithoutChangingUrlOrAlt() {
        val expected = MarkdownImageTarget(url, "微博配图", referer)
        assertEquals(expected, target("""![微博配图]($url "referer: $referer")"""))
        assertEquals(expected, target("![微博配图]($url 'Referer: $referer')"))
        assertEquals(expected, target("![微博配图]($url (referer: $referer))"))
        assertNull(target("""![微博配图]($url "ordinary image title")""").referer)
        assertNull(target("![微博配图]($url)").referer)
    }

    @Test
    fun resolvesReferenceTitlesWithoutChangingNormalLinks() {
        val markdown = """![微博配图][Photo]

[photo]: <$url> "referer: $referer"
"""
        val state = parseMarkdownToState(markdown)
        assertEquals(MarkdownImageTarget(url, "微博配图", referer), target(markdown))
        assertEquals("<$url>", state.referenceLinkHandler.find("[Photo]"))
        assertEquals(referer, target("""![Photo]

[Photo]: $url "referer: $referer"
""").referer)
    }

    @Test
    fun inlineAnnotationsKeepHeadersDistinctForTheSameUrl() {
        val markdown = """before ![a]($url "referer: $referer") and ![b]($url "referer: https://m.weibo.cn/") after"""
        val state = parseMarkdownToState(markdown)
        val annotator = requireNotNull(createRhoMarkdownAnnotator(SpanStyle()).annotate)
        val sources = images(state.node).map { requireNotNull(extractMarkdownImageTarget(markdown, it)) }
        val keys = images(state.node).map { image ->
            val builder = AnnotatedString.Builder()
            assertTrue(annotator.invoke(builder, markdown, image))
            builder.toAnnotatedString().getStringAnnotations(0, builder.length).single().item
                .removePrefix("${MARKDOWN_TAG_IMAGE_URL}_")
        }
        assertNotEquals(keys[0], keys[1])
        sources.zip(keys).forEach { (source, key) ->
            assertEquals(source.inlineKey(), key)
            assertEquals(source.copy(alt = ""), decodeMarkdownImageKey(key))
        }
    }

    @Test
    fun invalidReferersCannotBecomeRequestHeaders() {
        for (value in listOf("file:///tmp/a", "javascript:alert(1)", "https://weibo.com/\r\nX-Extra: bad", "https://", "")) {
            assertNull(normalizeImageReferer(value))
        }
        assertNull(target("""![a]($url "referer: file:///tmp/a")""").referer)
        assertNull(target("""![a](data:image/png;base64,AAAA "referer: $referer")""").referer)
        assertNull(decodeMarkdownImageKey("rho-image:invalid"))
        assertEquals(url, decodeMarkdownImageKey(url)?.url)
    }

    @Test
    fun fastMediaLookupAvoidsDiskIoAndCachesResolvedWorkspaceMedia() {
        val dir = Files.createTempDirectory("rho-fast-media-test").toFile()
        try {
            val img = dir.resolve("chart.png").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
            assertEquals(
                FastMarkdownMediaLookup.Resolved(ResolvedMarkdownMedia.RemoteImage(url)),
                resolveFastMarkdownMedia(url, dir),
            )
            assertEquals(FastMarkdownMediaLookup.Blocked, resolveFastMarkdownMedia("file:///etc/hosts", dir))
            assertEquals(FastMarkdownMediaLookup.NeedsWorkspaceLookup, resolveFastMarkdownMedia("chart.png", dir))

            val resolved = resolveSafeMarkdownMedia("chart.png", dir)
            assertEquals(ResolvedMarkdownMedia.LocalImage(img.canonicalFile), resolved)
            assertEquals(
                FastMarkdownMediaLookup.Resolved(ResolvedMarkdownMedia.LocalImage(img.canonicalFile)),
                resolveFastMarkdownMedia("chart.png", dir),
            )

            cacheImageAspectRatio("https://example.com/aspect-test.png", 1.5f)
            assertEquals(1.5f, cachedImageAspectRatio("https://example.com/aspect-test.png"))
        } finally {
            dir.deleteRecursively()
        }
    }
}
