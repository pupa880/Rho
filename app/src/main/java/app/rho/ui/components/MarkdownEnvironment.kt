package app.rho.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.rho.ui.components.markdown.CodeBlockCard
import app.rho.ui.components.markdown.InlineCodePillPainter
import app.rho.ui.components.markdown.LatexBlockCard
import app.rho.ui.components.markdown.LocalWorkspaceRoot
import app.rho.ui.components.markdown.MATH_FENCE_LANGUAGE
import app.rho.ui.components.markdown.MarkdownImageCard
import app.rho.ui.components.markdown.MarkdownTableCard
import app.rho.ui.components.markdown.MarkdownTableStyle
import app.rho.ui.components.markdown.RhoMarkdownParagraph
import app.rho.ui.components.markdown.SafeMarkdownImageTransformer
import app.rho.ui.components.markdown.SvgCodeBlockCard
import app.rho.ui.components.markdown.extractMarkdownImageTarget
import app.rho.ui.components.markdown.inlineKey
import app.rho.ui.components.markdown.parseTableSeparator as parseTableSeparatorImpl
import app.rho.ui.components.markdown.promotedImageSpacing
import app.rho.ui.components.markdown.splitTableRow as splitTableRowImpl
import app.rho.ui.theme.RhoThemeTokens
import com.mikepenz.markdown.compose.LocalImageTransformer
import com.mikepenz.markdown.compose.LocalMarkdownAnimations
import com.mikepenz.markdown.compose.LocalMarkdownAnnotator
import com.mikepenz.markdown.compose.LocalMarkdownColors
import com.mikepenz.markdown.compose.LocalMarkdownComponents
import com.mikepenz.markdown.compose.LocalMarkdownDimens
import com.mikepenz.markdown.compose.LocalMarkdownExtendedSpans
import com.mikepenz.markdown.compose.LocalMarkdownPadding
import com.mikepenz.markdown.compose.LocalMarkdownTypography
import com.mikepenz.markdown.compose.LocalReferenceLinkHandler
import com.mikepenz.markdown.compose.components.MarkdownComponentModel
import com.mikepenz.markdown.compose.components.markdownComponents
import com.mikepenz.markdown.compose.elements.MarkdownCodeBlock
import com.mikepenz.markdown.compose.elements.MarkdownCodeFence
import com.mikepenz.markdown.compose.elements.MarkdownHeader
import com.mikepenz.markdown.compose.extendedspans.ExtendedSpans
import com.mikepenz.markdown.m3.markdownColor
import com.mikepenz.markdown.m3.markdownTypography
import com.mikepenz.markdown.model.DefaultMarkdownAnimation
import com.mikepenz.markdown.model.DefaultMarkdownExtendedSpans
import com.mikepenz.markdown.model.ReferenceLinkHandlerImpl
import com.mikepenz.markdown.model.markdownAnnotator
import com.mikepenz.markdown.model.markdownDimens
import com.mikepenz.markdown.model.markdownPadding
import com.mikepenz.markdown.utils.MARKDOWN_TAG_IMAGE_URL
import java.io.File
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode

private val SHARED_EXTENDED_SPANS = DefaultMarkdownExtendedSpans {
    remember {
        ExtendedSpans(
            InlineCodePillPainter(
                cornerRadius = 5.sp,
                horizontalPadding = 3.sp,
                minHorizontalGap = 3.sp,
                minVerticalGap = 1.5.sp,
            ),
        )
    }
}

private const val INLINE_DELIMITER_SKIP = "*_~[]"
private const val NO_GAP_BEFORE_CODE_CHARS = "（(「『《【“‘\"'[{、，。：；！？-—/"
private const val NO_GAP_AFTER_CODE_CHARS = "（）()「」『』《》【】“”‘’\"']}、，。：；！？.,:;!?-—/"

internal fun extractCodeSpanText(content: String, node: ASTNode): String {
    val children = node.children
    if (children.size < 2) {
        return content.substring(
            node.startOffset.coerceIn(0, content.length),
            node.endOffset.coerceIn(0, content.length),
        )
    }
    val innerStart = children.first().endOffset.coerceIn(0, content.length)
    val innerEnd = children.last().startOffset.coerceIn(innerStart, content.length)
    var raw = content.substring(innerStart, innerEnd)
        .replace("\r\n", " ")
        .replace('\n', ' ')
        .replace('\r', ' ')
    // CommonMark §6.1: strip one symmetric leading & trailing space when non-blank.
    if (raw.length >= 2 && raw.startsWith(' ') && raw.endsWith(' ') && raw.any { it != ' ' }) {
        raw = raw.substring(1, raw.length - 1)
    }
    return raw
}

