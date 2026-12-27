package app.rho.ui.components

import app.rho.core.model.ChatMessage
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.roundToInt

object UsageFormatter {
    private val exactFormat: NumberFormat = NumberFormat.getIntegerInstance(Locale.US)
    private val commonBinaryK = setOf(4, 8, 16, 32, 64, 128, 256, 512)

    fun formatExact(value: Int): String = exactFormat.format(value)

    /**
     * Compact token count with lowercase units (`k`, `m`):
     * - `< 1,000` -> `950`
     * - `1,000 .. 999,949` -> `1k`, `1.2k`, `12.5k`, `200k`
     * - `>= 999,950` -> `1m`, `1.2m`
     */
    fun formatCompactCount(value: Int): String {
        if (value < 0) return value.toString()
        if (value < 1_000) return value.toString()
        if (value < 1_000_000) {
            val k = value / 1_000.0
            val rounded = (k * 10.0).roundToInt() / 10.0
            if (rounded >= 1_000.0) return "1m"
            return "${formatTrimmedDecimal(rounded)}k"
        }
        val m = value / 1_000_000.0
        val rounded = (m * 10.0).roundToInt() / 10.0
        return "${formatTrimmedDecimal(rounded)}m"
    }

    /**
     * Context window label (e.g. `1M`, `200k`, `128k`, `8k`).
     * Recognizes binary-aligned windows like `1,048,576` / `1,047,576` -> `1M` and `131,072` -> `128k`.
     */
    fun formatContextWindow(window: Int): String {
        if (window <= 0) return ""
        return when {
            window in 1_000_000..1_050_000 -> "1M"
            window >= 1_000_000 -> {
                val m = window / 1_000_000.0
                val rounded = (m * 10.0).roundToInt() / 10.0
                "${formatTrimmedDecimal(rounded)}M"
            }
            window >= 1_000 -> {
                val k = if (window % 1024 == 0 && window / 1024 in commonBinaryK) {
                    window / 1024.0
                } else {
                    window / 1_000.0
                }
                val rounded = (k * 10.0).roundToInt() / 10.0
                if (rounded >= 1_000.0) "1M" else "${formatTrimmedDecimal(rounded)}k"
            }
            else -> window.toString()
        }
    }

    fun formatContextPercent(usedTokens: Int, contextWindow: Int): String {
        if (contextWindow <= 0) return ""
        if (usedTokens <= 0) return "0%"
        val pct = usedTokens * 100.0 / contextWindow
        return if (pct < 1.0) "<1%" else "${pct.roundToInt()}%"
    }

    fun buildFooterLabel(
        message: ChatMessage,
        isLastAssistant: Boolean,
        contextWindow: Int?,
    ): String {
        val parts = ArrayList<String>()
        if (message.isInterrupted) {
            parts.add("已停止")
        }
        val usage = message.usage
        val latest = usage?.latestRequest
        if (isLastAssistant && contextWindow != null && contextWindow > 0) {
            val occupied = latest?.effectiveTotalTokens
            if (occupied != null) {
                parts.add("${formatContextPercent(occupied, contextWindow)}/${formatContextWindow(contextWindow)}")
            }
        }
        if (latest != null) {
            if (latest.inputTokens != null || latest.outputTokens != null) {
                val inText = formatCompactCount(latest.inputTokens ?: 0)
                val outText = formatCompactCount(latest.outputTokens ?: 0)
                parts.add("↑$inText ↓$outText tokens")
            } else if (latest.totalTokens != null) {
                parts.add("${formatCompactCount(latest.totalTokens)} tokens")
            }
        }
        message.durationMs?.takeIf { it > 0 }?.let { ms ->
            parts.add("${String.format(Locale.US, "%.1f", ms / 1000.0)}s")
        }
        return parts.joinToString(" · ")
    }

    fun extraDetailLabel(key: String): String = when (key) {
        "audio_tokens" -> "音频 tokens"
        "accepted_prediction_tokens" -> "采纳预测"
        "rejected_prediction_tokens" -> "拒绝预测"
        "cache_creation_input_tokens", "cached_write_tokens" -> "缓存写入"
        "cache_read_input_tokens", "cached_read_tokens" -> "缓存读取"
        "reasoning_tokens" -> "思考 tokens"
        "cached_tokens" -> "缓存命中"
        "text_tokens" -> "文本 tokens"
        "image_tokens" -> "图片 tokens"
        else -> key
    }

    private fun formatTrimmedDecimal(value: Double): String {
        val asLong = value.toLong()
        return if (value == asLong.toDouble()) {
            asLong.toString()
        } else {
            String.format(Locale.US, "%.1f", value)
        }
    }
}
