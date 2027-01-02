package app.rho.ui

import app.rho.core.model.ChatMessage
import app.rho.core.model.MessageRole
import app.rho.core.model.TokenUsage
import app.rho.ui.components.UsageFormatter
import app.rho.ui.components.activity.buildSummaryText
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

    @Test
    fun mergeAndFooterLabel_usesLastRequestForFooterAndContextWhilePreservingCumulativeTotals() {
        val round1 = TokenUsage(
            inputTokens = 85_000,
            outputTokens = 1_200,
            reasoningTokens = 900,
            totalTokens = 86_200,
            cachedInputTokens = 80_000,
            extraDetails = mapOf("cached_read_tokens" to 80_000, "cached_write_tokens" to 4_000),
        )
        val round2 = TokenUsage(
            inputTokens = 100_000,
            outputTokens = 2_200,
            reasoningTokens = 1_700,
            totalTokens = 102_200,
            cachedInputTokens = 94_000,
            extraDetails = mapOf("cached_read_tokens" to 94_000, "cached_write_tokens" to 5_000),
        )
        val round3 = TokenUsage(
            inputTokens = 113_000,
            outputTokens = 10_000,
            reasoningTokens = 6_600,
            totalTokens = 123_000,
            cachedInputTokens = 109_000,
            extraDetails = mapOf("cached_read_tokens" to 109_000, "cached_write_tokens" to 3_000),
        )

        val single = TokenUsage.merge(null, round1)
        assertEquals(1, single.requestCount)
        assertEquals(false, single.isMultiRequest)
        assertEquals(null, single.lastRequest)

        val merged = TokenUsage.merge(TokenUsage.merge(single, round2), round3)
        assertEquals(3, merged.requestCount)
        assertEquals(true, merged.isMultiRequest)
        // Cumulative totals preserved for billing / ledger / details cumulative section
        assertEquals(298_000, merged.inputTokens)
        assertEquals(13_400, merged.outputTokens)
        assertEquals(9_200, merged.reasoningTokens)
        assertEquals(311_400, merged.effectiveTotalTokens)
        assertEquals(283_000, merged.cachedInputTokens)
        assertEquals(283_000, merged.extraDetails["cached_read_tokens"])
        assertEquals(12_000, merged.extraDetails["cached_write_tokens"])

        // Last request snapshot drives footer & context occupancy
        assertEquals(113_000, merged.latestRequest.inputTokens)
        assertEquals(10_000, merged.latestRequest.outputTokens)
        assertEquals(123_000, merged.latestRequest.effectiveTotalTokens)

        val msg = ChatMessage(
            role = MessageRole.ASSISTANT,
            usage = merged,
            durationMs = 168_400L,
        )
        assertEquals(
            "12%/1M · ↑113k ↓10k tokens · 168.4s",
            UsageFormatter.buildFooterLabel(msg, isLastAssistant = true, contextWindow = 1_048_000),
        )
        assertEquals(
            "↑113k ↓10k tokens · 168.4s",
            UsageFormatter.buildFooterLabel(msg, isLastAssistant = false, contextWindow = 1_048_000),
        )
    }

    @Test
    fun extraDetailLabel_mapsKimiCachedKeys() {
        assertEquals("缓存写入", UsageFormatter.extraDetailLabel("cached_write_tokens"))
        assertEquals("缓存读取", UsageFormatter.extraDetailLabel("cached_read_tokens"))
    }
}
