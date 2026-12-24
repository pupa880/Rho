package app.rho.ui.components

import androidx.compose.foundation.text.selection.DisableSelection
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.rho.ui.components.markdown.CodeBlockCard
import app.rho.ui.components.markdown.InlineCodePillPainter
import app.rho.ui.components.markdown.LatexBlockCard
import app.rho.ui.components.markdown.MATH_FENCE_LANGUAGE
import app.rho.ui.components.markdown.MarkdownImageCard
import app.rho.ui.components.markdown.MarkdownTableCard
import app.rho.ui.components.markdown.RHO_MARKDOWN_PARSER
import app.rho.ui.components.markdown.SafeMarkdownImageTransformer
import app.rho.ui.components.markdown.SvgCodeBlockCard
import app.rho.ui.components.markdown.TableColumnAlign as MarkdownTableColumnAlign
import app.rho.ui.components.markdown.extractMarkdownImageTarget
import app.rho.ui.components.markdown.parseTableSeparator as parseTableSeparatorImpl
import app.rho.ui.components.markdown.preprocessLatexForMarkdown
import app.rho.ui.components.markdown.renderLatexToUnicode as renderLatexToUnicodeImpl
import app.rho.ui.components.markdown.splitTableRow as splitTableRowImpl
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
import com.mikepenz.markdown.compose.MarkdownSuccess
import com.mikepenz.markdown.compose.components.markdownComponents
import com.mikepenz.markdown.compose.elements.MarkdownCodeBlock
import com.mikepenz.markdown.compose.elements.MarkdownCodeFence
import com.mikepenz.markdown.compose.extendedspans.ExtendedSpans
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.markdownColor
import com.mikepenz.markdown.m3.markdownTypography
import com.mikepenz.markdown.model.DefaultMarkdownAnimation
import com.mikepenz.markdown.model.DefaultMarkdownExtendedSpans
import com.mikepenz.markdown.model.ReferenceLinkHandlerImpl
import com.mikepenz.markdown.model.State
import com.mikepenz.markdown.model.markdownAnnotator
import com.mikepenz.markdown.model.markdownDimens
import com.mikepenz.markdown.model.markdownPadding
import androidx.compose.runtime.CompositionLocalProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.ast.findChildOfType
import org.intellij.markdown.ast.getTextInNode

private const val SYNC_PARSE_CHAR_THRESHOLD = 4000

private data class CachedMarkdownAst(
    val state: State.Success,
    val hasRefLinks: Boolean,
)