private fun findPrevVisibleChar(content: String, offset: Int): Char? {
    var i = offset - 1
    while (i >= 0 && content[i] in INLINE_DELIMITER_SKIP) i--
    return if (i >= 0) content[i] else null
}

private fun findNextVisibleChar(content: String, offset: Int): Char? {
    var i = offset
    while (i < content.length && content[i] in INLINE_DELIMITER_SKIP) i++
    return if (i < content.length) content[i] else null
}

internal fun createRhoMarkdownAnnotator(codeSpanStyle: SpanStyle) = markdownAnnotator(
    annotate = { content, child ->
        if (child.type == MarkdownElementTypes.IMAGE) {
            extractMarkdownImageTarget(content, child)?.let { target ->
                val key = target.inlineKey()
                appendInlineContent("${MARKDOWN_TAG_IMAGE_URL}_$key", key)
            }
            true
        } else if (child.type != MarkdownElementTypes.CODE_SPAN) {
            false
        } else {
            val codeText = extractCodeSpanText(content, child)
            if (length > 0) {
                val prev = findPrevVisibleChar(content, child.startOffset)
                if (prev != null && !prev.isWhitespace() && prev !in NO_GAP_BEFORE_CODE_CHARS) {
                    append(' ')
                }
            }
            pushStyle(codeSpanStyle)
            append(codeText)
            pop()
            val next = findNextVisibleChar(content, child.endOffset)
            if (next != null && !next.isWhitespace() && next !in NO_GAP_AFTER_CODE_CHARS) {
                append(' ')
            }
            true
        }
    },
)

private val NO_OP_MARKDOWN_ANIMATIONS = DefaultMarkdownAnimation { this }
private val EMPTY_REFERENCE_LINK_HANDLER = ReferenceLinkHandlerImpl()
internal val LocalMarkdownChunkStreaming = compositionLocalOf { false }

/**
 * Preserves full `lineHeight` on first and last lines so separate adjacent Markdown text blocks
 * (such as tight list items, nested sublists, or multi-paragraph list items) never collapse to
 * a tighter vertical pitch than wrapped lines inside a single block.
 */
private val MARKDOWN_LINE_HEIGHT_STYLE = LineHeightStyle(
    alignment = LineHeightStyle.Alignment.Center,
    trim = LineHeightStyle.Trim.None,
)

/**
 * Provides all shared Markdown theme, padding, annotator, extended-span, animation, and custom
 * component slots ONCE above the chat LazyColumn so individual prose chunks bypass per-item
 * CompositionLocalProvider / MarkdownTypography / MarkdownComponents allocation overhead.
 */
