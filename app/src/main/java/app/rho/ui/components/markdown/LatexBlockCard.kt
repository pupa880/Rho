package app.rho.ui.components.markdown

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.LruCache
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Functions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.rho.ui.components.LoadingFeedback
import app.rho.ui.components.PREVIEW_COLOR_ANIM_SPEC
import app.rho.ui.components.copyPlainText
import app.rho.ui.components.previewFadeThroughContentTransform
import app.rho.ui.components.previewIconFadeThroughTransform
import app.rho.ui.components.previewToolbarActionEnter
import app.rho.ui.components.previewToolbarActionExit
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import ru.noties.jlatexmath.JLatexMathAndroid
import ru.noties.jlatexmath.JLatexMathDrawable

private const val LATEX_CACHE_MAX_BYTES = 16 * 1024 * 1024 // 16 MiB cap
private const val LATEX_MAX_BMP_WIDTH = 3072
private const val LATEX_MAX_BMP_HEIGHT = 2048

private data class CachedLatexImage(
    val imageBitmap: ImageBitmap,
    val widthPx: Int,
    val heightPx: Int,
    val byteCount: Int,
)

private val LATEX_IMAGE_CACHE = object : LruCache<String, CachedLatexImage>(LATEX_CACHE_MAX_BYTES) {
    override fun sizeOf(key: String, value: CachedLatexImage): Int = value.byteCount.coerceAtLeast(1)
}

/**
 * Serialized background dispatcher for JLaTeXMath rendering so its static font/symbol caches
 * initialize cleanly without race conditions and formula bursts never starve Dispatchers.Default.
 */
@OptIn(ExperimentalCoroutinesApi::class)
private val LATEX_RENDER_DISPATCHER = Dispatchers.Default.limitedParallelism(1)

@Volatile
private var jLatexInitialized = false
private val jLatexInitLock = Any()

private fun ensureJLatexMathInitialized(context: Context) {
    if (jLatexInitialized) return
    synchronized(jLatexInitLock) {
        if (!jLatexInitialized) {
            JLatexMathAndroid.init(context.applicationContext)
            jLatexInitialized = true
        }
    }
}

private fun countLatexLines(code: String): Int {
    if (code.isEmpty()) return 0
    var count = 1
    for (ch in code) {
        if (ch == '\n') count++
    }
    return count
}

private fun stripOuterMathDelimiters(raw: String): String {
    val t = raw.trim()
    return when {
        t.length >= 4 && t.startsWith("$$") && t.endsWith("$$") -> t.substring(2, t.length - 2).trim()
        t.length >= 4 && t.startsWith("""\[""") && t.endsWith("""\]""") -> t.substring(2, t.length - 2).trim()
        else -> t
    }
}

private sealed interface LatexRenderState {
    data object Rendering : LatexRenderState
    data class Ready(val image: CachedLatexImage) : LatexRenderState
    data class Failed(val message: String, val fallback: String? = null) : LatexRenderState
}

/**
 * Unified SVG-style card for display LaTeX formulas (`$$...$$`, `\[...\]`, and `latex`/`tex`/`math` code fences).
 * Renders publication-quality offline TeX via JLaTeXMath-Android onto an LRU-cached ImageBitmap on a serialized
 * background dispatcher, defaulting to preview mode with an icon button in the header to toggle source code.
 */
