package app.rho.ui.components.markdown

import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.LruCache
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalConfiguration
import app.rho.ui.components.copyPlainText
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.rho.ui.components.PREVIEW_COLOR_ANIM_SPEC
import app.rho.ui.components.PREVIEW_UNDERLAY_HOLD_MS
import app.rho.ui.components.SyntaxHighlighter
import app.rho.ui.components.extractHtmlTitle
import app.rho.ui.components.isHtmlCodeBlock
import app.rho.ui.components.previewFadeThroughContentTransform
import app.rho.ui.components.previewFadeThroughEnter
import app.rho.ui.components.previewFadeThroughExit
import app.rho.ui.components.previewIconFadeThroughTransform
import app.rho.ui.components.previewToolbarActionEnter
import app.rho.ui.components.previewToolbarActionExit
import app.rho.ui.components.widget.CachedWidgetSnapshot
import app.rho.ui.components.widget.LiveWidgetWebViewHost
import app.rho.ui.components.widget.LocalWidgetWebViewPool
import app.rho.ui.components.widget.buildWidgetSnapshotKey
import app.rho.ui.components.widget.rememberWidgetThemeTokens
import com.caverock.androidsvg.SVG
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private const val CODE_FONT_SIZE_SP = 13
private const val CODE_LINE_HEIGHT_SP = 19
private const val CODE_MAX_VISIBLE_LINES = 10
private val CODE_BODY_PADDING = 12.dp
private val CODE_UNIFIED_TOP_PADDING = 4.dp
private const val SVG_CACHE_MAX_BYTES = 16 * 1024 * 1024 // 16 MiB cap
private const val MAX_SVG_HEIGHT_DP = 600
private const val MAX_SVG_WEBVIEW_HEIGHT_DP = MAX_SVG_HEIGHT_DP + 40

// Unified Atom One Dark surface for all inline fenced code blocks regardless of app theme.
internal val CODE_BLOCK_DARK_BG = Color(0xFF282C34)
internal val CODE_BLOCK_DARK_TEXT = Color(0xFFABB2BF)
internal val CODE_BLOCK_DARK_MUTED = Color(0xFF8E95A4)
internal val CODE_BLOCK_DARK_SCROLLBAR = Color(0x4DABB2BF)

private fun Modifier.verticalScrollbar(
    scrollState: ScrollState,
    color: Color,
): Modifier = drawWithContent {
    drawContent()
    val maxScroll = scrollState.maxValue
    if (maxScroll <= 0) return@drawWithContent
    val viewportHeight = size.height
    val inset = 6.dp.toPx()
    val trackHeight = (viewportHeight - inset * 2).coerceAtLeast(1f)
    val contentHeight = viewportHeight + maxScroll.toFloat()
    val thumbHeight = (trackHeight * (viewportHeight / contentHeight)).coerceIn(20.dp.toPx(), trackHeight)
    val fraction = scrollState.value.toFloat() / maxScroll.toFloat()
    val thumbTop = inset + (trackHeight - thumbHeight) * fraction
    val barWidth = 3.dp.toPx()
    drawRoundRect(
        color = color,
        topLeft = Offset(size.width - barWidth - 3.dp.toPx(), thumbTop),
        size = Size(barWidth, thumbHeight),
        cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
    )
}

private fun countCodeLines(code: String): Int {
    if (code.isEmpty()) return 0
    var count = 1
    for (ch in code) {
        if (ch == '\n') count++
    }
    return count
}

@Composable
internal fun CodeStreamingBadge(
    lineCount: Int,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.padding(end = 8.dp),
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(12.dp),
            strokeWidth = 1.6.dp,
            color = tint,
        )
        Text(
            text = "生成中 · $lineCount 行",
            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
            color = tint,
            maxLines = 1,
        )
    }
}

