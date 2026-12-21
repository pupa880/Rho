package app.rho.ui.components

import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.LruCache
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import app.rho.ui.theme.LocalRhoIsDark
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
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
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
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.caverock.androidsvg.SVG
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Fast, streaming-safe pure Compose Markdown + LaTeX renderer.
 * Supports headings, paragraphs, fenced code blocks (10-line internal scroll, copy/download, HTML preview),
 * display/inline LaTeX math ($$...$$, \[...\], $...$, \(...\)),
 * blockquotes, unordered/ordered lists, horizontal rules, tables,
 * bold, italic, strikethrough, inline code, and markdown links.
 */
@Composable
fun MarkdownText(
    markdown: String,
    modifier: Modifier = Modifier,
    textColor: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.onSurface,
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
                    val inline = remember(block.text, codeBg, primaryColor, mutedColor) {
                        parseInlineMarkdown(block.text, codeBg, primaryColor, mutedColor)
                    }
                    Text(
                        text = inline,
                        style = style,
                        color = textColor,
                        modifier = Modifier.padding(top = if (block.level <= 2) 4.dp else 2.dp),
                    )
                }

                is MdBlock.Paragraph -> {
                    val inline = remember(block.text, codeBg, primaryColor, mutedColor) {
                        parseInlineMarkdown(block.text, codeBg, primaryColor, mutedColor)
                    }
                    Text(
                        text = inline,
                        style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 25.sp),
                        color = textColor,
                    )
                }

                is MdBlock.MathBlock -> {
                    val pretty = remember(block.latex) { renderLatexToUnicode(block.latex) }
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
                    val isSvg = block.language.equals("svg", ignoreCase = true) ||
                        (block.language.equals("xml", ignoreCase = true) && block.code.trimStart().startsWith("<svg", ignoreCase = true))
                    DisableSelection {
                        if (isSvg) {
                            SvgCodeBlockCard(
                                code = block.code,
                                headerColor = codeHeaderBg,
                                bodyColor = codeBg,
                                onOpenCodeViewer = onOpenCodeViewer,
                                onDownloadCode = onDownloadCode,
                            )
                        } else {
                            CodeBlockCard(
                                language = block.language,
                                code = block.code,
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
                    val inline = remember(block.text, codeBg, primaryColor, mutedColor) {
                        parseInlineMarkdown(block.text, codeBg, primaryColor, mutedColor)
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
                    val inline = remember(block.text, codeBg, primaryColor, mutedColor) {
                        parseInlineMarkdown(block.text, codeBg, primaryColor, mutedColor)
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
                    val parsedRows = remember(block.rows, codeBg, primaryColor, mutedColor) {
                        block.rows.map { row ->
                            row.map { cell -> parseInlineMarkdown(cell, codeBg, primaryColor, mutedColor) }
                        }
                    }
                    Surface(
                        color = mathBg,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier
                                .horizontalScroll(rememberScrollState())
                                .padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            parsedRows.forEachIndexed { idx, row ->
                                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                    row.forEach { cell ->
                                        Text(
                                            text = cell,
                                            style = if (idx == 0) {
                                                MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                                            } else {
                                                MaterialTheme.typography.bodyMedium
                                            },
                                            color = textColor,
                                        )
                                    }
                                }
                                if (idx == 0 && parsedRows.size > 1) {
                                    HorizontalDivider(color = quoteBarColor)
                                }
                            }
                        }
                    }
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

private const val CODE_FONT_SIZE_SP = 13
private const val CODE_LINE_HEIGHT_SP = 19
private const val CODE_MAX_VISIBLE_LINES = 10
private val CODE_BODY_PADDING = 12.dp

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

@Composable
private fun ScrollableCodeBody(
    code: String,
    language: String,
    isDark: Boolean,
    onOpenCodeViewer: ((code: String, language: String) -> Unit)? = null,
) {
    val highlighted = remember(code, language, isDark) {
        SyntaxHighlighter.highlight(code, language, isDark)
    }
    val density = LocalDensity.current
    val maxViewportHeight = remember(density) {
        with(density) { (CODE_LINE_HEIGHT_SP * CODE_MAX_VISIBLE_LINES).sp.toDp() }
    }
    val vScroll = rememberScrollState()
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
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (onOpenCodeViewer != null) {
            // Zero-size anchor at the exact long-press coordinates so DropdownMenu opens right where the finger pressed.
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
private fun CodeBlockCard(
    language: String,
    code: String,
    headerColor: androidx.compose.ui.graphics.Color,
    bodyColor: androidx.compose.ui.graphics.Color,
    onPreviewHtml: ((html: String, title: String) -> Unit)? = null,
    onOpenCodeViewer: ((code: String, language: String) -> Unit)? = null,
    onDownloadCode: ((code: String, language: String, onDone: ((Boolean) -> Unit)?) -> Unit)? = null,
) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    var downloaded by remember { mutableStateOf(false) }
    val isHtml = remember(language, code) { isHtmlCodeBlock(language, code) }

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
            val isDark = LocalRhoIsDark.current
            ScrollableCodeBody(
                code = code,
                language = language,
                isDark = isDark,
                onOpenCodeViewer = onOpenCodeViewer,
            )
        }
    }
}

@Composable
private fun SvgCodeBlockCard(
    code: String,
    headerColor: Color,
    bodyColor: Color,
    onOpenCodeViewer: ((code: String, language: String) -> Unit)? = null,
    onDownloadCode: ((code: String, language: String, onDone: ((Boolean) -> Unit)?) -> Unit)? = null,
) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    var downloaded by remember { mutableStateOf(false) }
    var showSource by remember { mutableStateOf(false) }

    val isCompleteSvg = remember(code) {
        val trimmed = code.trim()
        trimmed.contains("<svg", ignoreCase = true) && trimmed.contains("</svg>", ignoreCase = true)
    }

    // Render SVG asynchronously off the main thread and cache in memory so scrolling stays silky-smooth.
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
                    .background(headerColor)
                    .padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = when (modeState) {
                        "preview" -> "svg · 预览"
                        "rendering" -> "svg · 绘制中"
                        else -> if (renderFailed) "svg · 源码" else "svg"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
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
                            onOpenCodeViewer = onOpenCodeViewer,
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

private val SVG_BITMAP_CACHE = object : LruCache<String, Bitmap>(16) {}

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

private sealed interface MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock
    data class Paragraph(val text: String) : MdBlock
    data class CodeBlock(val language: String, val code: String) : MdBlock
    data class MathBlock(val latex: String) : MdBlock
    data class BlockQuote(val text: String) : MdBlock
    data class ListItem(val marker: String, val text: String, val indent: Int) : MdBlock
    data class Table(val rows: List<List<String>>) : MdBlock
    data object Divider : MdBlock
}

private val MD_HR_RE = Regex("""^([-*_])(\s*\1){2,}$""")
private val MD_HEADING_RE = Regex("""^(#{1,6})\s+(.*)$""")
private val MD_TABLE_SEP_RE = Regex("""^\|[\s:|-]+\|$""")
private val MD_BULLET_RE = Regex("""^(\s*)[-*+]\s+(.*)$""")
private val MD_NUM_LIST_RE = Regex("""^(\s*)(\d+\.)\s+(.*)$""")

private fun parseMarkdownBlocks(raw: String): List<MdBlock> {
    val lines = raw.replace("\r\n", "\n").split("\n")
    val blocks = ArrayList<MdBlock>()
    val paraBuffer = ArrayList<String>()

    fun flushPara() {
        if (paraBuffer.isNotEmpty()) {
            blocks.add(MdBlock.Paragraph(paraBuffer.joinToString("\n")))
            paraBuffer.clear()
        }
    }

    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trim()

        // Fenced code block
        if (trimmed.startsWith("```")) {
            flushPara()
            val lang = trimmed.removePrefix("```").trim()
            val codeLines = ArrayList<String>()
            i++
            while (i < lines.size && !lines[i].trim().startsWith("```")) {
                codeLines.add(lines[i])
                i++
            }
            blocks.add(MdBlock.CodeBlock(lang, codeLines.joinToString("\n")))
            i++
            continue
        }

        // Display math: $$ ... $$ or \[ ... \]
        if (trimmed.startsWith("$$")) {
            flushPara()
            val afterOpen = trimmed.removePrefix("$$")
            if (afterOpen.trimEnd().endsWith("$$") && afterOpen.length >= 2) {
                blocks.add(MdBlock.MathBlock(afterOpen.trimEnd().removeSuffix("$$").trim()))
                i++
                continue
            }
            val mathLines = ArrayList<String>()
            if (afterOpen.isNotBlank()) mathLines.add(afterOpen)
            i++
            while (i < lines.size && !lines[i].trim().endsWith("$$")) {
                mathLines.add(lines[i])
                i++
            }
            if (i < lines.size) {
                val endPart = lines[i].trim().removeSuffix("$$")
                if (endPart.isNotBlank()) mathLines.add(endPart)
            }
            blocks.add(MdBlock.MathBlock(mathLines.joinToString("\n").trim()))
            i++
            continue
        }

        if (trimmed.startsWith("\\[")) {
            flushPara()
            val afterOpen = trimmed.removePrefix("\\[")
            if (afterOpen.trimEnd().endsWith("\\]")) {
                blocks.add(MdBlock.MathBlock(afterOpen.trimEnd().removeSuffix("\\]").trim()))
                i++
                continue
            }
            val mathLines = ArrayList<String>()
            if (afterOpen.isNotBlank()) mathLines.add(afterOpen)
            i++
            while (i < lines.size && !lines[i].trim().endsWith("\\]")) {
                mathLines.add(lines[i])
                i++
            }
            if (i < lines.size) {
                val endPart = lines[i].trim().removeSuffix("\\]")
                if (endPart.isNotBlank()) mathLines.add(endPart)
            }
            blocks.add(MdBlock.MathBlock(mathLines.joinToString("\n").trim()))
            i++
            continue
        }

        // Blank line
        if (trimmed.isEmpty()) {
            flushPara()
            i++
            continue
        }

        // Horizontal rule
        if (MD_HR_RE.matches(trimmed)) {
            flushPara()
            blocks.add(MdBlock.Divider)
            i++
            continue
        }

        // Headings
        val headingMatch = MD_HEADING_RE.matchEntire(trimmed)
        if (headingMatch != null) {
            flushPara()
            blocks.add(MdBlock.Heading(headingMatch.groupValues[1].length, headingMatch.groupValues[2]))
            i++
            continue
        }

        // Blockquote
        if (trimmed.startsWith(">")) {
            flushPara()
            val quoteLines = ArrayList<String>()
            while (i < lines.size && lines[i].trim().startsWith(">")) {
                quoteLines.add(lines[i].trim().removePrefix(">").trimStart())
                i++
            }
            blocks.add(MdBlock.BlockQuote(quoteLines.joinToString("\n")))
            continue
        }

        // Markdown table
        if (trimmed.startsWith("|") && trimmed.endsWith("|") && i + 1 < lines.size && MD_TABLE_SEP_RE.matches(lines[i + 1].trim())) {
            flushPara()
            val rows = ArrayList<List<String>>()
            rows.add(trimmed.trim('|').split('|').map { it.trim() })
            i += 2 // skip separator row
            while (i < lines.size && lines[i].trim().startsWith("|") && lines[i].trim().endsWith("|")) {
                rows.add(lines[i].trim().trim('|').split('|').map { it.trim() })
                i++
            }
            blocks.add(MdBlock.Table(rows))
            continue
        }

        // List items
        val bulletMatch = MD_BULLET_RE.matchEntire(line)
        if (bulletMatch != null) {
            flushPara()
            blocks.add(MdBlock.ListItem("•", bulletMatch.groupValues[2], bulletMatch.groupValues[1].length / 2))
            i++
            continue
        }
        val numMatch = MD_NUM_LIST_RE.matchEntire(line)
        if (numMatch != null) {
            flushPara()
            blocks.add(MdBlock.ListItem(numMatch.groupValues[2], numMatch.groupValues[3], numMatch.groupValues[1].length / 2))
            i++
            continue
        }

        paraBuffer.add(line)
        i++
    }
    flushPara()
    return blocks
}

private fun parseInlineMarkdown(
    text: String,
    codeBg: androidx.compose.ui.graphics.Color,
    linkColor: androidx.compose.ui.graphics.Color,
    mutedColor: androidx.compose.ui.graphics.Color,
): AnnotatedString = buildAnnotatedString {
    var i = 0
    while (i < text.length) {
        when {
            // Inline code `...`
            text[i] == '`' -> {
                val end = text.indexOf('`', i + 1)
                if (end > i) {
                    pushStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = codeBg, fontSize = 14.sp))
                    append(text.substring(i + 1, end))
                    pop()
                    i = end + 1
                } else {
                    append(text[i++])
                }
            }

            // Inline math \( ... \)
            text.startsWith("\\(", i) -> {
                val end = text.indexOf("\\)", i + 2)
                if (end > i) {
                    appendMathSpan(text.substring(i + 2, end), codeBg)
                    i = end + 2
                } else {
                    append(text[i++])
                }
            }

            // Inline math $ ... $ (ignore $$ or lone currency like "$5")
            text[i] == '$' && (i + 1 < text.length && text[i + 1] != '$') -> {
                val end = findClosingDollar(text, i + 1)
                if (end > i + 1) {
                    appendMathSpan(text.substring(i + 1, end), codeBg)
                    i = end + 1
                } else {
                    append(text[i++])
                }
            }

            // Bold **...**
            text.startsWith("**", i) -> {
                val end = text.indexOf("**", i + 2)
                if (end > i) {
                    pushStyle(SpanStyle(fontWeight = FontWeight.Bold))
                    append(parseInlineMarkdown(text.substring(i + 2, end), codeBg, linkColor, mutedColor))
                    pop()
                    i = end + 2
                } else {
                    append("**")
                    i += 2
                }
            }

            // Strikethrough ~~...~~
            text.startsWith("~~", i) -> {
                val end = text.indexOf("~~", i + 2)
                if (end > i) {
                    pushStyle(SpanStyle(textDecoration = TextDecoration.LineThrough, color = mutedColor))
                    append(text.substring(i + 2, end))
                    pop()
                    i = end + 2
                } else {
                    append("~~")
                    i += 2
                }
            }

            // Italic *...*
            text[i] == '*' && !text.startsWith("**", i) -> {
                val end = text.indexOf('*', i + 1)
                if (end > i) {
                    pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
                    append(text.substring(i + 1, end))
                    pop()
                    i = end + 1
                } else {
                    append(text[i++])
                }
            }

            // Markdown link [label](url)
            text[i] == '[' -> {
                val closeBracket = text.indexOf(']', i + 1)
                if (closeBracket > i && closeBracket + 1 < text.length && text[closeBracket + 1] == '(') {
                    val closeParen = text.indexOf(')', closeBracket + 2)
                    if (closeParen > closeBracket) {
                        val label = text.substring(i + 1, closeBracket)
                        pushStyle(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline))
                        append(label)
                        pop()
                        i = closeParen + 1
                        continue
                    }
                }
                append(text[i++])
            }

            else -> append(text[i++])
        }
    }
}

