package app.rho.ui.components.markdown

import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes

/**
 * Coarse block classification shared by intra-chunk AST layout (`RhoMarkdownColumn`) and
 * inter-chunk chat timeline spacing (`ChatItemSpacing`) so GitHub Primer vertical rhythm has
 * a single source of truth.
 */
enum class MarkdownBlockKind {
    HEADING_MAJOR, // #, ##
    HEADING_MINOR, // ### .. ######
    DIVIDER,       // ---, ***, ___
    LIST,          // unordered / ordered list
    QUOTE,         // > blockquote
    TABLE,         // GFM pipe table
    IMAGE,         // standalone ![alt](url)
    PARAGRAPH,
}

// GitHub Primer (`github-markdown-css`) vertical spacing rhythm mapped to 15.sp mobile base:
// - `li + li` = 4.dp (0.25x, handled by MarkdownPadding.listItemTop and compensated here)
// - Standard blocks (`p`, `ul`, `ol`, `blockquote`, heading-below) = 10.dp (1x, Primer 16px)
// - Visual figures/cards (`code`, `latex`, `svg`, `widget`, `table`, `image`) = 12.dp (symmetric)
// - All headings `h1–h6` top & horizontal rules `hr` = 15.dp (1.5x, Primer 24px)
internal val MD_LIST_BUILT_IN_TOP_PADDING = 4.dp
internal val MD_BLOCK_VERTICAL_SPACING = 10.dp
internal val MD_CARD_VERTICAL_SPACING = 12.dp
internal val MD_HEADING_TOP_SPACING = 15.dp
internal val MD_DIVIDER_VERTICAL_SPACING = 15.dp

internal fun classifyMarkdownAstNodeKind(node: ASTNode): MarkdownBlockKind = when (node.type) {
    MarkdownElementTypes.ATX_1,
    MarkdownElementTypes.ATX_2,
    MarkdownElementTypes.SETEXT_1,
    MarkdownElementTypes.SETEXT_2,
    -> MarkdownBlockKind.HEADING_MAJOR

    MarkdownElementTypes.ATX_3,
    MarkdownElementTypes.ATX_4,
    MarkdownElementTypes.ATX_5,
    MarkdownElementTypes.ATX_6,
    -> MarkdownBlockKind.HEADING_MINOR

    MarkdownTokenTypes.HORIZONTAL_RULE -> MarkdownBlockKind.DIVIDER

    MarkdownElementTypes.UNORDERED_LIST,
    MarkdownElementTypes.ORDERED_LIST,
    -> MarkdownBlockKind.LIST

    MarkdownElementTypes.BLOCK_QUOTE -> MarkdownBlockKind.QUOTE

    GFMElementTypes.TABLE -> MarkdownBlockKind.TABLE

    MarkdownElementTypes.CODE_FENCE,
    MarkdownElementTypes.CODE_BLOCK,
    GFMElementTypes.BLOCK_MATH,
    -> MarkdownBlockKind.TABLE // treated as a visual card for symmetric 12.dp vertical rhythm

    MarkdownElementTypes.PARAGRAPH ->
        if (standaloneImageNode(node) != null) MarkdownBlockKind.IMAGE else MarkdownBlockKind.PARAGRAPH

    else -> MarkdownBlockKind.PARAGRAPH
}

/** Only images promoted from inside prose lack the block spacing supplied by the column. */
internal fun Modifier.promotedImageSpacing(image: ASTNode): Modifier {
    val parent = image.parent ?: return this
    if (parent.type != MarkdownElementTypes.PARAGRAPH || parent.children.size == 1) return this
    return padding(
        top = if (image.startOffset > parent.startOffset) MD_CARD_VERTICAL_SPACING else 0.dp,
        bottom = if (image.endOffset < parent.endOffset) MD_CARD_VERTICAL_SPACING else 0.dp,
    )
}

internal fun MarkdownBlockKind.isHeading(): Boolean =
    this == MarkdownBlockKind.HEADING_MAJOR || this == MarkdownBlockKind.HEADING_MINOR

internal fun MarkdownBlockKind.isVisualCard(): Boolean =
    this == MarkdownBlockKind.TABLE || this == MarkdownBlockKind.IMAGE

internal fun compensateForListTopPadding(
    desired: Dp,
    currentIsList: Boolean,
    listItemTop: Dp = MD_LIST_BUILT_IN_TOP_PADDING,
): Dp = if (currentIsList) (desired - listItemTop).coerceAtLeast(0.dp) else desired

/**
 * Computes semantic vertical spacing between two adjacent visible markdown blocks inside a
 * single prose container, compensating for the list renderer's built-in [listItemTop].
 */
internal fun computeProseBlockSpacing(
    prev: MarkdownBlockKind,
    current: MarkdownBlockKind,
    listItemTop: Dp = MD_LIST_BUILT_IN_TOP_PADDING,
): Dp {
    val currentIsList = current == MarkdownBlockKind.LIST
    if (current == MarkdownBlockKind.DIVIDER) {
        return MD_DIVIDER_VERTICAL_SPACING
    }
    if (prev == MarkdownBlockKind.DIVIDER) {
        return compensateForListTopPadding(MD_DIVIDER_VERTICAL_SPACING, currentIsList, listItemTop)
    }

    val prevIsHeading = prev.isHeading()
    val currentIsHeading = current.isHeading()
    if (currentIsHeading) {
        return if (prevIsHeading) MD_BLOCK_VERTICAL_SPACING else MD_HEADING_TOP_SPACING
    }
    if (prevIsHeading) {
        val desired = if (current.isVisualCard()) MD_CARD_VERTICAL_SPACING else MD_BLOCK_VERTICAL_SPACING
        return compensateForListTopPadding(desired, currentIsList, listItemTop)
    }
    if (current.isVisualCard() || prev.isVisualCard()) {
        return compensateForListTopPadding(MD_CARD_VERTICAL_SPACING, currentIsList, listItemTop)
    }
    return compensateForListTopPadding(MD_BLOCK_VERTICAL_SPACING, currentIsList, listItemTop)
}
