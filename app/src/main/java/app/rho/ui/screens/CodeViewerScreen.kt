package app.rho.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.WrapText
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboard
import app.rho.ui.components.ProvideQuoteTextContextMenu
import app.rho.ui.components.QuoteInterceptingClipboard
import app.rho.ui.components.copyPlainText
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.rho.core.protocol.WIDGET_FENCE_LANGUAGE
import app.rho.ui.LocalOverlayTransitionSettled
import app.rho.ui.components.QuoteTextToolbar
import app.rho.ui.components.SyntaxHighlighter
import app.rho.ui.components.extractHtmlTitle
import app.rho.ui.components.isHtmlCodeBlock
import app.rho.ui.components.previewIconFadeThroughTransform
import app.rho.ui.theme.LocalRhoIsDark
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class PreparedCode(
    val highlighted: AnnotatedString,
    val logicalLineStarts: IntArray,
)

private class GutterViewportHolder {
    var heightPx: Float = 0f
}

/**
 * Binary-searches the contiguous range of logical lines whose vertical bounds intersect
 * `[viewportTopPx, viewportBottomPx]`, keeping line-number measurement O(visible lines).
 */
internal fun findVisibleLogicalLineRange(
    lineCount: Int,
    viewportTopPx: Float,
    viewportBottomPx: Float,
    lineTopAt: (Int) -> Float,
    lineBottomAt: (Int) -> Float,
): IntRange {
    if (lineCount <= 0) return IntRange.EMPTY
    var lo = 0
    var hi = lineCount - 1
    var firstVisible = lineCount
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        if (lineBottomAt(mid) >= viewportTopPx) {
            firstVisible = mid
            hi = mid - 1
        } else {
            lo = mid + 1
        }
    }
    if (firstVisible >= lineCount) return IntRange.EMPTY

    lo = firstVisible
    hi = lineCount - 1
    var lastVisible = firstVisible
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        if (lineTopAt(mid) <= viewportBottomPx) {
            lastVisible = mid
            lo = mid + 1
        } else {
            hi = mid - 1
        }
    }
    return firstVisible..lastVisible
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CodeViewerScreen(
    code: String,
    language: String,
    onQuoteText: (String) -> Unit,
    onPreviewHtml: ((html: String, title: String) -> Unit)? = null,
    onPreviewWidget: ((code: String, title: String) -> Unit)? = null,
    onBack: () -> Unit,
) {
    val realClipboard = LocalClipboard.current
    val view = LocalView.current
    val snackbarHostState = remember { SnackbarHostState() }
    val isDark = LocalRhoIsDark.current

    var softWrap by remember { mutableStateOf(true) }
    var copied by remember { mutableStateOf(false) }
    val isWidget = remember(language) { language.trim().equals(WIDGET_FENCE_LANGUAGE, ignoreCase = true) }
    val isHtml = remember(language, code) { isHtmlCodeBlock(language, code) }
    val mountCode = LocalOverlayTransitionSettled.current
    var contentReady by remember(code, language) { mutableStateOf(false) }

    val prepared by produceState<PreparedCode?>(initialValue = null, key1 = code, key2 = language, key3 = isDark) {
        value = withContext(Dispatchers.Default) {
            val highlighted = SyntaxHighlighter.highlight(code, language, isDark)
            val starts = ArrayList<Int>()
            starts.add(0)
            for (i in code.indices) {
                if (code[i] == '\n') starts.add(i + 1)
            }
            PreparedCode(highlighted = highlighted, logicalLineStarts = starts.toIntArray())
        }
    }

    val interceptingClipboard = remember(realClipboard, onQuoteText) {
        QuoteInterceptingClipboard(realClipboard) { quoted ->
            onQuoteText(quoted)
        }
    }
    val quoteToolbar = remember(view, interceptingClipboard) {
        QuoteTextToolbar(view) { onCopyRequested ->
            interceptingClipboard.captureVia(onCopyRequested)
        }
    }
    DisposableEffect(quoteToolbar) {
        onDispose { quoteToolbar.hide() }
    }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = language.ifBlank { "code" },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = "返回",
                        )
                    }
                },
                actions = {
                    if (isWidget && onPreviewWidget != null) {
                        IconButton(
                            onClick = { onPreviewWidget(code, extractHtmlTitle(code, fallback = "交互演示")) },
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Visibility,
                                contentDescription = "预览交互演示",
                            )
                        }
                    } else if (isHtml && onPreviewHtml != null) {
                        IconButton(
                            onClick = { onPreviewHtml(code, extractHtmlTitle(code)) },
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Visibility,
                                contentDescription = "预览 HTML",
                            )
                        }
                    }
                    IconButton(
                        onClick = { softWrap = !softWrap },
                        colors = if (softWrap) {
                            IconButtonDefaults.iconButtonColors(
                                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        } else {
                            IconButtonDefaults.iconButtonColors(
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.WrapText,
                            contentDescription = if (softWrap) "切换为横向滚动" else "切换为自动换行",
                        )
                    }
                    IconButton(
                        onClick = {
                            realClipboard.copyPlainText(code)
                            copied = true
                        },
                    ) {
                        AnimatedContent(
                            targetState = copied,
                            transitionSpec = { previewIconFadeThroughTransform() },
                            label = "code_viewer_copy_icon",
                        ) { isCopied ->
                            Icon(
                                imageVector = if (isCopied) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
                                contentDescription = "复制代码",
                            )
                        }
                    }
                },
            )
        },
    ) { innerPadding ->
        val vScroll = rememberScrollState()
        val hScroll = rememberScrollState()
        FullCodeViewerBody(
            code = code,
            language = language,
            softWrap = softWrap,
            mountCode = mountCode,
            prepared = prepared,
            contentReady = contentReady,
            onContentReady = { contentReady = true },
            interceptingClipboard = interceptingClipboard,
            quoteToolbar = quoteToolbar,
            vScroll = vScroll,
            hScroll = hScroll,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        )
    }
}