@Composable
internal fun ScrollableCodeBody(
    code: String,
    language: String,
    isDark: Boolean = true,
    isStreaming: Boolean = false,
    textColor: Color = CODE_BLOCK_DARK_TEXT,
    scrollbarColor: Color = CODE_BLOCK_DARK_SCROLLBAR,
    fadeColor: Color? = null,
    topPadding: Dp = CODE_BODY_PADDING,
    onOverflowChanged: ((Boolean) -> Unit)? = null,
) {
    val cachedHighlight = remember(code, language, isDark) {
        SyntaxHighlighter.getCached(code, language, isDark)
    }
    val highlighted by produceState(
        initialValue = cachedHighlight ?: AnnotatedString(code),
        key1 = code,
        key2 = language,
        key3 = isDark,
    ) {
        if (cachedHighlight != null) {
            value = cachedHighlight
            return@produceState
        }
        value = withContext(Dispatchers.Default) {
            SyntaxHighlighter.highlight(code, language, isDark)
        }
    }
    val density = LocalDensity.current
    val fallbackMaxViewportHeight = remember(density) {
        with(density) { (CODE_LINE_HEIGHT_SP * (CODE_MAX_VISIBLE_LINES + 0.5f)).sp.toDp() }
    }
    var measuredPeekHeightPx by remember { mutableIntStateOf(0) }
    val isOverflowing = measuredPeekHeightPx > 0
    val maxViewportHeight = if (isOverflowing) {
        with(density) { measuredPeekHeightPx.toDp() }
    } else {
        fallbackMaxViewportHeight
    }
    val vScroll = rememberScrollState()
    val hScroll = rememberScrollState()
    var followBottom by remember { mutableStateOf(true) }
    var wasStreaming by remember { mutableStateOf(isStreaming) }
    var userScrolledWhileStreaming by remember { mutableStateOf(false) }

    LaunchedEffect(vScroll, isStreaming) {
        if (!isStreaming) return@LaunchedEffect
        snapshotFlow { Triple(vScroll.isScrollInProgress, vScroll.value, vScroll.maxValue) }
            .collect { (inProgress, value, maxVal) ->
                if (inProgress && value < maxVal) {
                    followBottom = false
                    userScrolledWhileStreaming = true
                }
            }
    }

    LaunchedEffect(isStreaming, vScroll.maxValue, followBottom) {
        if (isStreaming && followBottom && !vScroll.isScrollInProgress && vScroll.maxValue > 0 && vScroll.value != vScroll.maxValue) {
            vScroll.scrollTo(vScroll.maxValue)
        }
    }

    LaunchedEffect(isStreaming) {
        val finishedStreaming = wasStreaming && !isStreaming
        wasStreaming = isStreaming
        if (isStreaming) return@LaunchedEffect
        if (finishedStreaming && !userScrolledWhileStreaming && vScroll.value > 0) {
            vScroll.animateScrollTo(0)
        }
        userScrolledWhileStreaming = false
        followBottom = true
    }

    val currentOnOverflowChanged by rememberUpdatedState(onOverflowChanged)
    val updatePeekHeight: (Int) -> Unit = remember {
        { targetPx ->
            if (measuredPeekHeightPx != targetPx) {
                val wasOverflowing = measuredPeekHeightPx > 0
                measuredPeekHeightPx = targetPx
                val nowOverflowing = targetPx > 0
                if (wasOverflowing != nowOverflowing) {
                    currentOnOverflowChanged?.invoke(nowOverflowing)
                }
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScrollbar(vScroll, scrollbarColor),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = topPadding, bottom = CODE_BODY_PADDING)
                .heightIn(max = maxViewportHeight)
                .verticalScroll(vScroll, enabled = isOverflowing)
                .horizontalScroll(hScroll)
                .padding(horizontal = CODE_BODY_PADDING),
        ) {
            if (isStreaming) {
                CodeBodyText(
                    highlighted = highlighted,
                    textColor = textColor,
                    onMeasuredPeekHeightPx = updatePeekHeight,
                )
            } else {
                SelectionContainer {
                    CodeBodyText(
                        highlighted = highlighted,
                        textColor = textColor,
                        onMeasuredPeekHeightPx = updatePeekHeight,
                    )
                }
            }
        }
        if (fadeColor != null && isOverflowing && vScroll.value < vScroll.maxValue) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(24.dp)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, fadeColor),
                        ),
                    ),
            )
        }
    }
}

