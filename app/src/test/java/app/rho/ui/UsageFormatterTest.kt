package app.rho.ui

import app.rho.core.model.ChatMessage
import app.rho.core.model.MessageRole
import app.rho.core.model.TokenUsage
import app.rho.ui.components.UsageFormatter
import app.rho.ui.components.buildSummaryText
import org.junit.Assert.assertEquals
import org.junit.Test

class UsageFormatterTest {

    @Test
    fun formatCompactCount_usesLowercaseKAndMUnits() {
        assertEquals("0", UsageFormatter.formatCompactCount(0))
        assertEquals("33", UsageFormatter.formatCompactCount(33))
        assertEquals("999", UsageFormatter.formatCompactCount(999))
        assertEquals("1k", UsageFormatter.formatCompactCount(1_000))
        assertEquals("1.2k", UsageFormatter.formatCompactCount(1_234))
        assertEquals("12.5k", UsageFormatter.formatCompactCount(12_500))
        assertEquals("1m", UsageFormatter.formatCompactCount(999_950))
        assertEquals("1m", UsageFormatter.formatCompactCount(1_000_000))
        assertEquals("1.2m", UsageFormatter.formatCompactCount(1_234_567))
    }

    @Test
    fun formatContextWindow_handlesDecimalAndBinaryAlignedWindows() {
        assertEquals("1M", UsageFormatter.formatContextWindow(1_000_000))
        assertEquals("1M", UsageFormatter.formatContextWindow(1_047_576))
        assertEquals("1M", UsageFormatter.formatContextWindow(1_048_576))
        assertEquals("2M", UsageFormatter.formatContextWindow(2_000_000))
        assertEquals("128k", UsageFormatter.formatContextWindow(128_000))
        assertEquals("128k", UsageFormatter.formatContextWindow(131_072))
        assertEquals("200k", UsageFormatter.formatContextWindow(200_000))
    }

    @Test
    fun buildFooterLabel_showsContextOnlyOnLastAssistantAndSingleTokensUnit() {
        val msg = ChatMessage(
            role = MessageRole.ASSISTANT,
            usage = TokenUsage(inputTokens = 33, outputTokens = 61, totalTokens = 94),
            durationMs = 1500L,
        )
        assertEquals(
            "↑33 ↓61 tokens · 1.5s",
            UsageFormatter.buildFooterLabel(msg, isLastAssistant = false, contextWindow = 1_000_000),
        )
        assertEquals(
            "<1%/1M · ↑33 ↓61 tokens · 1.5s",
            UsageFormatter.buildFooterLabel(msg, isLastAssistant = true, contextWindow = 1_000_000),
        )

        val largeMsg = ChatMessage(
            role = MessageRole.ASSISTANT,
            usage = TokenUsage(inputTokens = 120_000, outputTokens = 2_400, totalTokens = 122_400),
            durationMs = 3200L,
        )
        assertEquals(
            "12%/1M · ↑120k ↓2.4k tokens · 3.2s",
            UsageFormatter.buildFooterLabel(largeMsg, isLastAssistant = true, contextWindow = 1_000_000),
        )
    }

    @Test
    fun buildFooterLabel_andActivitySummary_showStoppedWhenInterrupted() {
        val interruptedWithUsage = ChatMessage(
            role = MessageRole.ASSISTANT,
            usage = TokenUsage(inputTokens = 100, outputTokens = 20, totalTokens = 120),
            durationMs = 2400L,
            isInterrupted = true,
        )
        assertEquals(
            "已停止 · ↑100 ↓20 tokens · 2.4s",
            UsageFormatter.buildFooterLabel(interruptedWithUsage, isLastAssistant = false, contextWindow = 128_000),
        )

        val interruptedEmpty = ChatMessage(
            role = MessageRole.ASSISTANT,
            isInterrupted = true,
        )
        assertEquals(
            "已停止",
            UsageFormatter.buildFooterLabel(interruptedEmpty, isLastAssistant = false, contextWindow = 128_000),
        )

        assertEquals(
            "思考了 2.4 秒（已停止）",
            buildSummaryText(hasThinking = true, thinkingMs = 2400L, toolCount = 0, isInterrupted = true),
        )
        assertEquals(
            "工作了 12 秒 · 1 个工具（已停止）",
            buildSummaryText(hasThinking = false, thinkingMs = 0L, toolCount = 1, groupDurationMs = 12_000L, cancelledToolCount = 1),
        )
        assertEquals(
            "工作了 15 秒 · 2 个工具（1 个失败）",
            buildSummaryText(hasThinking = false, thinkingMs = 0L, toolCount = 2, groupDurationMs = 15_000L, errorToolCount = 1, cancelledToolCount = 1),
        )
    }
}
