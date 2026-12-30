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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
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
import app.rho.ui.components.markdown.RHO_MARKDOWN_PARSER
import app.rho.ui.components.markdown.RhoMarkdownParagraph
import app.rho.ui.components.markdown.SafeMarkdownImageTransformer
import app.rho.ui.components.markdown.SvgCodeBlockCard
import app.rho.ui.components.markdown.TableColumnAlign as MarkdownTableColumnAlign
import app.rho.ui.components.markdown.MarkdownBlockKind
import app.rho.ui.components.markdown.classifyMarkdownAstNodeKind
import app.rho.ui.components.markdown.computeProseBlockSpacing
import app.rho.ui.components.markdown.extractMarkdownImageTarget
import app.rho.ui.components.markdown.inlineKey
import app.rho.ui.components.markdown.markdownReferenceLinks
import app.rho.ui.components.markdown.parseTableSeparator as parseTableSeparatorImpl
import app.rho.ui.components.markdown.preprocessLatexForMarkdown
import app.rho.ui.components.markdown.promotedImageSpacing
import app.rho.ui.components.markdown.renderLatexToUnicode as renderLatexToUnicodeImpl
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
import com.mikepenz.markdown.compose.MarkdownElement
import com.mikepenz.markdown.compose.components.MarkdownComponentModel
import com.mikepenz.markdown.compose.components.MarkdownComponents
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
import com.mikepenz.markdown.model.State
import com.mikepenz.markdown.model.markdownAnnotator
import com.mikepenz.markdown.model.markdownDimens
import com.mikepenz.markdown.model.markdownPadding
import com.mikepenz.markdown.utils.MARKDOWN_TAG_IMAGE_URL
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import java.io.File

private const val SYNC_PARSE_CHAR_THRESHOLD = 1200
private const val SYNC_STREAMING_PARSE_CHAR_THRESHOLD = 600

private data class CachedMarkdownAst(
    val state: State.Success,
    val hasRefLinks: Boolean,
)

private val MARKDOWN_AST_CACHE = object : LinkedHashMap<String, CachedMarkdownAst>(192, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedMarkdownAst>?): Boolean = size > 192
}

/**
 * Pre-parses non-streaming prose chunks into [MARKDOWN_AST_CACHE] off the main thread so
 * switching conversations hits the cache in O(1) during LazyColumn's initial composition.
 */
internal fun prewarmMarkdownAstCache(markdownChunks: List<String>) {
    for (markdown in markdownChunks) {
        if (markdown.isBlank()) continue
        val processed = preprocessLatexForMarkdown(markdown)
        val alreadyCached = synchronized(MARKDOWN_AST_CACHE) {
            MARKDOWN_AST_CACHE.containsKey(processed)
        }
        if (alreadyCached) continue
        val parsed = parseMarkdownToCachedAst(processed)
        synchronized(MARKDOWN_AST_CACHE) {
            MARKDOWN_AST_CACHE[processed] = parsed
        }
    }
}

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
private val LocalMarkdownChunkStreaming = compositionLocalOf { false }

/**
 * Preserves full `lineHeight` on first and last lines so separate adjacent Markdown text blocks
 * (such as tight list items, nested sublists, or multi-paragraph list items) never collapse to
 * a tighter vertical pitch than wrapped lines inside a single block.
 */
private val MARKDOWN_LINE_HEIGHT_STYLE = LineHeightStyle(
    alignment = LineHeightStyle.Alignment.Center,
    trim = LineHeightStyle.Trim.None,
)

