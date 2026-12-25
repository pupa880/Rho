package app.rho.ui

import app.rho.core.model.Attachment
import app.rho.core.model.ChatMessage
import app.rho.core.model.ContentBlock
import app.rho.core.model.MessageRole
import app.rho.core.model.Modality
import app.rho.core.model.ToolCallStatus
import app.rho.ui.components.MessageSegment
import app.rho.ui.components.activity.formatDuration
import app.rho.ui.components.activity.splitToolOutputChunks
import app.rho.ui.components.findLatestActiveCommentary
import app.rho.ui.components.groupContentBlocks
import app.rho.ui.screens.chat.QueuedChatMessage
import app.rho.ui.screens.chat.mergeQueuedMessages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatActivityAndQueueTest {

    @Test
    fun groupContentBlocks_collapsesInterleavedCommentaryIntoSingleActivityGroup() {
        val blocks = listOf(
            ContentBlock.ThinkingBlock(id = "th1", text = "plan", durationMs = 3_800L),
            ContentBlock.TextBlock(id = "tx1", text = "先确认命令能力和字幕能不能拿到。"),
            ContentBlock.ToolCallBlock(id = "tc1", name = "run_command", status = ToolCallStatus.ERROR, durationMs = 4_000L),
            ContentBlock.ToolCallBlock(id = "tc2", name = "run_command", status = ToolCallStatus.DONE, durationMs = 5_000L),
            ContentBlock.TextBlock(id = "tx2", text = "字幕其实能拿到，之前字段解析错了。"),
            ContentBlock.ToolCallBlock(id = "tc3", name = "run_command", status = ToolCallStatus.DONE, durationMs = 4_100L),
            ContentBlock.TextBlock(id = "tx_final", text = "一、系列地图\n完整总结在此。"),
        )
        // Simulate legacy per-segment durations map.
        val legacyDurations = mapOf(
            "th1" to 3_800L,
            "tc1" to 9_000L,
            "tc3" to 4_100L,
        )

        val segments = groupContentBlocks(
            blocks = blocks,
            isMessageStreaming = false,
            groupDurations = legacyDurations,
        )

        assertEquals(2, segments.size)
        val group = segments[0] as MessageSegment.ActivityGroup
        assertEquals("th1", group.id)
        assertEquals(6, group.items.size)
        assertFalse(group.isActive)
        assertEquals(16_900L, group.durationMs)

        val finalText = segments[1] as MessageSegment.Text
        assertEquals("tx_final", finalText.block.id)
        assertEquals("一、系列地图\n完整总结在此。", finalText.block.text)
    }

    @Test
    fun groupContentBlocks_streamingTextStaysVisibleUntilNextToolAbsorbsIt() {
        val midStreamingBlocks = listOf(
            ContentBlock.ThinkingBlock(id = "th1", text = "thinking"),
            ContentBlock.ToolCallBlock(id = "tc1", name = "run_command", status = ToolCallStatus.DONE),
            ContentBlock.TextBlock(id = "tx1", text = "现在我抓其中最关键几期的完整字幕。"),
        )
        val duringText = groupContentBlocks(midStreamingBlocks, isMessageStreaming = true)
        assertEquals(2, duringText.size)
        assertFalse((duringText[0] as MessageSegment.ActivityGroup).isActive)
        assertEquals("tx1", (duringText[1] as MessageSegment.Text).block.id)

        val afterNextTool = groupContentBlocks(
            blocks = midStreamingBlocks + ContentBlock.ToolCallBlock(id = "tc2", name = "run_command", status = ToolCallStatus.RUNNING),
            isMessageStreaming = true,
        )
        assertEquals(1, afterNextTool.size)
        val group = afterNextTool[0] as MessageSegment.ActivityGroup
        assertTrue(group.isActive)
        assertEquals(4, group.items.size)
        assertEquals("现在我抓其中最关键几期的完整字幕。", findLatestActiveCommentary(group.items))
    }

    @Test
    fun findLatestActiveCommentary_ignoresStaleCommentaryAfterNewThinking() {
        val items = listOf(
            ContentBlock.TextBlock(id = "tx1", text = "旧旁白"),
            ContentBlock.ToolCallBlock(id = "tc1", name = "run_command", status = ToolCallStatus.DONE),
            ContentBlock.ThinkingBlock(id = "th2", text = "新一轮思考"),
            ContentBlock.ToolCallBlock(id = "tc2", name = "run_command", status = ToolCallStatus.RUNNING),
        )
        assertNull(findLatestActiveCommentary(items))
    }

    @Test
    fun finalReplyText_skipsIntermediateCommentaryAndFallsBackWhenEmpty() {
        val completed = ChatMessage(
            role = MessageRole.ASSISTANT,
            blocks = listOf(
                ContentBlock.TextBlock(id = "tx1", text = "先查一下"),
                ContentBlock.ToolCallBlock(id = "tc1", name = "web_search", status = ToolCallStatus.DONE),
                ContentBlock.TextBlock(id = "tx2", text = "最终答案正文"),
            ),
        )
        assertEquals("最终答案正文", completed.finalReplyText)

        val interruptedMidway = ChatMessage(
            role = MessageRole.ASSISTANT,
            blocks = listOf(
                ContentBlock.TextBlock(id = "tx1", text = "先查一下"),
                ContentBlock.ToolCallBlock(id = "tc1", name = "web_search", status = ToolCallStatus.CANCELLED),
            ),
        )
        assertEquals("先查一下", interruptedMidway.finalReplyText)
    }

    @Test
    fun formatDuration_formatsMinutesAndSecondsAboveSixtySeconds() {
        assertEquals("3.8 秒", formatDuration(3_800L))
        assertEquals("52 秒", formatDuration(52_000L))
        assertEquals("1 分", formatDuration(60_000L))
        assertEquals("1 分 48 秒", formatDuration(108_000L))
    }

    @Test
    fun splitToolOutputChunks_preservesFullLongOutputWithoutLoss() {
        val full = (1..200).joinToString("\n") { "line-$it: https://example.com/$it payload_data_1234567890" }
        val chunks = splitToolOutputChunks(full, maxChunkChars = 500)
        assertTrue(chunks.size > 5)
        assertEquals(full, chunks.joinToString("\n"))
    }

    @Test
    fun mergeQueuedMessages_combinesTextQuotesAndDeduplicatesAttachments() {
        val att1 = Attachment(id = "a1", modality = Modality.IMAGE, displayName = "1.jpg", mimeType = "image/jpeg", uri = "file:///1.jpg")
        val att2 = Attachment(id = "a2", modality = Modality.IMAGE, displayName = "1_dup.jpg", mimeType = "image/jpeg", uri = "file:///1.jpg")
        val att3 = Attachment(id = "a3", modality = Modality.FILE, displayName = "doc.txt", mimeType = "text/plain", uri = "file:///doc.txt")

        val items = listOf(
            QueuedChatMessage(
                id = "q1",
                blocks = listOf(ContentBlock.TextBlock(id = "b1", text = "顺便看看置顶")),
                attachments = listOf(att1),
            ),
            QueuedChatMessage(
                id = "q2",
                blocks = listOf(ContentBlock.TextBlock(id = "b2", text = "还有最新一期")),
                attachments = listOf(att2, att3),
            ),
            QueuedChatMessage(
                id = "q3",
                blocks = listOf(
                    ContentBlock.QuoteBlock(id = "q_blk", text = "被引用段落"),
                    ContentBlock.TextBlock(id = "b3", text = "解释一下这段"),
                ),
            ),
        )

        val (blocks, attachments) = mergeQueuedMessages(items)
        assertEquals(2, attachments.size)
        assertEquals(listOf("file:///1.jpg", "file:///doc.txt"), attachments.map { it.uri })

        assertEquals(4, blocks.size)
        assertEquals("顺便看看置顶\n还有最新一期", (blocks[0] as ContentBlock.TextBlock).text)
        assertEquals("\n", (blocks[1] as ContentBlock.TextBlock).text)
        assertEquals("被引用段落", (blocks[2] as ContentBlock.QuoteBlock).text)
        assertEquals("解释一下这段", (blocks[3] as ContentBlock.TextBlock).text)
    }
}