@Composable
fun ProvideRhoMarkdownEnvironment(
    textColor: Color = MaterialTheme.colorScheme.onSurface,
    workspaceRoot: File? = null,
    onPreviewHtml: ((html: String, title: String) -> Unit)? = null,
    onOpenHtmlCode: ((html: String, title: String) -> Unit)? = null,
    onOpenCodeViewer: ((code: String, language: String) -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val rhoColors = RhoThemeTokens.colors
    val appTypography = MaterialTheme.typography
    val codeBg = colorScheme.surfaceContainerLow
    val codeHeaderBg = colorScheme.surfaceContainer
    val inlineCodeBg = rhoColors.inlineCodeContainer
    val inlineCodeFg = rhoColors.inlineCodeContent
    val tableHeaderBg = rhoColors.tableHeaderContainer
    val tableBodyBg = rhoColors.tableBodyContainer
    val tableBorderColor = rhoColors.tableBorder
    val mathBg = colorScheme.surfaceContainerLow
    val quoteBarColor = colorScheme.outlineVariant
    val linkColor = colorScheme.primary
    val mutedColor = colorScheme.onSurfaceVariant
    val uriHandler = LocalUriHandler.current
    val openLink: (String) -> Unit = remember(uriHandler) {
        { url ->
            try {
                uriHandler.openUri(url)
            } catch (_: Throwable) {
            }
        }
    }

    val rawColors = markdownColor(
        codeBackground = codeBg,
        inlineCodeBackground = inlineCodeBg,
        dividerColor = quoteBarColor,
        tableBackground = mathBg,
    )
    val rememberedColors = remember(colorScheme) { rawColors }

    // GitHub Primer (`github-markdown-css`) typography scale mapped to Rho's 15.sp mobile base:
    // - Body & lists: 15.sp / 24.sp (1.6x CJK-friendly line-height) with Trim.None
    // - Headings: monotonic SemiBold/Bold ladder (21 / 18 / 17 / 15 / 14 / 13.5 sp),
    //   with H1 & H2 carrying Primer's subtle bottom rule.
    val bodyStyle = appTypography.bodyLarge.copy(
        fontSize = 15.sp,
        lineHeight = 24.sp,
        lineHeightStyle = MARKDOWN_LINE_HEIGHT_STYLE,
        color = textColor,
    )
    val rawTypography = markdownTypography(
        h1 = appTypography.titleLarge.copy(
            fontSize = 21.sp,
            lineHeight = 28.sp,
            lineHeightStyle = MARKDOWN_LINE_HEIGHT_STYLE,
            fontWeight = FontWeight.Bold,
            color = textColor,
        ),
        h2 = appTypography.titleMedium.copy(
            fontSize = 18.sp,
            lineHeight = 25.sp,
            lineHeightStyle = MARKDOWN_LINE_HEIGHT_STYLE,
            fontWeight = FontWeight.Bold,
            color = textColor,
        ),
        h3 = appTypography.titleMedium.copy(
            fontSize = 16.5.sp,
            lineHeight = 23.sp,
            lineHeightStyle = MARKDOWN_LINE_HEIGHT_STYLE,
            fontWeight = FontWeight.SemiBold,
            color = textColor,
        ),
        h4 = appTypography.bodyLarge.copy(
            fontSize = 15.sp,
            lineHeight = 22.sp,
            lineHeightStyle = MARKDOWN_LINE_HEIGHT_STYLE,
            fontWeight = FontWeight.SemiBold,
            color = textColor,
        ),
        h5 = appTypography.bodyMedium.copy(
            fontSize = 14.sp,
            lineHeight = 20.sp,
            lineHeightStyle = MARKDOWN_LINE_HEIGHT_STYLE,
            fontWeight = FontWeight.SemiBold,
            color = textColor,
        ),
        h6 = appTypography.bodyMedium.copy(
            fontSize = 13.5.sp,
            lineHeight = 19.sp,
            lineHeightStyle = MARKDOWN_LINE_HEIGHT_STYLE,
            fontWeight = FontWeight.SemiBold,
            color = mutedColor,
        ),
        text = bodyStyle,
        paragraph = bodyStyle,
        ordered = bodyStyle,
        bullet = bodyStyle,
        list = bodyStyle,
        // mikepenz 0.46.0 turns every blockquote EOL token into Spacer(quote.lineHeight);
        // a blank `>` line emits two EOLs, so 5.sp yields 10.sp (~10.dp), matching Primer's
        // unified 1x block rhythm inside blockquotes.
        quote = appTypography.bodyLarge.copy(
            lineHeight = 5.sp,
            color = mutedColor,
        ),
        code = appTypography.bodyMedium.copy(
            fontFamily = FontFamily.Monospace,
            fontSize = 13.sp,
            lineHeight = 19.sp,
            color = textColor,
        ),
        inlineCode = appTypography.bodyMedium.copy(
            fontFamily = FontFamily.Monospace,
            fontSize = 13.sp,
            color = inlineCodeFg,
        ),
        textLink = TextLinkStyles(
            style = SpanStyle(
                color = linkColor,
                textDecoration = TextDecoration.Underline,
            ),
        ),
        table = appTypography.bodyMedium.copy(color = textColor),
    )
    val rememberedTypography = remember(appTypography, textColor, mutedColor, linkColor, inlineCodeFg) { rawTypography }

    // GitHub Primer spacing mapped to mobile:
    // - listItemTop = 4.dp (`li + li { margin-top: 0.25em }`), list = 0.dp / listItemBottom = 0.dp
    //   so nested sublists never stack extra bottom padding.
    // - block = 10.dp (1x block unit, matching ChatItemSpacing's unified Primer block gap).
    val rawPadding = markdownPadding(
        block = 10.dp,
        list = 0.dp,
        listItemTop = 4.dp,
        listItemBottom = 0.dp,
    )
    val rememberedPadding = remember { rawPadding }
    val rawDimens = markdownDimens()
    val rememberedDimens = remember { rawDimens }
    val rememberedAnnotator = remember(rememberedTypography, inlineCodeBg) {
        createRhoMarkdownAnnotator(
            codeSpanStyle = rememberedTypography.inlineCode.toSpanStyle().copy(background = inlineCodeBg),
        )
    }
    val tableStyle = remember(
        inlineCodeBg,
        inlineCodeFg,
        linkColor,
        mutedColor,
        textColor,
        tableHeaderBg,
        tableBodyBg,
        tableBorderColor,
    ) {
        MarkdownTableStyle(
            codeBg = inlineCodeBg,
            codeColor = inlineCodeFg,
            primaryColor = linkColor,
            mutedColor = mutedColor,
            textColor = textColor,
            headerBg = tableHeaderBg,
            bodyBg = tableBodyBg,
            borderColor = tableBorderColor,
        )
    }

    val components = remember(
        codeBg,
        codeHeaderBg,
        tableStyle,
        quoteBarColor,
        openLink,
        onPreviewHtml,
        onOpenHtmlCode,
        onOpenCodeViewer,
    ) {
        markdownComponents(
            heading1 = { model ->
                PrimerUnderlinedHeading(
                    model = model,
                    style = model.typography.h1,
                    dividerColor = quoteBarColor,
                    dividerSpacing = 4.dp,
                )
            },
            heading2 = { model ->
                PrimerUnderlinedHeading(
                    model = model,
                    style = model.typography.h2,
                    dividerColor = quoteBarColor,
                    dividerSpacing = 3.dp,
                )
            },
            codeFence = { model ->
                val isClosed = model.node.children.any { it.type == MarkdownTokenTypes.CODE_FENCE_END }
                val isCodeStreaming = LocalMarkdownChunkStreaming.current && !isClosed
                MarkdownCodeFence(
                    content = model.content,
                    node = model.node,
                    style = model.typography.code,
                ) { code, rawLanguage, _ ->
                    val language = rawLanguage.orEmpty()
                    val langLower = language.trim().lowercase()
                    val isLatex = langLower == MATH_FENCE_LANGUAGE ||
                        langLower == "latex" ||
                        langLower == "tex" ||
                        langLower == "math"
                    if (isLatex) {
                        DisableSelection {
                            LatexBlockCard(
                                code = code,
                                languageLabel = if (langLower == MATH_FENCE_LANGUAGE) "latex" else langLower,
                                isStreaming = isCodeStreaming,
                                headerColor = codeHeaderBg,
                                bodyColor = codeBg,
                                onOpenCodeViewer = onOpenCodeViewer,
                            )
                        }
                    } else {
                        val isSvg = language.equals("svg", ignoreCase = true) ||
                            (language.equals("xml", ignoreCase = true) && code.trimStart().startsWith("<svg", ignoreCase = true))
                        DisableSelection {
                            if (isSvg) {
                                SvgCodeBlockCard(
                                    code = code,
                                    isStreaming = isCodeStreaming,
                                    headerColor = codeHeaderBg,
                                    bodyColor = codeBg,
                                    onOpenCodeViewer = onOpenCodeViewer,
                                )
                            } else {
                                CodeBlockCard(
                                    language = language,
                                    code = code,
                                    isStreaming = isCodeStreaming,
                                    headerColor = codeHeaderBg,
                                    bodyColor = codeBg,
                                    onPreviewHtml = onPreviewHtml,
                                    onOpenHtmlCode = onOpenHtmlCode,
                                    onOpenCodeViewer = onOpenCodeViewer,
                                )
                            }
                        }
                    }
                }
            },
            codeBlock = { model ->
                MarkdownCodeBlock(
                    content = model.content,
                    node = model.node,
                    style = model.typography.code,
                ) { code, rawLanguage, _ ->
                    val language = rawLanguage.orEmpty()
                    DisableSelection {
                        CodeBlockCard(
                            language = language,
                            code = code,
                            isStreaming = false,
                            headerColor = codeHeaderBg,
                            bodyColor = codeBg,
                            onPreviewHtml = onPreviewHtml,
                            onOpenHtmlCode = onOpenHtmlCode,
                            onOpenCodeViewer = onOpenCodeViewer,
                        )
                    }
                }
            },
            table = { model ->
                val rawTable = model.content.substring(
                    model.node.startOffset.coerceIn(0, model.content.length),
                    model.node.endOffset.coerceIn(0, model.content.length),
                )
                val parsed = remember(rawTable) { parseRawTableForCard(rawTable) }
                if (parsed != null) {
                    MarkdownTableCard(
                        rows = parsed.first,
                        alignments = parsed.second,
                        style = tableStyle,
                        onLinkClick = openLink,
                    )
                }
            },
            paragraph = { model -> RhoMarkdownParagraph(model) },
            // The sizing probe also draws inline images so Coil only needs one painter.
            inlineImage = {},
            image = { model ->
                val refHandler = LocalReferenceLinkHandler.current
                val target = remember(model.content, model.node, refHandler) {
                    extractMarkdownImageTarget(model.content, model.node, refHandler)
                }
                if (target != null) {
                    val isChunkStreaming = LocalMarkdownChunkStreaming.current
                    DisableSelection {
                        MarkdownImageCard(
                            modifier = Modifier.promotedImageSpacing(model.node),
                            url = target.url,
                            alt = target.alt,
                            referer = target.referer,
                            isStreaming = isChunkStreaming,
                        )
                    }
                }
            },
        )
    }

    CompositionLocalProvider(
        LocalMarkdownColors provides rememberedColors,
        LocalMarkdownTypography provides rememberedTypography,
        LocalMarkdownPadding provides rememberedPadding,
        LocalMarkdownDimens provides rememberedDimens,
        LocalImageTransformer provides SafeMarkdownImageTransformer,
        LocalMarkdownAnnotator provides rememberedAnnotator,
        LocalMarkdownExtendedSpans provides SHARED_EXTENDED_SPANS,
        LocalMarkdownComponents provides components,
        LocalMarkdownAnimations provides NO_OP_MARKDOWN_ANIMATIONS,
        LocalWorkspaceRoot provides workspaceRoot,
        LocalReferenceLinkHandler provides EMPTY_REFERENCE_LINK_HANDLER,
        content = content,
    )
}

@Composable
private fun PrimerUnderlinedHeading(
    model: MarkdownComponentModel,
    style: TextStyle,
    dividerColor: Color,
    dividerSpacing: Dp,
) {
    val contentType = when (model.node.type) {
        MarkdownElementTypes.SETEXT_1, MarkdownElementTypes.SETEXT_2 -> MarkdownTokenTypes.SETEXT_CONTENT
        else -> MarkdownTokenTypes.ATX_CONTENT
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        MarkdownHeader(
            content = model.content,
            node = model.node,
            style = style,
            contentChildType = contentType,
        )
        Spacer(modifier = Modifier.height(dividerSpacing))
        HorizontalDivider(
            thickness = 0.5.dp,
            color = dividerColor.copy(alpha = 0.55f),
        )
    }
}

private fun parseRawTableForCard(rawTable: String): Pair<List<List<String>>, List<TableColumnAlign>>? {
    val lines = rawTable.replace("\r\n", "\n")
        .split("\n")
        .map { it.trim() }
        .filter { it.isNotEmpty() }
    if (lines.size < 2) return null
    val sepLine = if (lines[1].startsWith("|") && lines[1].endsWith("|")) {
        lines[1]
    } else {
        "|${lines[1].trim('|')}|"
    }
    val alignments = parseTableSeparatorImpl(sepLine) ?: return null
    val rows = ArrayList<List<String>>(lines.size - 1)
    rows.add(splitTableRowImpl(lines[0]))
    for (idx in 2 until lines.size) {
        rows.add(splitTableRowImpl(lines[idx]))
    }
    val colCount = maxOf(alignments.size, rows.maxOfOrNull { it.size } ?: 0)
    if (colCount == 0) return null
    val normalizedRows = rows.map { row ->
        if (row.size == colCount) row else List(colCount) { c -> row.getOrElse(c) { "" } }
    }
    val normalizedAligns = List(colCount) { c ->
        alignments.getOrElse(c) { TableColumnAlign.START }
    }
    return normalizedRows to normalizedAligns
}