private class LastSuccessHolder(
    var key: String? = null,
    var value: CachedMarkdownAst? = null,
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

    val components = remember(
        codeBg,
        codeHeaderBg,
        inlineCodeBg,
        inlineCodeFg,
        tableHeaderBg,
        tableBodyBg,
        tableBorderColor,
        mathBg,
        quoteBarColor,
        linkColor,
        mutedColor,
        textColor,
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
                        codeBg = inlineCodeBg,
                        codeColor = inlineCodeFg,
                        primaryColor = linkColor,
                        mutedColor = mutedColor,
                        textColor = textColor,
                        headerBg = tableHeaderBg,
                        bodyBg = tableBodyBg,
                        borderColor = tableBorderColor,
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

/**
 * Lightweight prose renderer designed to be used inside [ProvideRhoMarkdownEnvironment].
 * Directly renders the cached AST via [MarkdownSuccess] without re-allocating theme or
 * CompositionLocalProvider layers per chunk.
 */
@Composable
fun MarkdownProseChunk(
    markdown: String,
    modifier: Modifier = Modifier,
    isStreaming: Boolean = false,
) {
    val processed = remember(markdown) { preprocessLatexForMarkdown(markdown) }
    val lastSuccessHolder = remember { LastSuccessHolder() }

    val syncThreshold = if (isStreaming) SYNC_STREAMING_PARSE_CHAR_THRESHOLD else SYNC_PARSE_CHAR_THRESHOLD
    val syncState: CachedMarkdownAst? = remember(processed, isStreaming) {
        val cached = synchronized(MARKDOWN_AST_CACHE) { MARKDOWN_AST_CACHE[processed] }
        if (cached != null) {
            lastSuccessHolder.key = processed
            lastSuccessHolder.value = cached
            cached
        } else if (lastSuccessHolder.key == processed && lastSuccessHolder.value != null) {
            val reused = lastSuccessHolder.value!!
            if (!isStreaming) {
                synchronized(MARKDOWN_AST_CACHE) {
                    MARKDOWN_AST_CACHE[processed] = reused
                }
            }
            reused
        } else if (processed.length <= syncThreshold) {
            val parsed = parseMarkdownToCachedAst(processed)
            lastSuccessHolder.key = processed
            lastSuccessHolder.value = parsed
            if (!isStreaming) {
                synchronized(MARKDOWN_AST_CACHE) {
                    MARKDOWN_AST_CACHE[processed] = parsed
                }
            }
            parsed
        } else {
            null
        }
    }

    val effectiveAst: CachedMarkdownAst? = if (syncState != null) {
        syncState
    } else {
        val asyncState by produceState<CachedMarkdownAst?>(
            initialValue = lastSuccessHolder.value,
            key1 = processed,
        ) {
            val cached = synchronized(MARKDOWN_AST_CACHE) { MARKDOWN_AST_CACHE[processed] }
            if (cached != null) {
                lastSuccessHolder.key = processed
                lastSuccessHolder.value = cached
                value = cached
                return@produceState
            }
            val parsed = withContext(Dispatchers.Default) {
                parseMarkdownToCachedAst(processed)
            }
            lastSuccessHolder.key = processed
            lastSuccessHolder.value = parsed
            if (!isStreaming) {
                synchronized(MARKDOWN_AST_CACHE) {
                    MARKDOWN_AST_CACHE[processed] = parsed
                }
            }
            value = parsed
        }
        asyncState
    }

    if (effectiveAst == null) {
        LoadingFeedback("正在排版…", modifier)
        return
    }
    val ast = effectiveAst
    val components = LocalMarkdownComponents.current
    val renderSuccess: @Composable () -> Unit = {
        if (ast.hasRefLinks) {
            CompositionLocalProvider(LocalReferenceLinkHandler provides ast.state.referenceLinkHandler) {
                RhoMarkdownColumn(
                    state = ast.state,
                    components = components,
                    modifier = modifier,
                )
            }
        } else {
            RhoMarkdownColumn(
                state = ast.state,
                components = components,
                modifier = modifier,
            )
        }
    }
    if (isStreaming) {
        CompositionLocalProvider(LocalMarkdownChunkStreaming provides true, content = renderSuccess)
    } else {
        renderSuccess()
    }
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

/**
 * Renders top-level AST children without mikepenz `MarkdownSuccess`'s unconditional leading
 * `Spacer(padding.block)` on the first block or phantom spacers for non-visual `EOL` /
 * `LINK_DEFINITION` nodes (which otherwise create asymmetric card gaps and extra whitespace
 * whenever reference-link definitions are appended to split prose chunks).
 */
@Composable
private fun RhoMarkdownColumn(
    state: State.Success,
    components: MarkdownComponents,
    modifier: Modifier = Modifier,
) {
    val padding = LocalMarkdownPadding.current
    Column(modifier = modifier) {
        var prevKind: MarkdownBlockKind? = null
        for (child in state.node.children) {
            val type = child.type
            if (type == MarkdownTokenTypes.EOL ||
                type == MarkdownTokenTypes.WHITE_SPACE ||
                type == MarkdownElementTypes.LINK_DEFINITION
            ) {
                continue
            }
            val currentKind = classifyMarkdownAstNodeKind(child)
            if (prevKind != null) {
                val gap = computeProseBlockSpacing(prevKind, currentKind, padding.listItemTop)
                if (gap > 0.dp) {
                    Spacer(modifier = Modifier.height(gap))
                }
            }
            MarkdownElement(
                node = child,
                components = components,
                content = state.content,
                includeSpacer = false,
            )
            prevKind = currentKind
        }
    }
}

private fun parseMarkdownToCachedAst(content: String): CachedMarkdownAst {
    val tree = RHO_MARKDOWN_PARSER.buildMarkdownTreeFromString(content as CharSequence)
    val refHandler = markdownReferenceLinks(content, tree)
    val hasRefLinks = refHandler.hasReferences
    return CachedMarkdownAst(
        state = State.Success(
            node = tree,
            content = content,
            linksLookedUp = true,
            referenceLinkHandler = refHandler,
        ),
        hasRefLinks = hasRefLinks,
    )
}

internal fun parseMarkdownToState(content: String): State.Success = parseMarkdownToCachedAst(content).state

/**
 * Markdown + LaTeX renderer powered by mikepenz/multiplatform-markdown-renderer (M3)
 * with CJK-friendly GFM emphasis parsing, SnipMeDev/Highlights syntax highlighting,
 * LRU-cached AST parsing (avoiding mikepenz's unstable `rememberMarkdownState` defaults),
 * and custom component slots for code/SVG/LaTeX/table cards.
 */
@Composable
fun MarkdownText(
    markdown: String,
    modifier: Modifier = Modifier,
    textColor: Color = MaterialTheme.colorScheme.onSurface,
    isStreaming: Boolean = false,
    workspaceRoot: File? = LocalWorkspaceRoot.current,
    onPreviewHtml: ((html: String, title: String) -> Unit)? = null,
    onOpenHtmlCode: ((html: String, title: String) -> Unit)? = null,
    onOpenCodeViewer: ((code: String, language: String) -> Unit)? = null,
) {
    ProvideRhoMarkdownEnvironment(
        textColor = textColor,
        workspaceRoot = workspaceRoot,
        onPreviewHtml = onPreviewHtml,
        onOpenHtmlCode = onOpenHtmlCode,
        onOpenCodeViewer = onOpenCodeViewer,
    ) {
        MarkdownProseChunk(markdown, modifier, isStreaming)
    }
}

internal typealias TableColumnAlign = MarkdownTableColumnAlign

internal fun splitTableRow(line: String): List<String> = splitTableRowImpl(line)

internal fun parseTableSeparator(line: String): List<TableColumnAlign>? = parseTableSeparatorImpl(line)

internal fun renderLatexToUnicode(raw: String): String = renderLatexToUnicodeImpl(raw)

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