private fun AnnotatedString.Builder.appendMathSpan(
    latex: String,
    bg: androidx.compose.ui.graphics.Color,
) {
    val rendered = renderLatexToUnicode(latex)
    pushStyle(
        SpanStyle(
            fontFamily = FontFamily.Serif,
            fontStyle = FontStyle.Italic,
            background = bg.copy(alpha = 0.45f),
            baselineShift = BaselineShift.None,
        )
    )
    append(rendered)
    pop()
}

private fun findClosingDollar(text: String, start: Int): Int {
    if (start >= text.length || text[start].isWhitespace()) return -1
    var i = start
    while (i < text.length) {
        if (text[i] == '\n') return -1
        if (text[i] == '$' && text[i - 1] != '\\' && !text[i - 1].isWhitespace()) return i
        i++
    }
    return -1
}

/**
 * Converts common LaTeX math syntax into clean, readable Unicode notation so formulas render
 * immediately in pure Compose during streaming with zero WebView overhead.
 */
private val TEX_FRAC_RE = Regex("""\\frac\{([^{}]+)\}\{([^{}]+)\}""")
private val TEX_SQRT_RE = Regex("""\\sqrt\{([^{}]+)\}""")
private val TEX_WRAP_RE = Regex("""\\(?:text|mathrm|mathbf|mathit|operatorname|boldsymbol)\{([^{}]+)\}""")
private val TEX_SUP_BRACED_RE = Regex("""\^\{([^{}]+)\}""")
private val TEX_SUP_SINGLE_RE = Regex("""\^([0-9a-zA-Z+-])""")
private val TEX_SUB_BRACED_RE = Regex("""_\{([^{}]+)\}""")
private val TEX_SUB_SINGLE_RE = Regex("""_([0-9a-zA-Z+-])""")