@Composable
private fun CodeBodyText(
    highlighted: AnnotatedString,
    textColor: Color,
    onMeasuredPeekHeightPx: (Int) -> Unit,
) {
    Text(
        text = highlighted,
        style = TextStyle(
            fontFamily = FontFamily.Monospace,
            fontSize = CODE_FONT_SIZE_SP.sp,
            lineHeight = CODE_LINE_HEIGHT_SP.sp,
        ),
        softWrap = false,
        color = textColor,
        onTextLayout = { layout ->
            val targetPx = if (layout.lineCount > CODE_MAX_VISIBLE_LINES) {
                val lineTop = layout.getLineTop(CODE_MAX_VISIBLE_LINES)
                val lineBottom = layout.getLineBottom(CODE_MAX_VISIBLE_LINES)
                ((lineTop + lineBottom) * 0.5f).roundToInt()
            } else {
                0
            }
            onMeasuredPeekHeightPx(targetPx)
        },
    )
}

@Composable
internal fun CodeBlockCard(
    language: String,
    code: String,
    isStreaming: Boolean = false,
    headerColor: Color,
    bodyColor: Color,
    onPreviewHtml: ((html: String, title: String) -> Unit)? = null,
    onOpenHtmlCode: ((html: String, title: String) -> Unit)? = null,
    onOpenCodeViewer: ((code: String, language: String) -> Unit)? = null,
) {
    val clipboard = LocalClipboard.current
    var copied by remember { mutableStateOf(false) }
    var isBodyOverflowing by remember { mutableStateOf(false) }
    val isHtml = remember(language, code) { isHtmlCodeBlock(language, code) }
    val lineCount = remember(code) { countCodeLines(code) }
    val showOpenInNew = lineCount > CODE_MAX_VISIBLE_LINES || isBodyOverflowing

    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = CODE_BLOCK_DARK_BG,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 32.dp)
                    .padding(start = 12.dp, end = 4.dp, top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = language.ifBlank { "code" },
                    style = MaterialTheme.typography.labelSmall,
                    color = CODE_BLOCK_DARK_MUTED,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (isStreaming) {
                    CodeStreamingBadge(lineCount = lineCount, tint = CODE_BLOCK_DARK_MUTED)
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (isHtml && onPreviewHtml != null) {
                            IconButton(
                                onClick = { onPreviewHtml(code, extractHtmlTitle(code)) },
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Visibility,
                                    contentDescription = "预览",
                                    modifier = Modifier.size(15.dp),
                                    tint = CODE_BLOCK_DARK_MUTED,
                                )
                            }
                            if (onOpenHtmlCode != null) {
                                IconButton(
                                    onClick = { onOpenHtmlCode(code, extractHtmlTitle(code)) },
                                    modifier = Modifier.size(28.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Code,
                                        contentDescription = "全屏查看代码",
                                        modifier = Modifier.size(15.dp),
                                        tint = CODE_BLOCK_DARK_MUTED,
                                    )
                                }
                            }
                        } else {
                            val openViewer = onOpenCodeViewer
                            if (openViewer != null && showOpenInNew) {
                                IconButton(
                                    onClick = { openViewer(code, language) },
                                    modifier = Modifier.size(28.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                                        contentDescription = "在新页面打开",
                                        modifier = Modifier.size(15.dp),
                                        tint = CODE_BLOCK_DARK_MUTED,
                                    )
                                }
                            }
                        }
                        IconButton(
                            onClick = {
                                clipboard.copyPlainText(code)
                                copied = true
                            },
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(
                                imageVector = if (copied) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
                                contentDescription = "复制代码",
                                modifier = Modifier.size(15.dp),
                                tint = CODE_BLOCK_DARK_MUTED,
                            )
                        }
                    }
                }
            }
            val handleOverflowChanged = remember { { overflowing: Boolean -> isBodyOverflowing = overflowing } }
            ScrollableCodeBody(
                code = code,
                language = language,
                isDark = true,
                isStreaming = isStreaming,
                fadeColor = CODE_BLOCK_DARK_BG,
                topPadding = CODE_UNIFIED_TOP_PADDING,
                onOverflowChanged = handleOverflowChanged,
            )
        }
    }
}

