package app.rho.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.rho.ui.components.markdown.LocalWorkspaceRoot
import app.rho.ui.components.markdown.MarkdownBlockKind
import app.rho.ui.components.markdown.RHO_MARKDOWN_PARSER
import app.rho.ui.components.markdown.TableColumnAlign as MarkdownTableColumnAlign
import app.rho.ui.components.markdown.classifyMarkdownAstNodeKind
import app.rho.ui.components.markdown.computeProseBlockSpacing
import app.rho.ui.components.markdown.markdownReferenceLinks
import app.rho.ui.components.markdown.parseTableSeparator as parseTableSeparatorImpl
import app.rho.ui.components.markdown.preprocessLatexForMarkdown
import app.rho.ui.components.markdown.renderLatexToUnicode as renderLatexToUnicodeImpl
import app.rho.ui.components.markdown.splitTableRow as splitTableRowImpl
import com.mikepenz.markdown.compose.LocalMarkdownComponents
import com.mikepenz.markdown.compose.LocalMarkdownPadding
import com.mikepenz.markdown.compose.LocalReferenceLinkHandler
import com.mikepenz.markdown.compose.MarkdownElement
import com.mikepenz.markdown.compose.components.MarkdownComponents
import com.mikepenz.markdown.model.State
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes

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

private class LastSuccessHolder(
    var key: String? = null,
    var value: CachedMarkdownAst? = null,
)

/**
 * Lightweight prose renderer designed to be used inside [ProvideRhoMarkdownEnvironment].
 * Directly renders the cached AST via [RhoMarkdownColumn] without re-allocating theme or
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