internal fun renderLatexToUnicode(raw: String): String {
    var s = raw.trim()
    // Fractions: \frac{a}{b} -> (a)/(b)
    repeat(3) {
        s = TEX_FRAC_RE.replace(s) { m -> "(${m.groupValues[1]}) / (${m.groupValues[2]})" }
    }
    // Sqrt: \sqrt{x} -> √(x)
    s = TEX_SQRT_RE.replace(s) { m -> "√(${m.groupValues[1]})" }
    // Text/formatting wrappers
    s = TEX_WRAP_RE.replace(s) { it.groupValues[1] }
    s = s.replace("\\left", "").replace("\\right", "")

    for ((cmd, uni) in LATEX_SYMBOLS) {
        s = s.replace(cmd, uni)
    }

    // Superscripts / subscripts
    s = TEX_SUP_BRACED_RE.replace(s) { m -> toSuperscript(m.groupValues[1]) }
    s = TEX_SUP_SINGLE_RE.replace(s) { m -> toSuperscript(m.groupValues[1]) }
    s = TEX_SUB_BRACED_RE.replace(s) { m -> toSubscript(m.groupValues[1]) }
    s = TEX_SUB_SINGLE_RE.replace(s) { m -> toSubscript(m.groupValues[1]) }

    return s.replace("\\,", " ").replace("\\;", " ").replace("\\quad", "  ").replace("\\\\", "\n")
}