@Composable
internal fun SvgCodeBlockCard(
    code: String,
    svgKey: String = remember(code) { "svg:${code.hashCode()}" },
    isStreaming: Boolean = false,
    headerColor: Color,
    bodyColor: Color,
    onOpenCodeViewer: ((code: String, language: String) -> Unit)? = null,
) {
    val clipboard = LocalClipboard.current
    val pool = LocalWidgetWebViewPool.current
    var copied by remember { mutableStateOf(false) }
    var showSource by remember { mutableStateOf(false) }
    val lineCount = remember(code, isStreaming) { if (isStreaming) countCodeLines(code) else 0 }

    val isCompleteSvg = remember(code) {
        val trimmed = code.trim()
        trimmed.contains("<svg", ignoreCase = true) && trimmed.contains("</svg>", ignoreCase = true)
    }
    val animated = remember(code, isCompleteSvg) { isCompleteSvg && isAnimatedSvg(code) }

    val cachedImmediately = remember(code, isCompleteSvg, animated) {
        if (isCompleteSvg && !animated) SVG_IMAGE_CACHE.get(code) else null
    }
    val renderResult by produceState<SvgRenderState>(
        initialValue = when {
            !isCompleteSvg -> SvgRenderState.Streaming
            animated -> if (pool != null) SvgRenderState.WebViewFallback(animated = true) else SvgRenderState.Failed
            cachedImmediately != null -> SvgRenderState.Ready(cachedImmediately)
            else -> SvgRenderState.Streaming
        },
        key1 = code,
        key2 = isCompleteSvg,
        key3 = animated,
    ) {
        if (!isCompleteSvg) {
            value = SvgRenderState.Streaming
            return@produceState
        }
        if (animated) {
            value = if (pool != null) SvgRenderState.WebViewFallback(animated = true) else SvgRenderState.Failed
            return@produceState
        }
        SVG_IMAGE_CACHE.get(code)?.let {
            value = SvgRenderState.Ready(it)
            return@produceState
        }
        val rendered = withContext(Dispatchers.Default) { renderSvgToCachedImage(code) }
        if (rendered != null) {
            SVG_IMAGE_CACHE.put(code, rendered)
            value = SvgRenderState.Ready(rendered)
        } else {
            value = if (pool != null) SvgRenderState.WebViewFallback(animated = false) else SvgRenderState.Failed
        }
    }
    val renderedImage = (renderResult as? SvgRenderState.Ready)?.image
    val webViewFallback = renderResult as? SvgRenderState.WebViewFallback
    val renderFailed = renderResult is SvgRenderState.Failed

    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }

    val modeState = when {
        showSource || renderFailed -> "source"
        webViewFallback != null -> "webview"
        renderedImage != null -> "preview"
        else -> "rendering"
    }

    val isNativePreview = modeState == "preview" || modeState == "webview"
    val isDarkSource = modeState == "source"
    val targetContainerColor = when {
        isNativePreview -> Color.Transparent
        isDarkSource -> CODE_BLOCK_DARK_BG
        else -> bodyColor
    }
    val targetToolbarColor = if (isNativePreview || isDarkSource) Color.Transparent else headerColor
    val targetIconTint = when {
        isDarkSource -> CODE_BLOCK_DARK_MUTED
        isNativePreview -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val containerColor by animateColorAsState(
        targetValue = targetContainerColor,
        animationSpec = PREVIEW_COLOR_ANIM_SPEC,
        label = "svg_container_color",
    )
    val toolbarColor by animateColorAsState(
        targetValue = targetToolbarColor,
        animationSpec = PREVIEW_COLOR_ANIM_SPEC,
        label = "svg_toolbar_color",
    )
    val iconTint by animateColorAsState(
        targetValue = targetIconTint,
        animationSpec = PREVIEW_COLOR_ANIM_SPEC,
        label = "svg_icon_tint",
    )

    val chatSurface = MaterialTheme.colorScheme.surface
    val svgThemeTokens = rememberWidgetThemeTokens(bgOverride = chatSurface)
    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val svgWrappedHtml = remember(code, webViewFallback != null) {
        if (webViewFallback != null) wrapSvgForWebView(code) else ""
    }
    val svgSnapshotKey = remember(svgWrappedHtml, svgThemeTokens.isDark, screenWidthDp) {
        if (svgWrappedHtml.isNotEmpty()) {
            buildWidgetSnapshotKey(code = svgWrappedHtml, isDark = svgThemeTokens.isDark, widthDp = screenWidthDp)
        } else {
            ""
        }
    }
    val webViewSnapshot = remember(pool?.snapshotVersion, svgSnapshotKey) {
        if (pool != null && svgSnapshotKey.isNotEmpty()) pool.getSnapshot(svgSnapshotKey) else null
    }
    var keepWebViewUnderlay by remember(svgKey) { mutableStateOf(false) }
    LaunchedEffect(showSource, webViewFallback != null) {
        if (showSource && webViewFallback != null) {
            keepWebViewUnderlay = true
            delay(PREVIEW_UNDERLAY_HOLD_MS)
            keepWebViewUnderlay = false
        } else {
            keepWebViewUnderlay = false
        }
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = containerColor,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = if (isNativePreview) 28.dp else 36.dp)
                    .background(toolbarColor)
                    .padding(
                        start = if (isNativePreview) 2.dp else 12.dp,
                        end = if (isNativePreview) 0.dp else 4.dp,
                        top = if (isNativePreview) 0.dp else 2.dp,
                        bottom = if (isNativePreview) 2.dp else 2.dp,
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = if (isStreaming) {
                        "svg"
                    } else {
                        when (modeState) {
                            "preview", "webview" -> "SVG"
                            "rendering" -> "svg · 绘制中"
                            else -> if (renderFailed) "svg · 源码" else "svg"
                        }
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = iconTint,
                )
                if (isStreaming) {
                    CodeStreamingBadge(lineCount = lineCount)
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (!renderFailed) {
                            IconButton(
                                onClick = {
                                    if (!showSource && webViewFallback != null && svgSnapshotKey.isNotEmpty()) {
                                        pool?.captureCurrentSnapshot(svgKey, svgSnapshotKey)
                                    }
                                    showSource = !showSource
                                },
                                modifier = Modifier.size(if (isNativePreview) 28.dp else 32.dp),
                            ) {
                                AnimatedContent(
                                    targetState = showSource,
                                    transitionSpec = { previewIconFadeThroughTransform() },
                                    label = "svg_toggle_icon",
                                ) { inSource ->
                                    Icon(
                                        imageVector = if (inSource) Icons.Outlined.Image else Icons.Outlined.Code,
                                        contentDescription = if (inSource) "返回绘图" else "查看源码",
                                        modifier = Modifier.size(15.dp),
                                        tint = iconTint,
                                    )
                                }
                            }
                        }
                        AnimatedVisibility(
                            visible = showSource && onOpenCodeViewer != null,
                            enter = previewToolbarActionEnter(),
                            exit = previewToolbarActionExit(),
                        ) {
                            IconButton(
                                onClick = { onOpenCodeViewer?.invoke(code, "svg") },
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                                    contentDescription = "在新页面打开",
                                    modifier = Modifier.size(16.dp),
                                    tint = iconTint,
                                )
                            }
                        }
                        AnimatedVisibility(
                            visible = isDarkSource,
                            enter = previewToolbarActionEnter(),
                            exit = previewToolbarActionExit(),
                        ) {
                            IconButton(
                                onClick = {
                                    clipboard.copyPlainText(code)
                                    copied = true
                                },
                                modifier = Modifier.size(32.dp),
                            ) {
                                AnimatedContent(
                                    targetState = copied,
                                    transitionSpec = { previewIconFadeThroughTransform() },
                                    label = "svg_copy_icon",
                                ) { isCopied ->
                                    Icon(
                                        imageVector = if (isCopied) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
                                        contentDescription = "复制 SVG",
                                        modifier = Modifier.size(15.dp),
                                        tint = iconTint,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (webViewFallback != null && pool != null) {
                // Keep AndroidView outside AnimatedContent to avoid detaching WebView mid-transition;
                // fade-through the source overlay cleanly over the preview / captured snapshot.
                Box(modifier = Modifier.fillMaxWidth()) {
                    if (!showSource) {
                        SvgWebViewPreview(
                            svgKey = svgKey,
                            wrappedHtml = svgWrappedHtml,
                            snapshotKey = svgSnapshotKey,
                            themeTokens = svgThemeTokens,
                            chatSurface = chatSurface,
                            animated = webViewFallback.animated,
                            pool = pool,
                            onFallbackToSource = { showSource = true },
                        )
                    } else if (keepWebViewUnderlay && webViewSnapshot != null) {
                        Image(
                            bitmap = webViewSnapshot.imageBitmap,
                            contentDescription = null,
                            contentScale = ContentScale.FillWidth,
                            alignment = Alignment.TopCenter,
                            modifier = Modifier.matchParentSize(),
                        )
                    }

                    androidx.compose.animation.AnimatedVisibility(
                        visible = showSource,
                        enter = previewFadeThroughEnter(),
                        exit = previewFadeThroughExit(),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(CODE_BLOCK_DARK_BG),
                        ) {
                            ScrollableCodeBody(
                                code = code,
                                language = "svg",
                                isDark = true,
                                isStreaming = isStreaming,
                                fadeColor = CODE_BLOCK_DARK_BG,
                                topPadding = CODE_UNIFIED_TOP_PADDING,
                            )
                        }
                    }
                }
            } else {
                AnimatedContent(
                    targetState = modeState,
                    transitionSpec = { previewFadeThroughContentTransform() },
                    label = "svg_block_state",
                ) { state ->
                    when (state) {
                        "preview" -> {
                            val img = renderedImage ?: return@AnimatedContent
                            val aspect = (img.widthPx.toFloat() / img.heightPx.coerceAtLeast(1).toFloat())
                                .coerceIn(0.4f, 3.0f)
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = Color.White,
                                border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Image(
                                        bitmap = img.imageBitmap,
                                        contentDescription = "SVG 渲染图",
                                        contentScale = ContentScale.Fit,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .aspectRatio(aspect)
                                            .heightIn(max = MAX_SVG_HEIGHT_DP.dp),
                                    )
                                }
                            }
                        }

                        "rendering" -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(168.dp)
                                    .padding(16.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(24.dp),
                                        strokeWidth = 2.2.dp,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                    Text(
                                        text = "正在绘制 SVG…",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }

                        else -> {
                            ScrollableCodeBody(
                                code = code,
                                language = "svg",
                                isDark = true,
                                isStreaming = isStreaming,
                                fadeColor = CODE_BLOCK_DARK_BG,
                                topPadding = CODE_UNIFIED_TOP_PADDING,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SvgWebViewPreview(
    svgKey: String,
    wrappedHtml: String,
    snapshotKey: String,
    themeTokens: app.rho.ui.components.widget.WidgetThemeTokens,
    chatSurface: Color,
    animated: Boolean,
    pool: app.rho.ui.components.widget.WidgetWebViewPool,
    onFallbackToSource: () -> Unit,
) {
    var diskSnapshot by remember(snapshotKey) { mutableStateOf<CachedWidgetSnapshot?>(null) }
    var diskLookupDone by remember(snapshotKey) { mutableStateOf(false) }
    var contentHeightDp by remember(svgKey) { mutableIntStateOf(200) }
    var loadFailed by remember(svgKey) { mutableStateOf(false) }

    val isActive by remember(pool, svgKey) {
        derivedStateOf { pool.isWidgetActive(svgKey) }
    }
    val snapshot = remember(pool.snapshotVersion, snapshotKey, diskSnapshot) {
        pool.getSnapshot(snapshotKey) ?: diskSnapshot
    }

    LaunchedEffect(snapshot) {
        val snap = snapshot ?: return@LaunchedEffect
        val clamped = snap.contentHeightDp.coerceIn(80, MAX_SVG_WEBVIEW_HEIGHT_DP)
        if (clamped != contentHeightDp && !isActive) {
            contentHeightDp = clamped
        }
    }

    LaunchedEffect(svgKey, snapshotKey) {
        val cached = pool.loadDiskSnapshotIfMissing(snapshotKey)
        if (cached != null && diskSnapshot == null) {
            diskSnapshot = cached
        }
        diskLookupDone = true
    }

    val needsWebViewCandidate = animated || (diskLookupDone && snapshot == null)
    DisposableEffect(pool, svgKey, animated, needsWebViewCandidate) {
        if (needsWebViewCandidate) {
            pool.registerCandidate(svgKey, keepLive = animated)
        }
        onDispose {
            pool.unregisterCandidate(svgKey)
        }
    }

    LaunchedEffect(loadFailed) {
        if (loadFailed) onFallbackToSource()
    }

    Box(modifier = Modifier.fillMaxWidth()) {
        when {
            isActive -> LiveWidgetWebViewHost(
                widgetKey = svgKey,
                snapshotKey = snapshotKey,
                code = wrappedHtml,
                reloadNonce = 0,
                themeTokens = themeTokens,
                bodyColor = chatSurface,
                heightDp = contentHeightDp,
                fallbackSnapshot = snapshot,
                pool = pool,
                onHeightDpChanged = { nextDp ->
                    val clamped = nextDp.coerceIn(80, MAX_SVG_WEBVIEW_HEIGHT_DP)
                    if (clamped != contentHeightDp) contentHeightDp = clamped
                },
                onScriptError = { loadFailed = true },
            )

            snapshot != null -> {
                val snapHeight = snapshot.contentHeightDp.coerceIn(80, MAX_SVG_WEBVIEW_HEIGHT_DP)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(snapHeight.dp)
                        .then(
                            if (animated) {
                                Modifier.clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                ) { pool.requestActivate(svgKey) }
                            } else {
                                Modifier
                            },
                        ),
                ) {
                    Image(
                        bitmap = snapshot.imageBitmap,
                        contentDescription = "SVG 渲染图",
                        contentScale = ContentScale.FillWidth,
                        alignment = Alignment.TopCenter,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }

            else -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(168.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(22.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}

private data class CachedSvgImage(
    val imageBitmap: ImageBitmap,
    val widthPx: Int,
    val heightPx: Int,
    val byteCount: Int,
)

private sealed interface SvgRenderState {
    data object Streaming : SvgRenderState
    data class Ready(val image: CachedSvgImage) : SvgRenderState
    data class WebViewFallback(val animated: Boolean) : SvgRenderState
    data object Failed : SvgRenderState
}

private val SVG_IMAGE_CACHE = object : LruCache<String, CachedSvgImage>(SVG_CACHE_MAX_BYTES) {
    override fun sizeOf(key: String, value: CachedSvgImage): Int = value.byteCount.coerceAtLeast(1)
}

private val SVG_ORIENT_AUTO_REVERSE_RE = Regex(
    """\borient\s*=\s*(["'])auto-start-reverse\1""",
    RegexOption.IGNORE_CASE,
)
private val SVG_ANIMATION_RE = Regex(
    """<\s*(animate|animateTransform|animateMotion|set)\b|@keyframes\b|\banimation(?:-name)?\s*:""",
    RegexOption.IGNORE_CASE,
)
private val SVG_SCRIPT_TAG_RE = Regex(
    """<\s*script\b[^>]*>[\s\S]*?<\s*/\s*script\s*>""",
    RegexOption.IGNORE_CASE,
)

internal fun isAnimatedSvg(svgSource: String): Boolean = SVG_ANIMATION_RE.containsMatchIn(svgSource)

internal fun wrapSvgForWebView(svgSource: String): String {
    val sanitized = SVG_SCRIPT_TAG_RE.replace(svgSource, "")
    return """
        <style>
        .rho-svg-card {
          background: #ffffff;
          border: 1px solid var(--border);
          border-radius: 12px;
          padding: 12px;
          display: flex;
          align-items: center;
          justify-content: center;
        }
        .rho-svg-card > svg {
          width: 100%;
          height: auto;
          max-height: ${MAX_SVG_HEIGHT_DP}px;
          display: block;
        }
        </style>
        <div class="rho-svg-card">$sanitized</div>
    """.trimIndent()
}

private fun normalizeSvgForAndroidSvg(svgSource: String): String =
    SVG_ORIENT_AUTO_REVERSE_RE.replace(svgSource, """orient="auto"""")

private fun renderSvgToCachedImage(svgSource: String, maxSizePx: Int = 960): CachedSvgImage? = runCatching {
    val svg = SVG.getFromString(normalizeSvgForAndroidSvg(svgSource))
    val vb = svg.documentViewBox
    val natW = when {
        svg.documentWidth > 0f -> svg.documentWidth
        vb != null && vb.width() > 0f -> vb.width()
        else -> 320f
    }
    val natH = when {
        svg.documentHeight > 0f -> svg.documentHeight
        vb != null && vb.height() > 0f -> vb.height()
        else -> 320f
    }
    val scale = (maxSizePx / maxOf(natW, natH)).coerceIn(0.5f, 16f)
    val width = (natW * scale).toInt().coerceIn(64, maxSizePx)
    val height = (natH * scale).toInt().coerceIn(64, maxSizePx)

    svg.setDocumentWidth(width.toFloat())
    svg.setDocumentHeight(height.toFloat())

    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    svg.renderToCanvas(canvas)
    CachedSvgImage(
        imageBitmap = bitmap.asImageBitmap(),
        widthPx = width,
        heightPx = height,
        byteCount = bitmap.allocationByteCount,
    )
}.getOrNull()
