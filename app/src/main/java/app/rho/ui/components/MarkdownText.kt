package app.rho.ui.components

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.rho.ui.components.markdown.CodeBlockCard
import app.rho.ui.components.markdown.MarkdownTableCard
import app.rho.ui.components.markdown.MdBlock
import app.rho.ui.components.markdown.SvgCodeBlockCard
import app.rho.ui.components.markdown.TableColumnAlign as MarkdownTableColumnAlign
import app.rho.ui.components.markdown.parseInlineMarkdown
import app.rho.ui.components.markdown.parseMarkdownBlocks
import app.rho.ui.components.markdown.parseTableSeparator as parseTableSeparatorImpl
import app.rho.ui.components.markdown.renderLatexToUnicode as renderLatexToUnicodeImpl
import app.rho.ui.components.markdown.splitTableRow as splitTableRowImpl

/**
 * Fast, streaming-safe pure Compose Markdown + LaTeX renderer.
 * Supports headings, paragraphs, fenced code blocks (10-line scroll with half-line peek, copy/download, HTML preview),
 * display/inline LaTeX math ($$...$$, \[...\], $...$, \(...\)),
 * blockquotes, unordered/ordered lists, horizontal rules, tables,
 * bold, italic, strikethrough, inline code, and markdown links.
 */
@Composable
fun MarkdownText(
    markdown: String,
    modifier: Modifier = Modifier,
    textColor: Color = MaterialTheme.colorScheme.onSurface,
    isStreaming: Boolean = false,
    onPreviewHtml: ((html: String, title: String) -> Unit)? = null,
    onOpenCodeViewer: ((code: String, language: String) -> Unit)? = null,
    onDownloadCode: ((code: String, language: String, onDone: ((Boolean) -> Unit)?) -> Unit)? = null,
) {
    val blocks = remember(markdown) { parseMarkdownBlocks(markdown) }
    val codeBg = MaterialTheme.colorScheme.surfaceContainerHighest
    val codeHeaderBg = MaterialTheme.colorScheme.surfaceContainerHigh
    val mathBg = MaterialTheme.colorScheme.surfaceContainerLow
    val quoteBarColor = MaterialTheme.colorScheme.outlineVariant
    val primaryColor = MaterialTheme.colorScheme.primary
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant
    val uriHandler = LocalUriHandler.current
    val openLink: (String) -> Unit = remember(uriHandler) {
        { url -> runCatching { uriHandler.openUri(url) } }
    }

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (block in blocks) {
            when (block) {
                is MdBlock.Heading -> {
                    val style = when (block.level) {
                        1 -> MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                        2 -> MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        3 -> MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                        else -> MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold)
                    }
                    val inline = remember(block.text, codeBg, primaryColor, mutedColor, openLink) {
                        parseInlineMarkdown(block.text, codeBg, primaryColor, mutedColor, openLink)
                    }
                    Text(
                        text = inline,
                        style = style,
                        color = textColor,
                        modifier = Modifier.padding(top = if (block.level <= 2) 4.dp else 2.dp),
                    )
                }

                is MdBlock.Paragraph -> {
                    val inline = remember(block.text, codeBg, primaryColor, mutedColor, openLink) {
                        parseInlineMarkdown(block.text, codeBg, primaryColor, mutedColor, openLink)
                    }
                    Text(
                        text = inline,
                        style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 25.sp),
                        color = textColor,
                    )
                }

                is MdBlock.MathBlock -> {
                    val pretty = remember(block.latex) { renderLatexToUnicodeImpl(block.latex) }
                    Surface(
                        color = mathBg,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Box(
                            modifier = Modifier
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = pretty,
                                style = MaterialTheme.typography.bodyLarge.copy(
                                    fontFamily = FontFamily.Serif,
                                    fontStyle = FontStyle.Italic,
                                    lineHeight = 26.sp,
                                ),
                                color = textColor,
                            )
                        }
                    }
                }

                is MdBlock.CodeBlock -> {
                    val isCodeStreaming = isStreaming && !block.isClosed
                    val isSvg = block.language.equals("svg", ignoreCase = true) ||
                        (block.language.equals("xml", ignoreCase = true) && block.code.trimStart().startsWith("<svg", ignoreCase = true))
                    DisableSelection {
                        if (isSvg) {
                            SvgCodeBlockCard(
                                code = block.code,
                                isStreaming = isCodeStreaming,
                                headerColor = codeHeaderBg,
                                bodyColor = codeBg,
                                onOpenCodeViewer = onOpenCodeViewer,
                                onDownloadCode = onDownloadCode,
                            )
                        } else {
                            CodeBlockCard(
                                language = block.language,
                                code = block.code,
                                isStreaming = isCodeStreaming,
                                headerColor = codeHeaderBg,
                                bodyColor = codeBg,
                                onPreviewHtml = onPreviewHtml,
                                onOpenCodeViewer = onOpenCodeViewer,
                                onDownloadCode = onDownloadCode,
                            )
                        }
                    }
                }

                is MdBlock.BlockQuote -> {
                    val inline = remember(block.text, codeBg, primaryColor, mutedColor, openLink) {
                        parseInlineMarkdown(block.text, codeBg, primaryColor, mutedColor, openLink)
                    }
                    Text(
                        text = inline,
                        style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp),
                        color = mutedColor,
                        modifier = Modifier
                            .fillMaxWidth()
                            .drawBehind {
                                drawLine(
                                    color = quoteBarColor,
                                    start = Offset(4.dp.toPx(), 2.dp.toPx()),
                                    end = Offset(4.dp.toPx(), size.height - 2.dp.toPx()),
                                    strokeWidth = 3.dp.toPx(),
                                )
                            }
                            .padding(start = 14.dp, top = 2.dp, bottom = 2.dp),
                    )
                }

                is MdBlock.ListItem -> {
                    val inline = remember(block.text, codeBg, primaryColor, mutedColor, openLink) {
                        parseInlineMarkdown(block.text, codeBg, primaryColor, mutedColor, openLink)
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(start = (block.indent * 12).dp),
                    ) {
                        Text(
                            text = block.marker,
                            style = MaterialTheme.typography.bodyLarge,
                            color = mutedColor,
                        )
                        Text(
                            text = inline,
                            style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp),
                            color = textColor,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                is MdBlock.Table -> {
                    MarkdownTableCard(
                        rows = block.rows,
                        alignments = block.alignments,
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

                MdBlock.Divider -> {
                    HorizontalDivider(
                        color = quoteBarColor,
                        modifier = Modifier.padding(vertical = 4.dp),
                    )
                }
            }
        }
    }
}

internal typealias TableColumnAlign = MarkdownTableColumnAlign

internal fun splitTableRow(line: String): List<String> = splitTableRowImpl(line)

internal fun parseTableSeparator(line: String): List<TableColumnAlign>? = parseTableSeparatorImpl(line)

internal fun renderLatexToUnicode(raw: String): String = renderLatexToUnicodeImpl(raw)