private fun toSuperscript(str: String): String =
    if (str.all { it in SUP_MAP }) str.map { SUP_MAP[it]!! }.joinToString("") else "^($str)"

private fun toSubscript(str: String): String =
    if (str.all { it in SUB_MAP }) str.map { SUB_MAP[it]!! }.joinToString("") else "_($str)"

private val SUP_MAP = mapOf(
    '0' to '⁰', '1' to '¹', '2' to '²', '3' to '³', '4' to '⁴',
    '5' to '⁵', '6' to '⁶', '7' to '⁷', '8' to '⁸', '9' to '⁹',
    '+' to '⁺', '-' to '⁻', '=' to '⁼', '(' to '⁽', ')' to '⁾',
    'n' to 'ⁿ', 'i' to 'ⁱ',
)

private val SUB_MAP = mapOf(
    '0' to '₀', '1' to '₁', '2' to '₂', '3' to '₃', '4' to '₄',
    '5' to '₅', '6' to '₆', '7' to '₇', '8' to '₈', '9' to '₉',
    '+' to '₊', '-' to '₋', '=' to '₌', '(' to '₍', ')' to '₎',
    'a' to 'ₐ', 'e' to 'ₑ', 'i' to 'ᵢ', 'j' to 'ⱼ', 'k' to 'ₖ',
    'm' to 'ₘ', 'n' to 'ₙ', 'o' to 'ₒ', 'p' to 'ₚ', 'r' to 'ᵣ',
    's' to 'ₛ', 't' to 'ₜ', 'x' to 'ₓ',
)

