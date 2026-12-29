package app.rho.ui.screens.chat

import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Coarse block classification for the top and bottom edges of a [ChatListItem.AssistantProse] chunk,
 * precomputed off the main thread in [buildChatListItems] so scrolling performs zero string parsing.
 */
@Immutable
internal enum class ProseBlockKind {
    HEADING_MAJOR, // #, ##
    HEADING_MINOR, // ### .. ######
    DIVIDER,       // ---, ***, ___
    LIST,          // unordered / ordered list
    QUOTE,         // > blockquote
    TABLE,         // GFM pipe table
    IMAGE,         // standalone ![alt](url)
    PARAGRAPH,
}

private val PROSE_HR_RE = Regex("""^([-*_])(\s*\1){2,}$""")
private val PROSE_HEADING_MAJOR_RE = Regex("""^#{1,2}\s+.+$""")
private val PROSE_HEADING_MINOR_RE = Regex("""^#{3,6}\s+.+$""")
private val PROSE_LIST_LINE_RE = Regex("""^\s*([-*+]\s+|\d+[.)]\s+)""")
private val PROSE_TABLE_SEP_RE = Regex("""^\|?\s*:?-{1,}:?\s*(\|\s*:?-{1,}:?\s*)*\|?$""")
private val PROSE_IMAGE_LINE_RE = Regex("""^!\[[^\]]*\](\([^)]*\)|\[[^\]]*\])$""")
private val PROSE_REF_DEF_RE = Regex("""^\s{0,3}\[[^\]\r\n]+\]:\s+\S+.*$""")

// GitHub Primer (`github-markdown-css`) vertical spacing rhythm mapped to 15.sp mobile base:
// - `li + li` = 4.dp (0.25x, handled by MarkdownPadding.listItemTop and compensated here)
// - Standard blocks (`p`, `ul`, `ol`, `blockquote`, heading-below) = 10.dp (1x, Primer 16px)
// - Visual figures/cards (`code`, `latex`, `svg`, `widget`, `table`, `image`) = 12.dp (symmetric)
// - All headings `h1–h6` top & horizontal rules `hr` = 15.dp (1.5x, Primer 24px)
private val LIST_BUILT_IN_TOP_PADDING = 4.dp
private val BLOCK_VERTICAL_SPACING = 10.dp
private val CARD_VERTICAL_SPACING = 12.dp
private val HEADING_TOP_SPACING = 15.dp
private val DIVIDER_VERTICAL_SPACING = 15.dp
private val HEADER_CHILD_SPACING = 8.dp
// AssistantFooterRow already carries ~7dp transparent touch-target padding above its 16dp icons
// and labelSmall text, and prose chunks carry ~4.5dp bottom lineHeight headroom under Trim.None.
private val FOOTER_AFTER_PROSE_SPACING = 2.dp
private val FOOTER_AFTER_CARD_SPACING = 6.dp
private val FOOTER_STATUS_TOP_SPACING = 8.dp

internal fun classifyProseEdges(markdown: String): Pair<ProseBlockKind, ProseBlockKind> {
    val lines = markdown.replace("\r\n", "\n").split('\n')
    var firstIdx = 0
    while (firstIdx < lines.size && lines[firstIdx].isBlank()) firstIdx++
    var lastIdx = lines.lastIndex
    while (lastIdx >= firstIdx && (lines[lastIdx].isBlank() || PROSE_REF_DEF_RE.matches(lines[lastIdx]))) {
        lastIdx--
    }
    if (firstIdx > lastIdx) return ProseBlockKind.PARAGRAPH to ProseBlockKind.PARAGRAPH

    val firstLine = lines[firstIdx]
    val lastLine = lines[lastIdx]
    val nextLine = lines.getOrNull(firstIdx + 1)

    val isTableAtStart = nextLine != null &&
        firstLine.contains('|') &&
        PROSE_TABLE_SEP_RE.matches(nextLine.trim())
    val leading = if (isTableAtStart) {
        ProseBlockKind.TABLE
    } else {
        classifySingleProseLine(firstLine)
    }

    val trailing = if (firstIdx == lastIdx) {
        leading
    } else if (isTableAtStart && lastLine.trim().contains('|')) {
        ProseBlockKind.TABLE
    } else {
        classifySingleProseLine(lastLine)
    }
    return leading to trailing
}

private fun classifySingleProseLine(rawLine: String): ProseBlockKind {
    val trimmed = rawLine.trim()
    return when {
        PROSE_HR_RE.matches(trimmed) -> ProseBlockKind.DIVIDER
        PROSE_HEADING_MAJOR_RE.matches(trimmed) -> ProseBlockKind.HEADING_MAJOR
        PROSE_HEADING_MINOR_RE.matches(trimmed) -> ProseBlockKind.HEADING_MINOR
        PROSE_IMAGE_LINE_RE.matches(trimmed) -> ProseBlockKind.IMAGE
        trimmed.startsWith(">") -> ProseBlockKind.QUOTE
        PROSE_LIST_LINE_RE.containsMatchIn(rawLine) -> ProseBlockKind.LIST
        else -> ProseBlockKind.PARAGRAPH
    }
}

