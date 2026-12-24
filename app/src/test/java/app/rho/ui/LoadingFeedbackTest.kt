package app.rho.ui

import app.rho.ui.components.isSafeMarkdownImageUrl
import app.rho.ui.components.markdown.MarkdownImageTarget
import app.rho.ui.components.markdown.extractMarkdownImageTarget
import app.rho.ui.components.markdown.standaloneImageNode
import app.rho.ui.components.parseMarkdownToState
import app.rho.ui.screens.chat.ChatComposerState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.intellij.markdown.MarkdownElementTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LoadingFeedbackTest {
    private fun card(markdown: String): MarkdownImageTarget? {
        val state = parseMarkdownToState(markdown)
        val paragraph = state.node.children.first { it.type == MarkdownElementTypes.PARAGRAPH }
        val image = standaloneImageNode(paragraph) ?: return null
        return extractMarkdownImageTarget(markdown, image, state.referenceLinkHandler)
    }

    @Test
    fun standaloneImageCanShowCardBeforeDimensionsAreKnown() {
        val target = MarkdownImageTarget("https://example.org/photo.png", "照片")
        assertEquals(target, card("![照片](https://example.org/photo.png)"))
        assertEquals(target, card("![照片](<https://example.org/photo.png>)"))
        assertEquals(target, card("![照片][ref]\n\n[ref]: https://example.org/photo.png"))
        assertNull(card("文字 ![照片](https://example.org/photo.png) 文字"))
        assertNull(card("![a](https://example.org/a) ![b](https://example.org/b)"))
        assertNull(card("`![照片](https://example.org/photo.png)`"))
    }

    @Test
    fun localLinksStayBlockedAfterImageResolution() {
        for (url in listOf("file:///private/photo", "content://media/1", "/sdcard/photo")) {
            val target = requireNotNull(card("![照片](<$url>)"))
            assertFalse(isSafeMarkdownImageUrl(target.url))
        }
    }

    @Test
    fun concurrentImportsKeepSendBlockedUntilLastCompletionOrCancellation() = runTest {
        val composer = ChatComposerState()
        val first = launch(start = CoroutineStart.UNDISPATCHED) {
            composer.trackAttachmentImport("first") { CompletableDeferred<Unit>().await() }
        }
        assertTrue(composer.importingAttachments)
        composer.trackAttachmentImport("first") { error("Duplicate import") }
        composer.trackAttachmentImport("second") { assertTrue(composer.importingAttachments) }
        assertTrue(composer.importingAttachments)
        first.cancelAndJoin()
        assertFalse(composer.importingAttachments)
        composer.trackAttachmentImport("first") { assertTrue(composer.importingAttachments) }
        assertFalse(composer.importingAttachments)
    }
}