private val LATEX_SYMBOLS = listOf(
    "\\Longleftrightarrow" to "⟺",
    "\\Rightarrow" to "⇒",
    "\\Leftarrow" to "⇐",
    "\\leftrightarrow" to "↔",
    "\\rightarrow" to "→",
    "\\leftarrow" to "←",
    "\\infty" to "∞",
    "\\partial" to "∂",
    "\\nabla" to "∇",
    "\\forall" to "∀",
    "\\exists" to "∃",
    "\\approx" to "≈",
    "\\equiv" to "≡",
    "\\neq" to "≠",
    "\\leq" to "≤",
    "\\geq" to "≥",
    "\\le" to "≤",
    "\\ge" to "≥",
    "\\times" to "×",
    "\\cdot" to "·",
    "\\div" to "÷",
    "\\pm" to "±",
    "\\mp" to "∓",
    "\\sum" to "∑",
    "\\prod" to "∏",
    "\\int" to "∫",
    "\\in" to "∈",
    "\\notin" to "∉",
    "\\subset" to "⊂",
    "\\subseteq" to "⊆",
    "\\cup" to "∪",
    "\\cap" to "∩",
    "\\to" to "→",
    "\\alpha" to "α",
    "\\beta" to "β",
    "\\gamma" to "γ",
    "\\delta" to "δ",
    "\\epsilon" to "ε",
    "\\varepsilon" to "ε",
    "\\zeta" to "ζ",
    "\\eta" to "η",
    "\\theta" to "θ",
    "\\lambda" to "λ",
    "\\mu" to "μ",
    "\\nu" to "ν",
    "\\xi" to "ξ",
    "\\pi" to "π",
    "\\rho" to "ρ",
    "\\sigma" to "σ",
    "\\tau" to "τ",
    "\\phi" to "φ",
    "\\varphi" to "φ",
    "\\chi" to "χ",
    "\\psi" to "ψ",
    "\\omega" to "ω",
    "\\Gamma" to "Γ",
    "\\Delta" to "Δ",
    "\\Theta" to "Θ",
    "\\Lambda" to "Λ",
    "\\Sigma" to "Σ",
    "\\Phi" to "Φ",
    "\\Psi" to "Ψ",
    "\\Omega" to "Ω",
    "\\dots" to "…",
    "\\cdots" to "⋯",
)
