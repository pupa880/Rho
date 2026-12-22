package app.rho.ui.components.markdown

import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.LruCache
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.rho.ui.components.SyntaxHighlighter
import app.rho.ui.components.extractHtmlTitle
import app.rho.ui.components.isHtmlCodeBlock
import app.rho.ui.theme.LocalRhoIsDark
import com.caverock.androidsvg.SVG
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private const val CODE_FONT_SIZE_SP = 13
private const val CODE_LINE_HEIGHT_SP = 19
private const val CODE_MAX_VISIBLE_LINES = 10
private val CODE_BODY_PADDING = 12.dp
private const val SVG_CACHE_MAX_BYTES = 16 * 1024 * 1024 // 16 MiB cap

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
private fun CodeStreamingBadge(lineCount: Int) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.padding(end = 8.dp),
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(12.dp),
            strokeWidth = 1.6.dp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = "生成中 · $lineCount 行",
            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

@Composable
internal fun ScrollableCodeBody(
    code: String,
    language: String,
    isDark: Boolean,
    isStreaming: Boolean = false,
    onOpenCodeViewer: ((code: String, language: String) -> Unit)? = null,
) {
    val highlighted = remember(code, language, isDark) {
        SyntaxHighlighter.highlight(code, language, isDark)
    }
    val density = LocalDensity.current
    val fallbackMaxViewportHeight = remember(density) {
        with(density) { (CODE_LINE_HEIGHT_SP * (CODE_MAX_VISIBLE_LINES + 0.5f)).sp.toDp() }
    }
    var measuredPeekHeightPx by remember { mutableIntStateOf(0) }
    val maxViewportHeight = if (measuredPeekHeightPx > 0) {
        with(density) { measuredPeekHeightPx.toDp() }
    } else {
        fallbackMaxViewportHeight
    }
    val vScroll = rememberScrollState()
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

    val scrollbarColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.28f)
    var showOpenMenu by remember { mutableStateOf(false) }
    var pressOffsetPx by remember { mutableStateOf(IntOffset.Zero) }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScrollbar(vScroll, scrollbarColor)
            .then(
                if (onOpenCodeViewer != null) {
                    Modifier.pointerInput(code, language) {
                        detectTapGestures(
                            onLongPress = { pos ->
                                pressOffsetPx = IntOffset(pos.x.roundToInt(), pos.y.roundToInt())
                                showOpenMenu = true
                            },
                        )
                    }
                } else {
                    Modifier
                }
            ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = CODE_BODY_PADDING)
                .heightIn(max = maxViewportHeight)
                .verticalScroll(vScroll)
                .padding(horizontal = CODE_BODY_PADDING),
        ) {
            Text(
                text = highlighted,
                style = TextStyle(
                    fontFamily = FontFamily.Monospace,
                    fontSize = CODE_FONT_SIZE_SP.sp,
                    lineHeight = CODE_LINE_HEIGHT_SP.sp,
                ),
                softWrap = true,
                color = MaterialTheme.colorScheme.onSurface,
                onTextLayout = { layout ->
                    val targetPx = if (layout.lineCount > CODE_MAX_VISIBLE_LINES) {
                        val lineTop = layout.getLineTop(CODE_MAX_VISIBLE_LINES)
                        val lineBottom = layout.getLineBottom(CODE_MAX_VISIBLE_LINES)
                        ((lineTop + lineBottom) * 0.5f).roundToInt()
                    } else {
                        0
                    }
                    if (measuredPeekHeightPx != targetPx) {
                        measuredPeekHeightPx = targetPx
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (onOpenCodeViewer != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .offset { pressOffsetPx }
                    .size(0.dp),
            ) {
                DropdownMenu(
                    expanded = showOpenMenu,
                    onDismissRequest = { showOpenMenu = false },
                ) {
                    DropdownMenuItem(
                        text = { Text("在新页面打开") },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        onClick = {
                            showOpenMenu = false
                            onOpenCodeViewer(code, language)
                        },
                    )
                }
            }
        }
    }
}

@Composable
internal fun CodeBlockCard(
    language: String,
    code: String,
    isStreaming: Boolean = false,
    headerColor: Color,
    bodyColor: Color,
    onPreviewHtml: ((html: String, title: String) -> Unit)? = null,
    onOpenCodeViewer: ((code: String, language: String) -> Unit)? = null,
    onDownloadCode: ((code: String, language: String, onDone: ((Boolean) -> Unit)?) -> Unit)? = null,
) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    var downloaded by remember { mutableStateOf(false) }
    val isHtml = remember(language, code) { isHtmlCodeBlock(language, code) }
    val lineCount = remember(code, isStreaming) { if (isStreaming) countCodeLines(code) else 0 }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }

    LaunchedEffect(downloaded) {
        if (downloaded) {
            delay(1500)
            downloaded = false
        }
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = bodyColor,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 36.dp)
                    .background(headerColor)
                    .padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = language.ifBlank { "code" },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (isStreaming) {
                    CodeStreamingBadge(lineCount = lineCount)
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (isHtml && onPreviewHtml != null) {
                            TextButton(
                                onClick = { onPreviewHtml(code, extractHtmlTitle(code)) },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                modifier = Modifier.height(30.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Visibility,
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp),
                                )
                                Text(
                                    text = "预览",
                                    style = MaterialTheme.typography.labelMedium,
                                    modifier = Modifier.padding(start = 4.dp),
                                )
                            }
                        }
                        if (onOpenCodeViewer != null) {
                            IconButton(
                                onClick = { onOpenCodeViewer(code, language) },
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                                    contentDescription = "在新页面打开",
                                    modifier = Modifier.size(16.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        if (onDownloadCode != null) {
                            IconButton(
                                onClick = {
                                    onDownloadCode(code, language.ifBlank { if (isHtml) "html" else "txt" }) { ok ->
                                        if (ok) downloaded = true
                                    }
                                },
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(
                                    imageVector = if (downloaded) Icons.Outlined.Check else Icons.Outlined.Download,
                                    contentDescription = "下载代码",
                                    modifier = Modifier.size(16.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        IconButton(
                            onClick = {
                                clipboard.setText(AnnotatedString(code))
                                copied = true
                            },
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(
                                imageVector = if (copied) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
                                contentDescription = "复制代码",
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            val isDark = LocalRhoIsDark.current
            ScrollableCodeBody(
                code = code,
                language = language,
                isDark = isDark,
                isStreaming = isStreaming,
                onOpenCodeViewer = if (isStreaming) null else onOpenCodeViewer,
            )
        }
    }
}

@Composable
internal fun SvgCodeBlockCard(
    code: String,
    isStreaming: Boolean = false,
    headerColor: Color,
    bodyColor: Color,
    onOpenCodeViewer: ((code: String, language: String) -> Unit)? = null,
    onDownloadCode: ((code: String, language: String, onDone: ((Boolean) -> Unit)?) -> Unit)? = null,
) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    var downloaded by remember { mutableStateOf(false) }
    var showSource by remember { mutableStateOf(false) }
    val lineCount = remember(code, isStreaming) { if (isStreaming) countCodeLines(code) else 0 }

    val isCompleteSvg = remember(code) {
        val trimmed = code.trim()
        trimmed.contains("<svg", ignoreCase = true) && trimmed.contains("</svg>", ignoreCase = true)
    }

    val cachedImmediately = remember(code, isCompleteSvg) {
        if (isCompleteSvg) SVG_BITMAP_CACHE.get(code) else null
    }
    val renderResult by produceState<SvgRenderState>(
        initialValue = when {
            !isCompleteSvg -> SvgRenderState.Streaming
            cachedImmediately != null -> SvgRenderState.Ready(cachedImmediately)
            else -> SvgRenderState.Streaming
        },
        key1 = code,
        key2 = isCompleteSvg,
    ) {
        if (!isCompleteSvg) {
            value = SvgRenderState.Streaming
            return@produceState
        }
        SVG_BITMAP_CACHE.get(code)?.let {
            value = SvgRenderState.Ready(it)
            return@produceState
        }
        val bmp = withContext(Dispatchers.Default) { renderSvgToBitmap(code) }
        if (bmp != null) {
            SVG_BITMAP_CACHE.put(code, bmp)
            value = SvgRenderState.Ready(bmp)
        } else {
            value = SvgRenderState.Failed
        }
    }
    val renderedBitmap = (renderResult as? SvgRenderState.Ready)?.bitmap
    val renderFailed = renderResult is SvgRenderState.Failed

    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }

    LaunchedEffect(downloaded) {
        if (downloaded) {
            delay(1500)
            downloaded = false
        }
    }

    val modeState = when {
        showSource || renderFailed -> "source"
        renderedBitmap != null -> "preview"
        else -> "rendering"
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = bodyColor,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 36.dp)
                    .background(headerColor)
                    .padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = if (isStreaming) {
                        "svg"
                    } else {
                        when (modeState) {
                            "preview" -> "svg · 预览"
                            "rendering" -> "svg · 绘制中"
                            else -> if (renderFailed) "svg · 源码" else "svg"
                        }
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (isStreaming) {
                    CodeStreamingBadge(lineCount = lineCount)
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (!renderFailed) {
                            IconButton(
                                onClick = { showSource = !showSource },
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(
                                    imageVector = if (showSource) Icons.Outlined.Image else Icons.Outlined.Code,
                                    contentDescription = if (showSource) "返回绘图" else "查看源码",
                                    modifier = Modifier.size(16.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        if (onOpenCodeViewer != null) {
                            IconButton(
                                onClick = { onOpenCodeViewer(code, "svg") },
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                                    contentDescription = "在新页面打开",
                                    modifier = Modifier.size(16.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        if (onDownloadCode != null) {
                            IconButton(
                                onClick = {
                                    onDownloadCode(code, "svg") { ok ->
                                        if (ok) downloaded = true
                                    }
                                },
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(
                                    imageVector = if (downloaded) Icons.Outlined.Check else Icons.Outlined.Download,
                                    contentDescription = "下载 SVG",
                                    modifier = Modifier.size(16.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        IconButton(
                            onClick = {
                                clipboard.setText(AnnotatedString(code))
                                copied = true
                            },
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(
                                imageVector = if (copied) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
                                contentDescription = "复制 SVG",
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            Crossfade(targetState = modeState, label = "svg_block_state") { state ->
                when (state) {
                    "preview" -> {
                        val bmp = renderedBitmap ?: return@Crossfade
                        val aspect = (bmp.width.toFloat() / bmp.height.coerceAtLeast(1).toFloat())
                            .coerceIn(0.4f, 3.0f)
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Color.White)
                                .padding(12.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = "SVG 渲染图",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(aspect)
                                    .heightIn(max = 360.dp),
                            )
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
                        val isDark = LocalRhoIsDark.current
                        ScrollableCodeBody(
                            code = code,
                            language = "svg",
                            isDark = isDark,
                            isStreaming = isStreaming,
                            onOpenCodeViewer = if (isStreaming) null else onOpenCodeViewer,
                        )
                    }
                }
            }
        }
    }
}

private sealed interface SvgRenderState {
    data object Streaming : SvgRenderState
    data class Ready(val bitmap: Bitmap) : SvgRenderState
    data object Failed : SvgRenderState
}

private val SVG_BITMAP_CACHE = object : LruCache<String, Bitmap>(SVG_CACHE_MAX_BYTES) {
    override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount.coerceAtLeast(1)
}

private fun renderSvgToBitmap(svgSource: String, maxSizePx: Int = 960): Bitmap? = runCatching {
    val svg = SVG.getFromString(svgSource)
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
    bitmap
}.getOrNull()