/**
 * Computes semantic vertical spacing above [current] given the immediately preceding [prev] item.
 * Keeps turn boundaries (`18.dp`), creates clear "loose above / tight below" hierarchy around
 * headings, gives visual cards breathing room, makes horizontal rules symmetric, and compensates
 * for the list renderer's built-in `listItemTop` (`4.dp`).
 */
internal fun computeChatItemTopSpacing(
    prev: ChatListItem?,
    current: ChatListItem,
): Dp {
    if (prev == null) return 0.dp
    if (current.isMessageStart) return CHAT_MESSAGE_START_SPACING

    if (prev is ChatListItem.AgentImBubbleChunk &&
        current is ChatListItem.AgentImBubbleChunk &&
        prev.bubbleGroupKey == current.bubbleGroupKey
    ) {
        return 0.dp
    }
    if (current is ChatListItem.AgentImActivity ||
        current is ChatListItem.AgentImBubbleChunk ||
        current is ChatListItem.AgentImFooter
    ) {
        return 4.dp
    }

    val currentLeading = (current as? ChatListItem.AssistantProse)?.leadingKind
    val prevTrailing = (prev as? ChatListItem.AssistantProse)?.trailingKind
    val currentIsList = currentLeading == ProseBlockKind.LIST

    if (prev is ChatListItem.AssistantHeader) {
        return compensateForList(HEADER_CHILD_SPACING, currentIsList)
    }
    if (prev is ChatListItem.AssistantActivity) {
        val desired = if (currentLeading == ProseBlockKind.HEADING_MAJOR) 12.dp else HEADER_CHILD_SPACING
        return compensateForList(desired, currentIsList)
    }

    if (current is ChatListItem.AssistantFooter) {
        return if (prev is ChatListItem.AssistantProse && !prev.isTrailingVisualCard()) {
            FOOTER_AFTER_PROSE_SPACING
        } else {
            FOOTER_AFTER_CARD_SPACING
        }
    }
    if (current is ChatListItem.AssistantError ||
        current is ChatListItem.AssistantResumeHint ||
        current is ChatListItem.AssistantStatus
    ) {
        return FOOTER_STATUS_TOP_SPACING
    }

    if (currentLeading == ProseBlockKind.DIVIDER) {
        return DIVIDER_VERTICAL_SPACING
    }
    if (prevTrailing == ProseBlockKind.DIVIDER) {
        return compensateForList(DIVIDER_VERTICAL_SPACING, currentIsList)
    }

    val prevEndedWithHeading = prevTrailing == ProseBlockKind.HEADING_MAJOR ||
        prevTrailing == ProseBlockKind.HEADING_MINOR
    val currentIsHeading = currentLeading == ProseBlockKind.HEADING_MAJOR ||
        currentLeading == ProseBlockKind.HEADING_MINOR

    if (currentIsHeading) {
        return if (prevEndedWithHeading) BLOCK_VERTICAL_SPACING else HEADING_TOP_SPACING
    }

    if (prevEndedWithHeading) {
        val desired = if (current.isLeadingVisualCard()) CARD_VERTICAL_SPACING else BLOCK_VERTICAL_SPACING
        return compensateForList(desired, currentIsList)
    }

    if (current.isLeadingVisualCard() || prev.isTrailingVisualCard()) {
        return compensateForList(CARD_VERTICAL_SPACING, currentIsList)
    }

    return compensateForList(BLOCK_VERTICAL_SPACING, currentIsList)
}

private fun compensateForList(desired: Dp, currentIsList: Boolean): Dp =
    if (currentIsList) (desired - LIST_BUILT_IN_TOP_PADDING).coerceAtLeast(0.dp) else desired

private fun ChatListItem.isLeadingVisualCard(): Boolean = when (this) {
    is ChatListItem.AssistantCode,
    is ChatListItem.AssistantLatex,
    is ChatListItem.AssistantSvg,
    is ChatListItem.AssistantWidget,
    -> true

    is ChatListItem.AssistantProse ->
        leadingKind == ProseBlockKind.TABLE || leadingKind == ProseBlockKind.IMAGE

    else -> false
}

private fun ChatListItem.isTrailingVisualCard(): Boolean = when (this) {
    is ChatListItem.AssistantCode,
    is ChatListItem.AssistantLatex,
    is ChatListItem.AssistantSvg,
    is ChatListItem.AssistantWidget,
    -> true

    is ChatListItem.AssistantProse ->
        trailingKind == ProseBlockKind.TABLE || trailingKind == ProseBlockKind.IMAGE

    else -> false
}
