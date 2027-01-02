package app.rho.ui

import app.rho.core.model.ChatMessage
import app.rho.core.model.ContentBlock
import app.rho.core.model.Conversation
import app.rho.core.model.MessageRole
import app.rho.core.model.StreamFinishReason
import app.rho.platform.buildReplyNotificationContent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplyNotificationHelperTest {

    @Test
    fun completedUsesTitleAndFinalReplyPreview() {
        val conv = Conversation(
            id = "c1",
            title = "量子力学解释",
            nodes = mapOf(
                "m1" to ChatMessage(
                    id = "m1",
                    role = MessageRole.ASSISTANT,
                    blocks = listOf(
                        ContentBlock.ThinkingBlock(text = "先思考一下"),
                        ContentBlock.TextBlock(text = "第一段\n\n   第二段   内容"),
                    ),
                ),
            ),
        )

        val content = buildReplyNotificationContent(conv, StreamFinishReason.COMPLETED)
        assertEquals("量子力学解释", content.title)
        assertEquals("第一段 第二段 内容", content.body)
        assertFalse(content.isError)
    }

    @Test
    fun completedTruncatesLongReplyAndHandlesEmpty() {
        val longText = "甲".repeat(200)
        val conv = Conversation(
            id = "c2",
            title = "   ",
            nodes = mapOf(
                "m2" to ChatMessage(
                    id = "m2",
                    role = MessageRole.ASSISTANT,
                    blocks = listOf(ContentBlock.TextBlock(text = longText)),
                ),
            ),
        )
        val truncated = buildReplyNotificationContent(conv, StreamFinishReason.COMPLETED)
        assertEquals("回复已完成", truncated.title)
        assertTrue(truncated.body.endsWith("…"))
        assertEquals(160, truncated.body.length)

        val empty = buildReplyNotificationContent(null, StreamFinishReason.COMPLETED)
        assertEquals("回复已完成", empty.title)
        assertEquals("回复已完成，点击返回查看", empty.body)
    }

    @Test
    fun errorIncludesErrorMessage() {
        val conv = Conversation(
            id = "c3",
            title = "代码审查",
            nodes = mapOf(
                "m3" to ChatMessage(
                    id = "m3",
                    role = MessageRole.ASSISTANT,
                    errorMessage = "HTTP 429: Rate limit exceeded",
                ),
            ),
        )
        val content = buildReplyNotificationContent(conv, StreamFinishReason.ERROR)
        assertEquals("代码审查 · 生成失败", content.title)
        assertEquals("HTTP 429: Rate limit exceeded", content.body)
        assertTrue(content.isError)
    }
}
