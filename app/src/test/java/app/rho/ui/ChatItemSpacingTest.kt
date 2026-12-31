package app.rho.ui

import androidx.compose.ui.unit.dp
import app.rho.core.model.ChatMessage
import app.rho.core.model.MessageRole
import app.rho.ui.components.MessageSegment
import app.rho.ui.screens.chat.CHAT_MESSAGE_START_SPACING
import app.rho.ui.screens.chat.ChatContentChunk
import app.rho.ui.screens.chat.ChatListItem
import app.rho.ui.screens.chat.ProseBlockKind
import app.rho.ui.screens.chat.classifyProseEdges
import app.rho.ui.screens.chat.computeChatItemTopSpacing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatItemSpacingTest {

    @Test
    fun classifyProseEdges_handlesCommonMarkdownBlocksAndTrailingRefDefs() {
        assertEquals(ProseBlockKind.HEADING_MAJOR to ProseBlockKind.HEADING_MAJOR, classifyProseEdges("# 标题"))
        assertEquals(ProseBlockKind.HEADING_MAJOR to ProseBlockKind.HEADING_MAJOR, classifyProseEdges("## 二级标题"))
        assertEquals(ProseBlockKind.HEADING_MINOR to ProseBlockKind.HEADING_MINOR, classifyProseEdges("### 三级标题"))
        assertEquals(ProseBlockKind.DIVIDER to ProseBlockKind.DIVIDER, classifyProseEdges("---"))
        assertEquals(ProseBlockKind.LIST to ProseBlockKind.LIST, classifyProseEdges("- 第一项\n  - 子项\n- 第二项"))
        assertEquals(ProseBlockKind.LIST to ProseBlockKind.LIST, classifyProseEdges("1. 第一项\n2. 第二项"))
        assertEquals(ProseBlockKind.QUOTE to ProseBlockKind.QUOTE, classifyProseEdges("> 引用内容"))
        assertEquals(
            ProseBlockKind.TABLE to ProseBlockKind.TABLE,
            classifyProseEdges("| A | B |\n| :--- | ---: |\n| 1 | 2 |"),
        )
        assertEquals(
            ProseBlockKind.IMAGE to ProseBlockKind.IMAGE,
            classifyProseEdges("![图](https://example.com/a.png)\n\n[ref]: https://example.com"),
        )
        assertEquals(
            ProseBlockKind.PARAGRAPH to ProseBlockKind.PARAGRAPH,
            classifyProseEdges("普通段落，含 [引用][ref]\n\n[ref]: https://example.com"),
        )
    }

    @Test
    fun headingSpacing_followsPrimerScaleWithoutCrushingBodyBelow() {
        val para = prose("正文段落")
        val h2 = prose("## 二级标题")
        val h3 = prose("### 三级标题")
        val list = prose("- 项目一\n- 项目二")
        val code = ChatListItem.AssistantChunk("c1", "a1", ChatContentChunk.Code("kotlin", "val x = 1", isStreaming = false))

        val aboveH2 = computeChatItemTopSpacing(para, h2)
        val belowH2ToPara = computeChatItemTopSpacing(h2, para)
        val belowH2ToList = computeChatItemTopSpacing(h2, list)
        val h2ToH3 = computeChatItemTopSpacing(h2, h3)
        val aboveH3 = computeChatItemTopSpacing(code, h3)
        val belowH3ToCode = computeChatItemTopSpacing(h3, code)

        // Primer 1.5:1 heading rhythm: 15dp above all headings, 10dp below (equal to paragraph gap).
        assertEquals(15.dp, aboveH2)
        assertEquals(10.dp, belowH2ToPara)
        // Compensates for 4dp listItemTop so effective visual gap matches block gap (10dp).
        assertEquals(6.dp, belowH2ToList)
        // Consecutive headings stay compact at 1x block spacing instead of stacking 15dp.
        assertEquals(10.dp, h2ToH3)
        assertEquals(15.dp, aboveH3)
        assertEquals(12.dp, belowH3ToCode)
        assertTrue(aboveH2 > belowH2ToPara)
        assertTrue(aboveH3 > belowH3ToCode)
    }

    @Test
    fun dividerSpacing_isSymmetricAboveAndBelow() {
        val quote = prose("> 引用")
        val divider = prose("---")
        val h3 = prose("### 小节")
        val list = prose("- A")

        assertEquals(15.dp, computeChatItemTopSpacing(quote, divider))
        assertEquals(15.dp, computeChatItemTopSpacing(divider, h3))
        // Effective visual gap = 11dp + 4dp listItemTop = 15dp.
        assertEquals(11.dp, computeChatItemTopSpacing(divider, list))
    }

    @Test
    fun visualCardsAndTurnBoundaries_keepExpectedSpacing() {
        val para = prose("过渡段落")
        val code = ChatListItem.AssistantChunk("c1", "a1", ChatContentChunk.Code("kotlin", "fun f() {}", isStreaming = false))
        val widget1 = ChatListItem.AssistantChunk("w1", "a1", ChatContentChunk.Widget("<div/>", "W1", 140, isStreaming = false))
        val widget2 = ChatListItem.AssistantChunk("w2", "a1", ChatContentChunk.Widget("<div/>", "W2", 120, isStreaming = false))
        val footer = ChatListItem.AssistantFooter(
            key = "f1",
            messageId = "a1",
            message = ChatMessage(id = "a1", role = MessageRole.ASSISTANT),
            isLastAssistant = false,
            contextWindow = null,
            branchInfo = null,
        )
        val nextUser = ChatListItem.UserMessage(
            key = "u2",
            messageId = "u2",
            message = ChatMessage(id = "u2", role = MessageRole.USER),
            branchInfo = null,
        )
        val header = ChatListItem.AssistantHeader("h1", "a1", "model", "provider")
        val activity = ChatListItem.AssistantActivity(
            key = "act1",
            messageId = "a1",
            group = MessageSegment.ActivityGroup(id = "g1", items = emptyList(), isActive = false, durationMs = 1000L),
            isInterrupted = false,
        )

        assertEquals(0.dp, computeChatItemTopSpacing(null, nextUser))
        assertEquals(CHAT_MESSAGE_START_SPACING, computeChatItemTopSpacing(footer, nextUser))
        assertEquals(8.dp, computeChatItemTopSpacing(header, activity))
        assertEquals(12.dp, computeChatItemTopSpacing(para, code))
        assertEquals(12.dp, computeChatItemTopSpacing(code, para))
        assertEquals(12.dp, computeChatItemTopSpacing(widget1, widget2))
        assertEquals(2.dp, computeChatItemTopSpacing(para, footer))
        assertEquals(6.dp, computeChatItemTopSpacing(code, footer))

        val img1 = ChatListItem.AssistantChunk("i1", "a1", ChatContentChunk.Image("https://example.com/1.png", "图一"))
        val img2 = ChatListItem.AssistantChunk("i2", "a1", ChatContentChunk.Image("https://example.com/2.png", "图二"))
        val h2 = prose("## 小节")
        assertEquals(12.dp, computeChatItemTopSpacing(para, img1))
        assertEquals(12.dp, computeChatItemTopSpacing(img1, img2))
        assertEquals(12.dp, computeChatItemTopSpacing(img2, para))
        assertEquals(12.dp, computeChatItemTopSpacing(h2, img1))
        assertEquals(15.dp, computeChatItemTopSpacing(img2, h2))
        assertEquals(6.dp, computeChatItemTopSpacing(img2, footer))
    }

    private fun prose(markdown: String): ChatListItem.AssistantChunk {
        val (lead, trail) = classifyProseEdges(markdown)
        return ChatListItem.AssistantChunk(
            key = "p:${markdown.hashCode()}",
            messageId = "a1",
            chunk = ChatContentChunk.Prose(
                markdown = markdown,
                isStreaming = false,
            ),
            leadingKind = lead,
            trailingKind = trail,
        )
    }
}
