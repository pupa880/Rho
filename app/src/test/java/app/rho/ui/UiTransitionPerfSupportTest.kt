package app.rho.ui

import app.rho.core.model.ChatMessage
import app.rho.core.model.ContentBlock
import app.rho.core.model.Conversation
import app.rho.core.model.MessageRole
import app.rho.ui.screens.chat.ChatActions
import app.rho.ui.screens.chat.ChatUiState
import app.rho.ui.screens.chat.PrewarmedChatStore
import app.rho.ui.screens.findVisibleLogicalLineRange
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UiTransitionPerfSupportTest {

    @Test
    fun findVisibleLogicalLineRange_clipsLargeFileToViewport() {
        val lineHeight = 20f
        val range = findVisibleLogicalLineRange(
            lineCount = 2000,
            viewportTopPx = 1000f,
            viewportBottomPx = 1400f,
            lineTopAt = { it * lineHeight },
            lineBottomAt = { (it + 1) * lineHeight },
        )
        // Line 49 spans [980, 1000], line 50 spans [1000, 1020], ..., line 70 spans [1400, 1420]
        assertEquals(49..70, range)
    }

    @Test
    fun findVisibleLogicalLineRange_handlesEmptyAndOutOfBounds() {
        assertTrue(
            findVisibleLogicalLineRange(
                lineCount = 0,
                viewportTopPx = 0f,
                viewportBottomPx = 500f,
                lineTopAt = { 0f },
                lineBottomAt = { 20f },
            ).isEmpty(),
        )
        assertTrue(
            findVisibleLogicalLineRange(
                lineCount = 10,
                viewportTopPx = 5000f,
                viewportBottomPx = 6000f,
                lineTopAt = { it * 20f },
                lineBottomAt = { (it + 1) * 20f },
            ).isEmpty(),
        )
    }

    @Test
    fun prewarmedChatStore_consumesMatchingConversationOnceAndRejectsStale() = runTest {
        val userMsg = ChatMessage(
            id = "u1",
            role = MessageRole.USER,
            blocks = listOf(ContentBlock.TextBlock(text = "Hello")),
        )
        val asstMsg = ChatMessage(
            id = "a1",
            parentId = "u1",
            role = MessageRole.ASSISTANT,
            blocks = listOf(ContentBlock.TextBlock(text = "# Title\n\nParagraph with **bold** text.")),
        )
        val conv = Conversation(id = "c1", title = "Test")
            .appendMessage(userMsg)
            .appendMessage(asstMsg)

        val state = ChatUiState(
            providers = emptyList(),
            drawerConversations = emptyList(),
            activeConversation = null,
            draftReasoningEffort = app.rho.core.model.ReasoningEffort.AUTO,
            selectedPair = null,
            streamingMessageId = null,
            statusBanner = null,
            scrollToUserMessageId = null,
        )
        val actions = ChatActions(
            onAcknowledgeUserScroll = {},
            onDismissBanner = {},
            onSelectModel = { _, _ -> },
            onSelectReasoningEffort = {},
            onNewConversation = {},
            onOpenConversation = {},
            onRenameConversation = { _, _ -> },
            onDeleteConversation = {},
            onSendMessage = { _, _ -> },
            onEditAndResendMessage = { _, _, _ -> },
            onRegenerateMessage = {},
            onStopStreaming = {},
            onOpenSettings = {},
            onOpenProviders = {},
            onPreviewHtml = { _, _ -> },
            onResolveAttachment = { _, _ ->
                app.rho.core.model.AttachmentImportResult.Unsupported("", "")
            },
        )

        val store = PrewarmedChatStore()
        store.prewarm(conv, streamId = null, state = state, actions = actions)

        // Mismatched display setting should not consume the cached entry.
        assertNull(store.consumeIfMatches(conv, streamId = null, state = state.copy(usageConvertToCny = true)))

        // Matching state consumes the prewarmed PreparedChat once.
        val consumed = store.consumeIfMatches(conv, streamId = null, state = state)
        assertNotNull(consumed)
        assertTrue(consumed!!.hasMessages)
        assertEquals(0, consumed.lastUserIndex)

        // Second consume returns null because the entry was already taken.
        assertNull(store.consumeIfMatches(conv, streamId = null, state = state))
    }

    @Test
    fun prewarmedChatStore_reusesStreamingPrefixWhenTailTokensArriveDuringDrawerClose() = runTest {
        val userMsg = ChatMessage(
            id = "u1",
            role = MessageRole.USER,
            blocks = listOf(ContentBlock.TextBlock(text = "Stream me")),
        )
        val asstInitial = ChatMessage(
            id = "a1",
            parentId = "u1",
            role = MessageRole.ASSISTANT,
            blocks = listOf(ContentBlock.TextBlock(text = "Hello")),
        )
        val convAtTap = Conversation(id = "c_stream", title = "Stream")
            .appendMessage(userMsg)
            .appendMessage(asstInitial)
        val convAfterClose = convAtTap.updateMessage("a1") { msg ->
            msg.copy(blocks = listOf(ContentBlock.TextBlock(text = "Hello world, streaming more tokens...")))
        }

        val state = ChatUiState(
            providers = emptyList(),
            drawerConversations = emptyList(),
            activeConversation = null,
            draftReasoningEffort = app.rho.core.model.ReasoningEffort.AUTO,
            selectedPair = null,
            streamingMessageId = "a1",
            statusBanner = null,
            scrollToUserMessageId = null,
        )
        val actions = ChatActions(
            onAcknowledgeUserScroll = {},
            onDismissBanner = {},
            onSelectModel = { _, _ -> },
            onSelectReasoningEffort = {},
            onNewConversation = {},
            onOpenConversation = {},
            onRenameConversation = { _, _ -> },
            onDeleteConversation = {},
            onSendMessage = { _, _ -> },
            onEditAndResendMessage = { _, _, _ -> },
            onRegenerateMessage = {},
            onStopStreaming = {},
            onOpenSettings = {},
            onOpenProviders = {},
            onPreviewHtml = { _, _ -> },
            onResolveAttachment = { _, _ ->
                app.rho.core.model.AttachmentImportResult.Unsupported("", "")
            },
        )

        val store = PrewarmedChatStore()
        store.prewarm(convAtTap, streamId = "a1", state = state, actions = actions)

        // Even though the streaming message received new tokens while the drawer was closing,
        // consumeForPreparation should still hit and hand over the StreamingPrefix for O(1) delta build.
        val consumed = store.consumeForPreparation(convAfterClose, streamId = "a1", state = state)
        assertNotNull(consumed)
        assertNotNull(consumed!!.streamingPrefix)
        assertNotNull(consumed.streamingPrefix!!.matchingTail(convAfterClose, "a1"))
        // And it is consumed once.
        assertNull(store.consumeForPreparation(convAfterClose, streamId = "a1", state = state))
    }

    @Test
    fun shouldDrawOverlayLayer_skipsThirdLayerDuringPopAndSettledUnderlay() {
        // Active foreground and exiting foreground always draw.
        assertTrue(
            shouldDrawOverlayLayer(
                isTopActive = true,
                isExiting = false,
                isImmediateUnderlay = false,
                predictiveBackDragFraction = 0f,
                topActiveSlideFraction = 0f,
            ),
        )
        assertTrue(
            shouldDrawOverlayLayer(
                isTopActive = false,
                isExiting = true,
                isImmediateUnderlay = false,
                predictiveBackDragFraction = 0f,
                topActiveSlideFraction = 0f,
            ),
        )
        // During pop (e.g. stack [Settings, Tools] with Connectors exiting):
        // Tools is isTopActive (slideFraction <= 0f), Settings is isImmediateUnderlay -> must NOT draw!
        assertFalse(
            shouldDrawOverlayLayer(
                isTopActive = false,
                isExiting = false,
                isImmediateUnderlay = true,
                predictiveBackDragFraction = 0f,
                topActiveSlideFraction = -0.18f,
            ),
        )
        // Settled immediate underlay (topActiveSlideFraction == 0f, no drag) must NOT draw.
        assertFalse(
            shouldDrawOverlayLayer(
                isTopActive = false,
                isExiting = false,
                isImmediateUnderlay = true,
                predictiveBackDragFraction = 0f,
                topActiveSlideFraction = 0f,
            ),
        )
        // During push (topActive sliding in from right > 0) or predictive back drag -> immediate underlay MUST draw.
        assertTrue(
            shouldDrawOverlayLayer(
                isTopActive = false,
                isExiting = false,
                isImmediateUnderlay = true,
                predictiveBackDragFraction = 0f,
                topActiveSlideFraction = 0.4f,
            ),
        )
        assertTrue(
            shouldDrawOverlayLayer(
                isTopActive = false,
                isExiting = false,
                isImmediateUnderlay = true,
                predictiveBackDragFraction = 0.15f,
                topActiveSlideFraction = 0f,
            ),
        )
        // Deeper covered layers never draw even during drag.
        assertFalse(
            shouldDrawOverlayLayer(
                isTopActive = false,
                isExiting = false,
                isImmediateUnderlay = false,
                predictiveBackDragFraction = 0.3f,
                topActiveSlideFraction = 0.5f,
            ),
        )
    }
}
