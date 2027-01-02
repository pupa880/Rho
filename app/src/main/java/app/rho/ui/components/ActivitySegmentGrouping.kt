package app.rho.ui.components

import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.rho.core.model.ContentBlock
import app.rho.ui.components.activity.buildActiveSummaryText as buildActiveSummaryInternal
import app.rho.ui.components.activity.buildSummaryText as buildSummaryInternal

@Immutable
sealed interface MessageSegment {
    @Immutable
    data class ActivityGroup(
        val id: String,
        val items: List<ContentBlock>,
        val isActive: Boolean,
        val durationMs: Long? = null,
    ) : MessageSegment

    @Immutable
    data class Text(val block: ContentBlock.TextBlock) : MessageSegment
}

@Immutable
data class LiveSummarySpec(
    val timerKey: String,
    val reportedDurationMs: Long,
    val isCurrentlyThinking: Boolean,
    val runningToolCount: Int,
)

@Immutable
data class StickyThinkingHeader(
    val groupId: String,
    val summaryText: String,
    val isThinking: Boolean,
    val onCollapse: () -> Unit,
    val liveSpec: LiveSummarySpec? = null,
    val hasThinking: Boolean = true,
    val hasError: Boolean = false,
)

private fun buildActivityGroupSegment(
    items: List<ContentBlock>,
    isActive: Boolean,
    groupDurations: Map<String, Long>,
): MessageSegment.ActivityGroup? {
    val cleanItems = items.filterNot { it is ContentBlock.TextBlock && it.text.isBlank() }
    val primaryId = cleanItems.firstNotNullOfOrNull { block ->
        when (block) {
            is ContentBlock.ThinkingBlock -> block.id
            is ContentBlock.ToolCallBlock -> block.id
            is ContentBlock.TextBlock,
            is ContentBlock.QuoteBlock,
            -> null
        }
    } ?: return null

    val durationKeys = LinkedHashSet<String>()
    durationKeys.add(primaryId)
    var inNonTextRun = false
    for (item in cleanItems) {
        if (item is ContentBlock.TextBlock) {
            inNonTextRun = false
        } else if (item is ContentBlock.ThinkingBlock || item is ContentBlock.ToolCallBlock) {
            if (!inNonTextRun) {
                durationKeys.add(
                    when (item) {
                        is ContentBlock.ThinkingBlock -> item.id
                        is ContentBlock.ToolCallBlock -> item.id
                    }
                )
                inNonTextRun = true
            }
        }
    }
    val combinedDurationMs = durationKeys.sumOf { groupDurations[it] ?: 0L }.takeIf { it > 0L }

    return MessageSegment.ActivityGroup(
        id = primaryId,
        items = cleanItems,
        isActive = isActive,
        durationMs = combinedDurationMs,
    )
}

/**
 * Groups ordered assistant content blocks for display:
 * - Intermediate text emitted between thinking/tool rounds acts as a live progress report while
 *   streaming: any prior process steps stay collapsed in a single summary bar above the latest
 *   progress text, and newly active thinking/tool calls stream in their own group underneath it.
 * - As soon as newer non-blank text arrives (or once streaming finishes without trailing text),
 *   everything before that text collapses into one unified [MessageSegment.ActivityGroup] above
 *   the trailing reply.
 */
