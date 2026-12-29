package app.rho.ui

import app.rho.core.model.Attachment
import app.rho.core.model.ChatMessage
import app.rho.core.model.ContentBlock
import app.rho.core.model.MessageRole
import app.rho.core.model.Modality
import app.rho.core.model.ToolCallStatus
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.unit.dp
import app.rho.ui.components.MessageSegment
import app.rho.ui.components.activity.extractNewlyFoldedBlocks
import app.rho.ui.components.activity.formatDuration
import app.rho.ui.components.activity.splitToolOutputChunks
import app.rho.ui.components.computeLivePreviewSlotHeightDp
import app.rho.ui.components.groupContentBlocks
import app.rho.ui.screens.chat.ChatScrollController
import app.rho.ui.screens.chat.ChatScrollMode
import app.rho.ui.screens.chat.QueuedChatMessage
import app.rho.ui.screens.chat.computeExactBottomSpacerPx
import app.rho.ui.screens.chat.computeStreamingPinnedSpacerPx
import app.rho.ui.screens.chat.mergeQueuedMessages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatActivityAndQueueTest {

    @Test
    fun groupContentBlocks_completedMessageCollapsesAllPriorProcessAndProgressReportsIntoOneGroup() {
        val blocks = listOf(
            ContentBlock.ThinkingBlock(id = "th1", text = "plan", durationMs = 3_800L),
            ContentBlock.TextBlock(id = "tx1", text = "先确认命令能力和字幕能不能拿到。"),
            ContentBlock.ToolCallBlock(id = "tc1", name = "run_command", status = ToolCallStatus.ERROR, durationMs = 4_000L),
            ContentBlock.ToolCallBlock(id = "tc2", name = "run_command", status = ToolCallStatus.DONE, durationMs = 5_000L),
            ContentBlock.TextBlock(id = "tx2", text = "字幕其实能拿到，之前字段解析错了。"),
            ContentBlock.ToolCallBlock(id = "tc3", name = "run_command", status = ToolCallStatus.DONE, durationMs = 4_100L),
            ContentBlock.TextBlock(id = "tx_final", text = "一、系列地图\n完整总结在此。"),
        )
        val groupDurations = mapOf(
            "th1" to 3_800L,
            "tc1" to 9_000L,
            "tc3" to 4_100L,
        )

        val segments = groupContentBlocks(
            blocks = blocks,
            isMessageStreaming = false,
            groupDurations = groupDurations,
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
    fun groupContentBlocks_streamingKeepsPriorSummaryAboveProgressTextAndFoldsWhenNextTextArrives() {
        val durations = mapOf(
            "th1" to 1_800L,
            "tc1" to 3_600L,
            "tc3" to 2_800L,
        )
        val stage2Blocks = listOf(
            ContentBlock.ThinkingBlock(id = "th1", text = "thinking"),
            ContentBlock.TextBlock(id = "tx1", text = "先确认命令能力。"),
        )
        // Stage 2: thinking collapses above progress text 1.
        val stage2 = groupContentBlocks(stage2Blocks, isMessageStreaming = true, groupDurations = durations)
        assertEquals(2, stage2.size)
        val s2Top = stage2[0] as MessageSegment.ActivityGroup
        assertEquals("th1", s2Top.id)
        assertFalse(s2Top.isActive)
        assertEquals(1_800L, s2Top.durationMs)
        assertEquals("tx1", (stage2[1] as MessageSegment.Text).block.id)

        // Stage 3: tool runs below text 1; top summary stays visible above text 1 (NOT hidden!).
        val stage3Blocks = stage2Blocks + listOf(
            ContentBlock.ToolCallBlock(id = "tc1", name = "run_command", status = ToolCallStatus.RUNNING),
        )
        val stage3 = groupContentBlocks(stage3Blocks, isMessageStreaming = true, groupDurations = durations)
        assertEquals(3, stage3.size)
        val s3Top = stage3[0] as MessageSegment.ActivityGroup
        assertEquals("th1", s3Top.id)
        assertFalse(s3Top.isActive)
        assertEquals(1_800L, s3Top.durationMs)
        assertEquals("tx1", (stage3[1] as MessageSegment.Text).block.id)
        val s3Active = stage3[2] as MessageSegment.ActivityGroup
        assertEquals("tc1", s3Active.id)
        assertTrue(s3Active.isActive)
        assertEquals(3_600L, s3Active.durationMs)

        // Stage 4: next progress text 2 arrives -> th1 + tx1 + tc1 merge into one collapsed bar above tx2.
        val stage4Blocks = stage2Blocks + listOf(
            ContentBlock.ToolCallBlock(id = "tc1", name = "run_command", status = ToolCallStatus.DONE),
            ContentBlock.TextBlock(id = "tx2", text = "字幕能拿到，继续抓重点期数。"),
        )
        val stage4 = groupContentBlocks(stage4Blocks, isMessageStreaming = true, groupDurations = durations)
        assertEquals(2, stage4.size)
        val s4Top = stage4[0] as MessageSegment.ActivityGroup
        assertEquals("th1", s4Top.id)
        assertEquals(3, s4Top.items.size)
        assertFalse(s4Top.isActive)
        assertEquals(5_400L, s4Top.durationMs)
        assertEquals("tx2", (stage4[1] as MessageSegment.Text).block.id)

        // Stage 5: new tool runs below tx2 -> merged top bar stays above tx2, new active group below tx2.
        val stage5Blocks = stage4Blocks + listOf(
            ContentBlock.ToolCallBlock(id = "tc3", name = "run_command", status = ToolCallStatus.RUNNING),
        )
        val stage5 = groupContentBlocks(stage5Blocks, isMessageStreaming = true, groupDurations = durations)
        assertEquals(3, stage5.size)
        val s5Top = stage5[0] as MessageSegment.ActivityGroup
        assertEquals("th1", s5Top.id)
        assertEquals(3, s5Top.items.size)
        assertFalse(s5Top.isActive)
        assertEquals(5_400L, s5Top.durationMs)
        assertEquals("tx2", (stage5[1] as MessageSegment.Text).block.id)
        val s5Active = stage5[2] as MessageSegment.ActivityGroup
        assertEquals("tc3", s5Active.id)
        assertTrue(s5Active.isActive)
        assertEquals(2_800L, s5Active.durationMs)

        // Early stop / queue handoff at Stage 3 without trailing text -> collapses into ONE group.
        val stoppedAtStage3 = groupContentBlocks(stage3Blocks, isMessageStreaming = false, groupDurations = durations)
        assertEquals(1, stoppedAtStage3.size)
        val merged = stoppedAtStage3.single() as MessageSegment.ActivityGroup
        assertEquals("th1", merged.id)
        assertEquals(3, merged.items.size)
        assertFalse(merged.isActive)
        assertEquals(5_400L, merged.durationMs)
    }

    @Test
    fun finalReplyText_skipsFoldedProgressReportsAndFallsBackWhenEmpty() {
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
    fun groupContentBlocks_ignoresBlankTextBetweenActivityBlocks() {
        val blocks = listOf(
            ContentBlock.ThinkingBlock(id = "th1", text = "plan"),
            ContentBlock.TextBlock(id = "tx_blank", text = "  \n "),
            ContentBlock.ToolCallBlock(id = "tc1", name = "run_command", status = ToolCallStatus.RUNNING),
        )
        val segments = groupContentBlocks(blocks, isMessageStreaming = true)
        assertEquals(1, segments.size)
        val group = segments.single() as MessageSegment.ActivityGroup
        assertEquals("th1", group.id)
        assertEquals(2, group.items.size)
        assertTrue(group.isActive)
    }

    @Test
    fun computeExactBottomSpacerPx_neverAddsExtraBlankScrollSpace() {
        // First turn in conversation: user message is already at index 0 -> zero spacer needed.
        assertEquals(
            0,
            computeExactBottomSpacerPx(
                usableHeightPx = 1000,
                lastUserItemIndex = 0,
                lastTurnItemKeysEmpty = false,
                turnOuterHeightPx = 160,
                lastUserTopSpacingPx = 0,
            ),
        )

        // Multi-turn initial unmeasured frame: reserves full usableHeight so scrollToItem can reach top.
        assertEquals(
            1000,
            computeExactBottomSpacerPx(
                usableHeightPx = 1000,
                lastUserItemIndex = 4,
                lastTurnItemKeysEmpty = false,
                turnOuterHeightPx = 0,
                lastUserTopSpacingPx = 54,
            ),
        )

        // Multi-turn short reply: spacer is exact deficit (turnVisible + spacer == usableHeight).
        val spacer = computeExactBottomSpacerPx(
            usableHeightPx = 1000,
            lastUserItemIndex = 4,
            lastTurnItemKeysEmpty = false,
            turnOuterHeightPx = 354, // 54px top spacing + 300px visible turn content
            lastUserTopSpacingPx = 54,
        )
        assertEquals(700, spacer)

        // Multi-turn reply exceeding viewport: zero spacer.
        assertEquals(
            0,
            computeExactBottomSpacerPx(
                usableHeightPx = 1000,
                lastUserItemIndex = 4,
                lastTurnItemKeysEmpty = false,
                turnOuterHeightPx = 1200,
                lastUserTopSpacingPx = 54,
            ),
        )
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

    @Test
    fun extractNewlyFoldedBlocks_handlesInitialMountActiveGroupAndConsecutiveProgressReports() {
        val th1 = ContentBlock.ThinkingBlock(id = "th1", text = "plan")
        val tx1 = ContentBlock.TextBlock(id = "tx1", text = "先检查一下")
        val blank = ContentBlock.TextBlock(id = "tx_blank", text = "  \n ")
        val tc1 = ContentBlock.ToolCallBlock(id = "tc1", name = "run_command", status = ToolCallStatus.DONE)

        // Initial mount never plays a phantom exit animation.
        assertTrue(extractNewlyFoldedBlocks(prevBlockIds = null, currentItems = listOf(th1, tx1, tc1), isActive = false).isEmpty())

        // Active group accumulating items never triggers fold exit.
        assertTrue(extractNewlyFoldedBlocks(prevBlockIds = setOf("th1"), currentItems = listOf(th1, tc1), isActive = true).isEmpty())

        // Stage 3 -> Stage 4: th1 stays inactive while tx1 + tc1 fold into it (blank text ignored).
        val folded = extractNewlyFoldedBlocks(
            prevBlockIds = setOf("th1"),
            currentItems = listOf(th1, blank, tx1, tc1),
            isActive = false,
        )
        assertEquals(listOf(tx1, tc1), folded)

        // No-thinking Stage 3 -> Stage 4: tc1 flips active->inactive while tx1 is prepended.
        val prepended = extractNewlyFoldedBlocks(
            prevBlockIds = setOf("tc1"),
            currentItems = listOf(tx1, tc1),
            isActive = false,
        )
        assertEquals(listOf(tx1), prepended)
    }

    @Test
    fun computeStreamingPinnedSpacerPx_holdsConstantPadDuringStreamingAndSettlesCleanly() {
        // First turn (lastUserItemIndex == 0) never needs spacer.
        assertEquals(
            0,
            computeStreamingPinnedSpacerPx(
                usableHeightPx = 1000,
                lastUserItemIndex = 0,
                userOuterHeightPx = 154,
                lastUserTopSpacingPx = 0,
            ),
        )

        // Unmeasured user bubble reserves full usableHeight so initial jump never falls short.
        assertEquals(
            1000,
            computeStreamingPinnedSpacerPx(
                usableHeightPx = 1000,
                lastUserItemIndex = 4,
                userOuterHeightPx = 0,
                lastUserTopSpacingPx = 54,
            ),
        )

        // Constant streaming pad = usableHeight - userVisibleHeight = 1000 - (154 - 54) = 900.
        assertEquals(
            900,
            computeStreamingPinnedSpacerPx(
                usableHeightPx = 1000,
                lastUserItemIndex = 4,
                userOuterHeightPx = 154,
                lastUserTopSpacingPx = 54,
            ),
        )

        val controller = ChatScrollController(
            listState = LazyListState(),
            initialMode = ChatScrollMode.PINNED_TO_LAST_USER_TURN,
            initialStreamingPad = true,
        )
        val keys = setOf("u:2", "a:2:act:th1")
        controller.recordTurnItemHeight("u:2", 154, isLastUserItem = true)
        controller.recordTurnItemHeight("a:2:act:th1", 320)

        // While pinned + streaming, spacer stays constant at 900 regardless of wild assistant
        // height fluctuations (thinking <-> tools <-> collapse) so LazyColumn can never clamp.
        assertEquals(
            900,
            controller.computeBottomSpacerPx(
                usableHeightPx = 1000,
                lastUserItemIndex = 4,
                lastUserItemKey = "u:2",
                lastTurnItemKeys = keys,
                lastUserTopSpacingPx = 54,
            ),
        )
        controller.recordTurnItemHeight("a:2:act:th1", 60)
        assertEquals(
            900,
            controller.computeBottomSpacerPx(
                usableHeightPx = 1000,
                lastUserItemIndex = 4,
                lastUserItemKey = "u:2",
                lastTurnItemKeys = keys,
                lastUserTopSpacingPx = 54,
            ),
        )

        // Once streaming settles, spacer drops cleanly to exactDeficit (1000 - (100 + 60) = 840),
        // leaving turnVisibleHeight + spacer == 1000 (zero jump, zero extra blank space).
        controller.updateStreamingPad(false)
        assertEquals(
            840,
            controller.computeBottomSpacerPx(
                usableHeightPx = 1000,
                lastUserItemIndex = 4,
                lastUserItemKey = "u:2",
                lastTurnItemKeys = keys,
                lastUserTopSpacingPx = 54,
            ),
        )

        // Long reply exceeding viewport settles to 0 spacer.
        controller.recordTurnItemHeight("a:2:act:th1", 1100)
        assertEquals(
            0,
            controller.computeBottomSpacerPx(
                usableHeightPx = 1000,
                lastUserItemIndex = 4,
                lastUserItemKey = "u:2",
                lastTurnItemKeys = keys,
                lastUserTopSpacingPx = 54,
            ),
        )

        // User drag immediately releases streaming pad and switches to FREE_BROWSING.
        controller.pinToLastUserTurn(streamingPad = true)
        assertTrue(controller.isStreamingPadActive)
        controller.onUserDragStarted()
        assertFalse(controller.isStreamingPadActive)
        assertEquals(ChatScrollMode.FREE_BROWSING, controller.mode)
    }

    @Test
    fun computeLivePreviewSlotHeightDp_accommodatesBothThreeLinesAndTwoToolRows() {
        // Default 1.0x fontScale: bodyLarge lineHeight = 24.dp -> 3 lines = 72.dp >= 2 tool rows (68.dp).
        assertEquals(72.dp, computeLivePreviewSlotHeightDp(24.dp))
        // Compact fontScale (0.8x): 3 * 19.dp = 57.dp < 2 * 19.dp + 20.dp = 58.dp -> takes 58.dp so 2 tool rows never clip.
        assertEquals(58.dp, computeLivePreviewSlotHeightDp(19.dp))
        // Large fontScale (1.25x): 3 * 30.dp = 90.dp >= 2 * 30.dp + 20.dp = 80.dp -> takes 90.dp so 3 thinking lines never clip.
        assertEquals(90.dp, computeLivePreviewSlotHeightDp(30.dp))
    }
}