@Composable
internal fun FullCodeViewerBody(
    code: String,
    language: String,
    softWrap: Boolean,
    mountCode: Boolean,
    prepared: PreparedCode?,
    contentReady: Boolean,
    onContentReady: () -> Unit,
    interceptingClipboard: QuoteInterceptingClipboard,
    quoteToolbar: QuoteTextToolbar,
    vScroll: androidx.compose.foundation.ScrollState,
    hScroll: androidx.compose.foundation.ScrollState,
    modifier: Modifier = Modifier,
) {
        val density = LocalDensity.current
        val textMeasurer = rememberTextMeasurer()
        val lineNumberColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
        val dividerColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
        val lineNumberStyle = remember(lineNumberColor) {
            TextStyle(
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                lineHeight = 20.sp,
                color = lineNumberColor,
            )
        }
        var codeLayoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }
        val viewportHolder = remember { GutterViewportHolder() }

        Box(
            modifier = modifier
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .onSizeChanged { viewportHolder.heightPx = it.height.toFloat() },
        ) {
            val currentPrepared = prepared
            if (mountCode && currentPrepared != null) {
                val logicalLineStarts = currentPrepared.logicalLineStarts
                val lineCount = logicalLineStarts.size
                val gutterWidthDp = remember(lineCount, lineNumberStyle, density) {
                    val widest = textMeasurer.measure(lineCount.toString(), style = lineNumberStyle).size.width
                    with(density) { widest.toDp() } + 10.dp
                }

                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(vScroll)
                        .padding(vertical = 14.dp),
                ) {
                    // Non-selectable line number gutter pinned on the left even during horizontal scroll.
                    DisableSelection {
                        val gutterHeightDp = with(density) { (codeLayoutResult?.size?.height ?: 0).toDp() }
                        Spacer(
                            modifier = Modifier
                                .padding(start = 10.dp)
                                .width(gutterWidthDp)
                                .height(gutterHeightDp)
                                .drawBehind {
                                    val layout = codeLayoutResult ?: return@drawBehind
                                    val textLen = layout.layoutInput.text.length
                                    val dividerX = size.width
                                    drawLine(
                                        color = dividerColor,
                                        start = Offset(dividerX, 0f),
                                        end = Offset(dividerX, layout.size.height.toFloat()),
                                        strokeWidth = 0.75.dp.toPx(),
                                    )
                                    val rightPad = 8.dp.toPx()
                                    val viewportHeight = viewportHolder.heightPx.takeIf { it > 0f } ?: 2400f
                                    val overscanPx = 240f
                                    val viewportTop = (vScroll.value - overscanPx).coerceAtLeast(0f)
                                    val viewportBottom = vScroll.value + viewportHeight + overscanPx
                                    val visibleRange = findVisibleLogicalLineRange(
                                        lineCount = logicalLineStarts.size,
                                        viewportTopPx = viewportTop,
                                        viewportBottomPx = viewportBottom,
                                        lineTopAt = { idx ->
                                            val startOffset = logicalLineStarts[idx].coerceIn(0, textLen)
                                            layout.getLineTop(layout.getLineForOffset(startOffset))
                                        },
                                        lineBottomAt = { idx ->
                                            val startOffset = logicalLineStarts[idx].coerceIn(0, textLen)
                                            layout.getLineBottom(layout.getLineForOffset(startOffset))
                                        },
                                    )
                                    for (idx in visibleRange) {
                                        val startOffset = logicalLineStarts[idx].coerceIn(0, textLen)
                                        val visualLine = layout.getLineForOffset(startOffset)
                                        val top = layout.getLineTop(visualLine)
                                        val bottom = layout.getLineBottom(visualLine)
                                        val measured = textMeasurer.measure(
                                            text = (idx + 1).toString(),
                                            style = lineNumberStyle,
                                        )
                                        val x = (dividerX - rightPad - measured.size.width).coerceAtLeast(0f)
                                        val y = top + (bottom - top - measured.size.height) / 2f
                                        drawText(
                                            textLayoutResult = measured,
                                            topLeft = Offset(x, y),
                                        )
                                    }
                                },
                        )
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .then(if (softWrap) Modifier else Modifier.horizontalScroll(hScroll))
                            .padding(start = 12.dp, end = 16.dp),
                    ) {
                        ProvideQuoteTextContextMenu(
                            interceptingClipboard = interceptingClipboard,
                        ) {
                            CompositionLocalProvider(LocalTextToolbar provides quoteToolbar) {
                            SelectionContainer {
                                Text(
                                    text = currentPrepared.highlighted,
                                    style = TextStyle(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 13.sp,
                                        lineHeight = 20.sp,
                                    ),
                                    softWrap = softWrap,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    onTextLayout = {
                                        codeLayoutResult = it
                                        onContentReady()
                                    },
                                    modifier = if (softWrap) Modifier.fillMaxWidth() else Modifier,
                                )
                            }
                            }
                        }
                    }
                }
            }

            AnimatedVisibility(
                visible = !contentReady,
                enter = fadeIn(tween(140)),
                exit = fadeOut(tween(160)),
                modifier = Modifier.fillMaxSize(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(32.dp), strokeWidth = 3.dp)
                    Text(
                        text = "正在加载代码…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
}

@Composable
internal fun rememberPreparedCode(
    code: String,
    language: String,
    isDark: Boolean,
): PreparedCode? {
    val prepared by produceState<PreparedCode?>(initialValue = null, key1 = code, key2 = language, key3 = isDark) {
        value = withContext(Dispatchers.Default) {
            val highlighted = SyntaxHighlighter.highlight(code, language, isDark)
            val starts = ArrayList<Int>()
            starts.add(0)
            for (i in code.indices) {
                if (code[i] == '\n') starts.add(i + 1)
            }
            PreparedCode(highlighted = highlighted, logicalLineStarts = starts.toIntArray())
        }
    }
    return prepared
}