fun groupContentBlocks(
    blocks: List<ContentBlock>,
    isMessageStreaming: Boolean,
    groupDurations: Map<String, Long> = emptyMap(),
): List<MessageSegment> {
    if (blocks.isEmpty()) return emptyList()
    val lastActivityIndex = blocks.indexOfLast {
        it is ContentBlock.ThinkingBlock || it is ContentBlock.ToolCallBlock
    }
    if (lastActivityIndex < 0) {
        return blocks.mapNotNull { block ->
            (block as? ContentBlock.TextBlock)?.takeIf { it.text.isNotBlank() }?.let { MessageSegment.Text(it) }
        }
    }

    val lastNonBlankTextIndex = blocks.indexOfLast {
        it is ContentBlock.TextBlock && it.text.isNotBlank()
    }
    val hasTrailingTextAfterActivity = lastNonBlankTextIndex > lastActivityIndex

    if (isMessageStreaming && !hasTrailingTextAfterActivity && lastNonBlankTextIndex >= 0) {
        val result = ArrayList<MessageSegment>(3)
        buildActivityGroupSegment(
            items = blocks.subList(0, lastNonBlankTextIndex).toList(),
            isActive = false,
            groupDurations = groupDurations,
        )?.let { result.add(it) }

        result.add(MessageSegment.Text(blocks[lastNonBlankTextIndex] as ContentBlock.TextBlock))

        buildActivityGroupSegment(
            items = blocks.subList(lastNonBlankTextIndex + 1, lastActivityIndex + 1).toList(),
            isActive = true,
            groupDurations = groupDurations,
        )?.let { result.add(it) }
        return result
    }

    val result = ArrayList<MessageSegment>()
    buildActivityGroupSegment(
        items = blocks.subList(0, lastActivityIndex + 1).toList(),
        isActive = isMessageStreaming && !hasTrailingTextAfterActivity,
        groupDurations = groupDurations,
    )?.let { result.add(it) }

    for (idx in (lastActivityIndex + 1) until blocks.size) {
        val block = blocks[idx]
        if (block is ContentBlock.TextBlock && block.text.isNotBlank()) {
            result.add(MessageSegment.Text(block))
        }
    }
    return result
}

internal fun buildActiveSummaryText(
    isCurrentlyThinking: Boolean,
    runningToolCount: Int,
    elapsedMs: Long,
): String = buildActiveSummaryInternal(isCurrentlyThinking, runningToolCount, elapsedMs)

internal fun buildSummaryText(
    hasThinking: Boolean,
    thinkingMs: Long,
    toolCount: Int,
    groupDurationMs: Long? = null,
    errorToolCount: Int = 0,
    cancelledToolCount: Int = 0,
    isInterrupted: Boolean = false,
): String = buildSummaryInternal(
    hasThinking = hasThinking,
    thinkingMs = thinkingMs,
    toolCount = toolCount,
    groupDurationMs = groupDurationMs,
    errorToolCount = errorToolCount,
    cancelledToolCount = cancelledToolCount,
    isInterrupted = isInterrupted,
)

/**
 * Computes the fixed vertical height of the live thinking/tool preview slot so switching between
 * 1–3 lines of thinking and 1–N concurrent tool rows never alters card height during streaming.
 */
internal fun computeLivePreviewSlotHeightDp(
    bodyLargeLineHeightDp: Dp,
): Dp {
    val threeThinkingLines = bodyLargeLineHeightDp * 3
    // Two ToolCallCompactRow items: each has 4.dp vertical padding on top & bottom plus 1 bodyLarge
    // line, separated by 4.dp spacing (2 * (line + 8.dp) + 4.dp = 2 * line + 20.dp).
    val twoToolRows = bodyLargeLineHeightDp * 2 + 20.dp
    return maxOf(threeThinkingLines, twoToolRows)
}

private const val MAX_THINKING_PREVIEW_TAIL_CHARS = 180

/**
 * Extracts at most the last 3 non-blank lines by scanning backwards in O(tail), trimming overly
 * long single-paragraph lines to their trailing window so streaming thinking always shows live text.
 */
internal fun extractTailThinkingPreview(text: String): String {
    if (text.isEmpty()) return ""
    val lines = ArrayList<String>(3)
    var end = text.length
    while (end > 0 && lines.size < 3) {
        var nl = end - 1
        while (nl >= 0 && text[nl] != '\n') {
            nl--
        }
        val lineStart = nl + 1
        var trimmedStart = lineStart
        var trimmedEnd = end
        while (trimmedStart < trimmedEnd && text[trimmedStart].isWhitespace()) trimmedStart++
        while (trimmedEnd > trimmedStart && text[trimmedEnd - 1].isWhitespace()) trimmedEnd--
        if (trimmedEnd > trimmedStart) {
            val len = trimmedEnd - trimmedStart
            val line = if (len > MAX_THINKING_PREVIEW_TAIL_CHARS) {
                "…" + text.substring(trimmedEnd - MAX_THINKING_PREVIEW_TAIL_CHARS, trimmedEnd).trimStart()
            } else {
                text.substring(trimmedStart, trimmedEnd)
            }
            lines.add(line)
        }
        end = nl
    }
    if (lines.isEmpty()) return ""
    lines.reverse()
    return lines.joinToString("\n")
}
