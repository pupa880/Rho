package app.rho.ui.components.markdown

import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.LruCache
import android.util.Xml
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.caverock.androidsvg.SVG
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser

internal const val MAX_SVG_HEIGHT_DP = 600
private const val SVG_CACHE_MAX_BYTES = 16 * 1024 * 1024

@Composable
internal fun rememberSvgRenderState(code: String, isStreaming: Boolean, allowWebView: Boolean): SvgRenderState {
    if (isStreaming) return SvgRenderState.Rendering
    return key(code, allowWebView) {
        val cached = remember {
            SVG_IMAGE_CACHE.get(code)?.let { SvgRenderState.Ready(it) }
                ?: synchronized(SVG_RESULT_CACHE) { SVG_RESULT_CACHE[svgResultCacheKey(code, allowWebView)] }
        }
        if (cached != null) {
            cached
        } else {
            val result by produceState<SvgRenderState>(SvgRenderState.Rendering) {
                value = withContext(Dispatchers.Default) { renderFinishedSvg(code, allowWebView) }
            }
            result
        }
    }
}

internal data class CachedSvgImage(
    val imageBitmap: ImageBitmap,
    val widthPx: Int,
    val heightPx: Int,
    val byteCount: Int,
)

internal sealed interface SvgRenderState {
    data object Rendering : SvgRenderState
    data class Ready(val image: CachedSvgImage) : SvgRenderState
    data class WebViewFallback(val animated: Boolean) : SvgRenderState
    data object Failed : SvgRenderState
    data object Empty : SvgRenderState
}

// AndroidSVG accepts some truncated documents and produces a blank bitmap. Verify the
// root closed before choosing either renderer, including for self-closing SVGs.
private fun renderFinishedSvg(code: String, allowWebView: Boolean): SvgRenderState {
    val resultKey = svgResultCacheKey(code, allowWebView)
    fun cacheAndReturn(state: SvgRenderState): SvgRenderState {
        synchronized(SVG_RESULT_CACHE) { SVG_RESULT_CACHE[resultKey] = state }
        return state
    }
    if (code.isBlank()) return cacheAndReturn(SvgRenderState.Empty)
    val hasChildren = try {
        val parser = Xml.newPullParser()
        parser.setInput(code.reader())
        if (parser.nextTag() != XmlPullParser.START_TAG || parser.name != "svg") {
            return cacheAndReturn(SvgRenderState.Failed)
        }
        var child = false
        var closed = false
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType == XmlPullParser.START_TAG) child = true
            if (parser.eventType == XmlPullParser.END_TAG && parser.depth == 1) closed = true
        }
        if (!closed) return cacheAndReturn(SvgRenderState.Failed)
        child
    } catch (_: Exception) {
        return cacheAndReturn(SvgRenderState.Failed)
    }
    if (!hasChildren) return cacheAndReturn(SvgRenderState.Empty)
    val animated = isAnimatedSvg(code)
    if (!animated) {
        renderSvgToCachedImage(code)?.let {
            SVG_IMAGE_CACHE.put(code, it)
            return SvgRenderState.Ready(it)
        }
    }
    val fallback = if (allowWebView) SvgRenderState.WebViewFallback(animated) else SvgRenderState.Failed
    return cacheAndReturn(fallback)
}

private fun svgResultCacheKey(code: String, allowWebView: Boolean): String =
    "${if (allowWebView) 1 else 0}|$code"

private val SVG_IMAGE_CACHE = object : LruCache<String, CachedSvgImage>(SVG_CACHE_MAX_BYTES) {
    override fun sizeOf(key: String, value: CachedSvgImage): Int = value.byteCount.coerceAtLeast(1)
}

// Cache lightweight non-bitmap verdicts (WebViewFallback / Failed / Empty) so scrolling
// animated or WebView-fallback SVGs back into view skips the 168dp placeholder flash.
private val SVG_RESULT_CACHE = object : LinkedHashMap<String, SvgRenderState>(64, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, SvgRenderState>?): Boolean =
        size > 256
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