@Composable
internal fun LatexBlockCard(
    code: String,
    languageLabel: String = "latex",
    isStreaming: Boolean = false,
    headerColor: Color,
    bodyColor: Color,
    onOpenCodeViewer: ((code: String, language: String) -> Unit)? = null,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val clipboard = LocalClipboard.current
    val textColor = MaterialTheme.colorScheme.onSurface
    val textColorArgb = textColor.toArgb()
    val textSizePx = with(density) { 17.sp.toPx() }
    val paddingPx = with(density) { 4.dp.toPx().roundToInt() }

    var copied by remember { mutableStateOf(false) }
    var showSource by remember { mutableStateOf(false) }
    val lineCount = remember(code, isStreaming) { if (isStreaming) countLatexLines(code) else 0 }

    val cleanedLatex = remember(code) { stripOuterMathDelimiters(code) }
    val cacheKey = remember(cleanedLatex, textColorArgb, textSizePx, paddingPx) {
        "$textColorArgb|${textSizePx.roundToInt()}|$paddingPx|$cleanedLatex"
    }
    val cachedImmediately = remember(cacheKey, isStreaming) {
        if (!isStreaming && cleanedLatex.isNotEmpty()) LATEX_IMAGE_CACHE.get(cacheKey) else null
    }

    val renderResult: LatexRenderState = when {
        isStreaming -> LatexRenderState.Rendering
        cleanedLatex.isEmpty() -> LatexRenderState.Failed("公式内容为空")
        cachedImmediately != null -> LatexRenderState.Ready(cachedImmediately)
        else -> key(cacheKey) {
            val asyncResult by produceState<LatexRenderState>(
                initialValue = LatexRenderState.Rendering,
            ) {
                LATEX_IMAGE_CACHE.get(cacheKey)?.let {
                    value = LatexRenderState.Ready(it)
                    return@produceState
                }
                value = withContext(LATEX_RENDER_DISPATCHER) {
                    val rendered = LATEX_IMAGE_CACHE.get(cacheKey) ?: renderLatexToCachedImage(
                        context = context,
                        latex = cleanedLatex,
                        textSizePx = textSizePx,
                        colorArgb = textColorArgb,
                        paddingPx = paddingPx,
                    )?.also { LATEX_IMAGE_CACHE.put(cacheKey, it) }
                    if (rendered != null) {
                        LatexRenderState.Ready(rendered)
                    } else {
                        val fallback = renderLatexToUnicode(cleanedLatex).takeIf { it.isNotBlank() && it != cleanedLatex }
                        if (fallback == null) LatexRenderState.Failed("无法排版公式，请检查源码")
                        else LatexRenderState.Failed("公式排版失败，已显示简排结果", fallback)
                    }
                }
            }
            asyncResult
        }
    }

    val renderedImage = (renderResult as? LatexRenderState.Ready)?.image
    val renderFailed = renderResult is LatexRenderState.Failed

    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }

    val modeState = when {
        showSource -> "source"
        renderedImage != null -> "preview"
        renderFailed -> "fallback"
        else -> "rendering"
    }

    val isNativePreview = modeState == "preview"
    val isDarkSource = modeState == "source"
    val targetContainerColor = when {
        isNativePreview -> Color.Transparent
        isDarkSource -> CODE_BLOCK_DARK_BG
        else -> bodyColor
    }
    val targetToolbarBgColor = if (isNativePreview || isDarkSource) Color.Transparent else headerColor
    val targetToolbarTint = when {
        isDarkSource -> CODE_BLOCK_DARK_MUTED
        isNativePreview -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val containerColor = animateColorAsState(
        targetValue = targetContainerColor,
        animationSpec = PREVIEW_COLOR_ANIM_SPEC,
        label = "latex_container_color",
    )
    val toolbarBgColor = animateColorAsState(
        targetValue = targetToolbarBgColor,
        animationSpec = PREVIEW_COLOR_ANIM_SPEC,
        label = "latex_toolbar_bg_color",
    )
    val toolbarTint = animateColorAsState(
        targetValue = targetToolbarTint,
        animationSpec = PREVIEW_COLOR_ANIM_SPEC,
        label = "latex_toolbar_tint",
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .drawBehind { drawRect(containerColor.value) },
    ) {
        LatexToolbarHeader(
            languageLabel = languageLabel,
            modeState = modeState,
            isStreaming = isStreaming,
            isNativePreview = isNativePreview,
            showSource = showSource,
            copied = copied,
            lineCount = lineCount,
            toolbarBgColor = toolbarBgColor,
            toolbarTint = toolbarTint,
            hasOpenCodeViewer = onOpenCodeViewer != null,
            onToggleSource = { showSource = !showSource },
            onOpenCodeViewer = { onOpenCodeViewer?.invoke(code, "latex") },
            onCopy = {
                clipboard.copyPlainText(code)
                copied = true
            },
        )

            val lastRenderedHolder = remember(code) { arrayOfNulls<CachedLatexImage>(1) }
            val lastFailureHolder = remember(code) { arrayOfNulls<LatexRenderState.Failed>(1) }
            if (renderedImage != null) lastRenderedHolder[0] = renderedImage
            (renderResult as? LatexRenderState.Failed)?.let { lastFailureHolder[0] = it }

            AnimatedContent(
                targetState = modeState,
                transitionSpec = { previewFadeThroughContentTransform() },
                label = "latex_block_state",
            ) { state ->
                when (state) {
                    "preview" -> {
                        val img = renderedImage ?: lastRenderedHolder[0] ?: return@AnimatedContent
                        val bmpWidthDp = with(density) { img.widthPx.toDp() }
                        val bmpHeightDp = with(density) { img.heightPx.toDp() }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 8.dp, vertical = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Image(
                                bitmap = img.imageBitmap,
                                contentDescription = "LaTeX 公式渲染",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.size(width = bmpWidthDp, height = bmpHeightDp),
                            )
                        }
                    }

                    "rendering" -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 64.dp)
                                .padding(vertical = 18.dp, horizontal = 16.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            LoadingFeedback(if (isStreaming) "正在生成公式…" else "正在排版公式…")
                        }
                    }

                    "fallback" -> {
                        val failure = (renderResult as? LatexRenderState.Failed)
                            ?: lastFailureHolder[0]
                            ?: return@AnimatedContent
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = failure.message,
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            failure.fallback?.let { pretty ->
                                Text(
                                    text = pretty,
                                    modifier = Modifier.horizontalScroll(rememberScrollState()),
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

                    else -> {
                        ScrollableCodeBody(
                            code = code,
                            language = "latex",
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

@Composable
private fun LatexToolbarHeader(
    languageLabel: String,
    modeState: String,
    isStreaming: Boolean,
    isNativePreview: Boolean,
    showSource: Boolean,
    copied: Boolean,
    lineCount: Int,
    toolbarBgColor: State<Color>,
    toolbarTint: State<Color>,
    hasOpenCodeViewer: Boolean,
    onToggleSource: () -> Unit,
    onOpenCodeViewer: () -> Unit,
    onCopy: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = if (isNativePreview) 28.dp else 36.dp)
            .drawBehind { drawRect(toolbarBgColor.value) }
            .padding(
                start = if (isNativePreview) 2.dp else 12.dp,
                end = if (isNativePreview) 0.dp else 4.dp,
                top = if (isNativePreview) 0.dp else 2.dp,
                bottom = 2.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        LatexTintedLabel(
            text = if (isStreaming) {
                languageLabel
            } else {
                when (modeState) {
                    "preview", "fallback" -> languageLabel
                    "rendering" -> "$languageLabel · 渲染中"
                    else -> "$languageLabel · 源码"
                }
            },
            tintState = toolbarTint,
        )
        if (isStreaming) {
            LatexStreamingBadge(lineCount = lineCount, tintState = toolbarTint)
        } else {
            val btnSize = if (isNativePreview) 28.dp else 32.dp
            val iconSize = if (isNativePreview) 15.dp else 16.dp
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onToggleSource,
                    modifier = Modifier.size(btnSize),
                ) {
                    AnimatedContent(
                        targetState = showSource,
                        transitionSpec = { previewIconFadeThroughTransform() },
                        label = "latex_toggle_icon",
                    ) { inSource ->
                        LatexTintedIcon(
                            imageVector = if (inSource) Icons.Outlined.Functions else Icons.Outlined.Code,
                            contentDescription = if (inSource) "返回公式预览" else "查看源码",
                            size = iconSize,
                            tintState = toolbarTint,
                        )
                    }
                }
                AnimatedVisibility(
                    visible = showSource && hasOpenCodeViewer,
                    enter = previewToolbarActionEnter(),
                    exit = previewToolbarActionExit(),
                ) {
                    IconButton(
                        onClick = onOpenCodeViewer,
                        modifier = Modifier.size(32.dp),
                    ) {
                        LatexTintedIcon(
                            imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                            contentDescription = "在新页面打开",
                            size = 16.dp,
                            tintState = toolbarTint,
                        )
                    }
                }
                IconButton(
                    onClick = onCopy,
                    modifier = Modifier.size(btnSize),
                ) {
                    AnimatedContent(
                        targetState = copied,
                        transitionSpec = { previewIconFadeThroughTransform() },
                        label = "latex_copy_icon",
                    ) { isCopied ->
                        LatexTintedIcon(
                            imageVector = if (isCopied) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
                            contentDescription = "复制公式源码",
                            size = iconSize,
                            tintState = toolbarTint,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LatexTintedLabel(text: String, tintState: State<Color>) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = tintState.value,
    )
}

@Composable
private fun LatexStreamingBadge(lineCount: Int, tintState: State<Color>) {
    CodeStreamingBadge(lineCount = lineCount, tint = tintState.value)
}

@Composable
private fun LatexTintedIcon(
    imageVector: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String?,
    size: androidx.compose.ui.unit.Dp,
    tintState: State<Color>,
) {
    Icon(
        imageVector = imageVector,
        contentDescription = contentDescription,
        modifier = Modifier.size(size),
        tint = tintState.value,
    )
}

private fun renderLatexToCachedImage(
    context: Context,
    latex: String,
    textSizePx: Float,
    colorArgb: Int,
    paddingPx: Int,
): CachedLatexImage? = runCatching {
    ensureJLatexMathInitialized(context)
    val drawable = JLatexMathDrawable.builder(latex)
        .textSize(textSizePx)
        .color(colorArgb)
        .padding(paddingPx)
        .align(JLatexMathDrawable.ALIGN_CENTER)
        .build()

    val rawW = drawable.intrinsicWidth.coerceAtLeast(1)
    val rawH = drawable.intrinsicHeight.coerceAtLeast(1)
    val scale = minOf(
        1f,
        LATEX_MAX_BMP_WIDTH.toFloat() / rawW.toFloat(),
        LATEX_MAX_BMP_HEIGHT.toFloat() / rawH.toFloat(),
    )
    val width = (rawW * scale).roundToInt().coerceAtLeast(1)
    val height = (rawH * scale).roundToInt().coerceAtLeast(1)

    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    if (scale < 1f) {
        canvas.scale(scale, scale)
    }
    drawable.setBounds(0, 0, rawW, rawH)
    drawable.draw(canvas)
    CachedLatexImage(
        imageBitmap = bitmap.asImageBitmap(),
        widthPx = width,
        heightPx = height,
        byteCount = bitmap.allocationByteCount,
    )
}.getOrNull()
