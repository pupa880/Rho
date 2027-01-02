package app.rho.ui

import app.rho.core.model.ChatMessage
import app.rho.ui.screens.chat.DEFAULT_VISIBLE_MESSAGE_WINDOW
import app.rho.ui.screens.chat.sliceVisibleMessageWindow
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatWindowingTest {

    @Test
    fun returnsAllMessagesWhenWithinWindow() {
        val msgs = (1..10).map { ChatMessage.user("m$it") }
        val (visible, hidden) = sliceVisibleMessageWindow(msgs, DEFAULT_VISIBLE_MESSAGE_WINDOW)
        assertEquals(10, visible.size)
        assertEquals(0, hidden)
        assertEquals("m1", visible.first().plainText)
        assertEquals("m10", visible.last().plainText)
    }

    @Test
    fun slicesMostRecentMessagesAndReportsHiddenCount() {
        val msgs = (1..203).map { ChatMessage.user("m$it") }
        val (visible, hidden) = sliceVisibleMessageWindow(msgs, 36)
        assertEquals(36, visible.size)
        assertEquals(167, hidden)
        assertEquals("m168", visible.first().plainText)
        assertEquals("m203", visible.last().plainText)
    }
}