private val MARKDOWN_AST_CACHE = object : LinkedHashMap<String, CachedMarkdownAst>(128, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedMarkdownAst>?): Boolean = size > 128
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
        if (child.type != MarkdownElementTypes.CODE_SPAN) {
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

private class LastSuccessHolder(var value: CachedMarkdownAst? = null)

/**
 * Provides all shared Markdown theme, padding, annotator, extended-span, animation, and custom
 * component slots ONCE above the chat LazyColumn so individual prose chunks bypass per-item
 * CompositionLocalProvider / MarkdownTypography / MarkdownComponents allocation overhead.
 */
@Composable
fun ProvideRhoMarkdownEnvironment(
    textColor: Color = MaterialTheme.colorScheme.onSurface,
    isStreaming: Boolean = false,
    onPreviewHtml: ((html: String, title: String) -> Unit)? = null,
    onOpenHtmlCode: ((html: String, title: String) -> Unit)? = null,
    onOpenCodeViewer: ((code: String, language: String) -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val appTypography = MaterialTheme.typography
    val codeBg = colorScheme.surfaceContainerHighest
    val codeHeaderBg = colorScheme.surfaceContainerHigh
    val mathBg = colorScheme.surfaceContainerLow
    val quoteBarColor = colorScheme.outlineVariant
    val primaryColor = colorScheme.primary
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
        inlineCodeBackground = codeBg,
        dividerColor = quoteBarColor,
        tableBackground = mathBg,
    )
    val rememberedColors = remember(colorScheme) { rawColors }

    val rawTypography = markdownTypography(
        h1 = appTypography.titleLarge.copy(fontWeight = FontWeight.Bold, color = textColor),
        h2 = appTypography.titleMedium.copy(fontWeight = FontWeight.Bold, color = textColor),
        h3 = appTypography.titleSmall.copy(fontWeight = FontWeight.SemiBold, color = textColor),
        h4 = appTypography.bodyLarge.copy(fontWeight = FontWeight.SemiBold, color = textColor),
        h5 = appTypography.bodyLarge.copy(fontWeight = FontWeight.Medium, color = textColor),
        h6 = appTypography.bodyMedium.copy(fontWeight = FontWeight.Medium, color = textColor),
        text = appTypography.bodyLarge.copy(lineHeight = 25.sp, color = textColor),
        paragraph = appTypography.bodyLarge.copy(lineHeight = 25.sp, color = textColor),
        ordered = appTypography.bodyLarge.copy(lineHeight = 24.sp, color = textColor),
        bullet = appTypography.bodyLarge.copy(lineHeight = 24.sp, color = textColor),
        list = appTypography.bodyLarge.copy(lineHeight = 24.sp, color = textColor),
        // mikepenz 0.46.0 turns every blockquote EOL token into Spacer(quote.lineHeight);
        // a blank `>` line emits two EOLs, so 5.sp gives a balanced ~18dp paragraph gap
        // while keeping inner paragraph text at `paragraph.lineHeight` (25.sp).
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
            color = textColor,
        ),
        textLink = TextLinkStyles(
            style = SpanStyle(
                color = primaryColor,
                textDecoration = TextDecoration.Underline,
            ),
        ),
        table = appTypography.bodyMedium.copy(color = textColor),
    )
    val rememberedTypography = remember(appTypography, textColor, mutedColor, primaryColor) { rawTypography }

    val rawPadding = markdownPadding(
        block = 6.dp,
        list = 4.dp,
        listItemTop = 3.dp,
        listItemBottom = 3.dp,
    )
    val rememberedPadding = remember { rawPadding }
    val rawDimens = markdownDimens()
    val rememberedDimens = remember { rawDimens }
    val rememberedAnnotator = remember(rememberedTypography, codeBg) {
        createRhoMarkdownAnnotator(
            codeSpanStyle = rememberedTypography.inlineCode.toSpanStyle().copy(background = codeBg),
        )
    }

    val components = remember(
        codeBg,
        codeHeaderBg,
        mathBg,
        quoteBarColor,
        primaryColor,
        mutedColor,
        textColor,
        isStreaming,
        openLink,
        onPreviewHtml,
        onOpenHtmlCode,
        onOpenCodeViewer,
    ) {
        markdownComponents(
            codeFence = { model ->
                val isClosed = model.node.children.any { it.type == MarkdownTokenTypes.CODE_FENCE_END }
                val isCodeStreaming = isStreaming && !isClosed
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
                        codeBg = codeBg,
                        primaryColor = primaryColor,
                        mutedColor = mutedColor,
                        textColor = textColor,
                        headerBg = codeHeaderBg,
                        bodyBg = mathBg,
                        borderColor = quoteBarColor,
                        onLinkClick = openLink,
                    )
                }
            },
            image = { model ->
                val refHandler = LocalReferenceLinkHandler.current
                val target = remember(model.content, model.node, refHandler) {
                    extractMarkdownImageTarget(model.content, model.node, refHandler)
                }
                if (target != null) {
                    DisableSelection {
                        MarkdownImageCard(
                            url = target.url,
                            alt = target.alt,
                            isStreaming = isStreaming,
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

    val syncState: CachedMarkdownAst? = remember(processed) {
        val cached = synchronized(MARKDOWN_AST_CACHE) { MARKDOWN_AST_CACHE[processed] }
        if (cached != null) {
            lastSuccessHolder.value = cached
            cached
        } else if (processed.length <= SYNC_PARSE_CHAR_THRESHOLD) {
            val parsed = parseMarkdownToCachedAst(processed)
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
                lastSuccessHolder.value = cached
                value = cached
                return@produceState
            }
            val parsed = withContext(Dispatchers.Default) {
                parseMarkdownToCachedAst(processed)
            }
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

    val ast = effectiveAst ?: return
    val components = LocalMarkdownComponents.current
    if (ast.hasRefLinks) {
        CompositionLocalProvider(LocalReferenceLinkHandler provides ast.state.referenceLinkHandler) {
            MarkdownSuccess(
                state = ast.state,
                components = components,
                modifier = modifier,
            )
        }
    } else {
        MarkdownSuccess(
            state = ast.state,
            components = components,
            modifier = modifier,
        )
    }
}

private fun parseMarkdownToCachedAst(content: String): CachedMarkdownAst {
    val tree = RHO_MARKDOWN_PARSER.buildMarkdownTreeFromString(content as CharSequence)
    val refHandler = ReferenceLinkHandlerImpl()
    val hasRefLinks = collectReferenceLinks(tree, content, refHandler)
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

private fun collectReferenceLinks(
    node: ASTNode,
    content: String,
    target: ReferenceLinkHandlerImpl,
): Boolean {
    if (node.type == MarkdownElementTypes.LINK_DEFINITION) {
        val label = node.findChildOfType(MarkdownElementTypes.LINK_LABEL)?.getTextInNode(content)?.toString()
        val dest = node.findChildOfType(MarkdownElementTypes.LINK_DESTINATION)?.getTextInNode(content)?.toString()
        if (!label.isNullOrEmpty() && !dest.isNullOrEmpty()) {
            target.store(label, dest)
            return true
        }
        return false
    }
    var found = false
    for (child in node.children) {
        if (collectReferenceLinks(child, content, target)) {
            found = true
        }
    }
    return found
}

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
    onPreviewHtml: ((html: String, title: String) -> Unit)? = null,
    onOpenHtmlCode: ((html: String, title: String) -> Unit)? = null,
    onOpenCodeViewer: ((code: String, language: String) -> Unit)? = null,
) {
    val processed = remember(markdown) { preprocessLatexForMarkdown(markdown) }
    val lastSuccessHolder = remember { LastSuccessHolder() }

    val syncState: State.Success? = remember(processed) {
        val cached = synchronized(MARKDOWN_AST_CACHE) { MARKDOWN_AST_CACHE[processed] }
        if (cached != null) {
            lastSuccessHolder.value = cached
            cached.state
        } else if (processed.length <= SYNC_PARSE_CHAR_THRESHOLD) {
            val parsed = parseMarkdownToCachedAst(processed)
            lastSuccessHolder.value = parsed
            if (!isStreaming) {
                synchronized(MARKDOWN_AST_CACHE) {
                    MARKDOWN_AST_CACHE[processed] = parsed
                }
            }
            parsed.state
        } else {
            null
        }
    }

    val effectiveState: State = if (syncState != null) {
        syncState
    } else {
        val asyncState by produceState<State>(
            initialValue = lastSuccessHolder.value?.state ?: State.Loading(ReferenceLinkHandlerImpl()),
            key1 = processed,
        ) {
            val cached = synchronized(MARKDOWN_AST_CACHE) { MARKDOWN_AST_CACHE[processed] }
            if (cached != null) {
                lastSuccessHolder.value = cached
                value = cached.state
                return@produceState
            }
            val parsed = withContext(Dispatchers.Default) {
                parseMarkdownToCachedAst(processed)
            }
            lastSuccessHolder.value = parsed
            if (!isStreaming) {
                synchronized(MARKDOWN_AST_CACHE) {
                    MARKDOWN_AST_CACHE[processed] = parsed
                }
            }
            value = parsed.state
        }
        asyncState
    }

    val colorScheme = MaterialTheme.colorScheme
    val appTypography = MaterialTheme.typography
    val codeBg = colorScheme.surfaceContainerHighest
    val codeHeaderBg = colorScheme.surfaceContainerHigh
    val mathBg = colorScheme.surfaceContainerLow
    val quoteBarColor = colorScheme.outlineVariant
    val primaryColor = colorScheme.primary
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

    val colors = markdownColor(
        codeBackground = codeBg,
        inlineCodeBackground = codeBg,
        dividerColor = quoteBarColor,
        tableBackground = mathBg,
    )
    val rememberedColors = remember(colorScheme) { colors }

    val typography = markdownTypography(
        h1 = appTypography.titleLarge.copy(fontWeight = FontWeight.Bold, color = textColor),
        h2 = appTypography.titleMedium.copy(fontWeight = FontWeight.Bold, color = textColor),
        h3 = appTypography.titleSmall.copy(fontWeight = FontWeight.SemiBold, color = textColor),
        h4 = appTypography.bodyLarge.copy(fontWeight = FontWeight.SemiBold, color = textColor),
        h5 = appTypography.bodyLarge.copy(fontWeight = FontWeight.Medium, color = textColor),
        h6 = appTypography.bodyMedium.copy(fontWeight = FontWeight.Medium, color = textColor),
        text = appTypography.bodyLarge.copy(lineHeight = 25.sp, color = textColor),
        paragraph = appTypography.bodyLarge.copy(lineHeight = 25.sp, color = textColor),
        ordered = appTypography.bodyLarge.copy(lineHeight = 24.sp, color = textColor),
        bullet = appTypography.bodyLarge.copy(lineHeight = 24.sp, color = textColor),
        list = appTypography.bodyLarge.copy(lineHeight = 24.sp, color = textColor),
        // mikepenz 0.46.0 turns every blockquote EOL token into Spacer(quote.lineHeight);
        // a blank `>` line emits two EOLs, so 5.sp gives a balanced ~18dp paragraph gap
        // while keeping inner paragraph text at `paragraph.lineHeight` (25.sp).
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
            color = textColor,
        ),
        textLink = TextLinkStyles(
            style = SpanStyle(
                color = primaryColor,
                textDecoration = TextDecoration.Underline,
            ),
        ),
        table = appTypography.bodyMedium.copy(color = textColor),
    )
    val rememberedTypography = remember(appTypography, textColor, mutedColor, primaryColor) { typography }

    val padding = markdownPadding(
        block = 6.dp,
        list = 4.dp,
        listItemTop = 3.dp,
        listItemBottom = 3.dp,
    )
    val rememberedPadding = remember { padding }
    val rememberedAnnotator = remember(rememberedTypography, codeBg) {
        createRhoMarkdownAnnotator(
            codeSpanStyle = rememberedTypography.inlineCode.toSpanStyle().copy(background = codeBg),
        )
    }

    val components = remember(
        codeBg,
        codeHeaderBg,
        mathBg,
        quoteBarColor,
        primaryColor,
        mutedColor,
        textColor,
        isStreaming,
        openLink,
        onPreviewHtml,
        onOpenHtmlCode,
        onOpenCodeViewer,
    ) {
        markdownComponents(
            codeFence = { model ->
                val isClosed = model.node.children.any { it.type == MarkdownTokenTypes.CODE_FENCE_END }
                val isCodeStreaming = isStreaming && !isClosed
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
                        codeBg = codeBg,
                        primaryColor = primaryColor,
                        mutedColor = mutedColor,
                        textColor = textColor,
                        headerBg = codeHeaderBg,
                        bodyBg = mathBg,
                        borderColor = quoteBarColor,
                        onLinkClick = openLink,
                    )
                }
            },
            image = { model ->
                val refHandler = LocalReferenceLinkHandler.current
                val target = remember(model.content, model.node, refHandler) {
                    extractMarkdownImageTarget(model.content, model.node, refHandler)
                }
                if (target != null) {
                    DisableSelection {
                        MarkdownImageCard(
                            url = target.url,
                            alt = target.alt,
                            isStreaming = isStreaming,
                        )
                    }
                }
            },
        )
    }

    Markdown(
        state = effectiveState,
        colors = rememberedColors,
        typography = rememberedTypography,
        padding = rememberedPadding,
        imageTransformer = SafeMarkdownImageTransformer,
        annotator = rememberedAnnotator,
        extendedSpans = SHARED_EXTENDED_SPANS,
        animations = NO_OP_MARKDOWN_ANIMATIONS,
        components = components,
        modifier = modifier,
    )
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
