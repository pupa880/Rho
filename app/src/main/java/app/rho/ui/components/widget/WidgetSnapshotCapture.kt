package app.rho.ui.components.widget

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Rect
import android.util.Base64
import android.webkit.WebView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

private const val MAX_HEIGHT_PX = 2400
private const val MAX_OVERLAY_EDGE = 1024
private const val MAX_ENCODED_CHARS = 2 * 1024 * 1024

// A window PixelCopy would bake the floating composer into the preview and crop
// partially visible widgets. Draw the document itself at a bounded resolution.
private fun drawDocument(view: WebView): Bitmap? {
    val w = view.width
    val h = view.height
    if (w <= 0 || h <= 0) return null
    val scale = minOf(1f, MAX_HEIGHT_PX.toFloat() / h)
    val bitmap = Bitmap.createBitmap(
        (w * scale).toInt().coerceAtLeast(1),
        (h * scale).toInt().coerceAtLeast(1),
        Bitmap.Config.ARGB_8888,
    )
    val canvas = Canvas(bitmap)
    canvas.scale(scale, scale)
    view.draw(canvas)
    return bitmap
}

// Chromium can omit accelerated canvas surfaces from WebView.draw(softwareCanvas).
// Copy visible 2D canvases in viewport coordinates without modifying the live DOM.
private val captureCanvasScript = """
    (function() {
      const layers = document.querySelectorAll('canvas');
      if (!layers.length || !innerWidth || !innerHeight) return null;
      const scale = Math.min(devicePixelRatio, $MAX_OVERLAY_EDGE / Math.max(innerWidth, innerHeight));
      const image = document.createElement('canvas');
      image.width = Math.max(1, Math.round(innerWidth * scale));
      image.height = Math.max(1, Math.round(innerHeight * scale));
      const ctx = image.getContext('2d');
      ctx.scale(scale, scale);
      let drawn = false;
      for (const layer of layers) {
        const rect = layer.getBoundingClientRect();
        if (!rect.width || !rect.height || !layer.width || !layer.height) continue;
        const style = getComputedStyle(layer);
        if (style.visibility !== 'visible' || style.opacity === '0') continue;
        ctx.globalAlpha = Number(style.opacity);
        ctx.drawImage(layer, rect.left, rect.top, rect.width, rect.height);
        drawn = true;
      }
      if (!drawn) return null;
      const png = image.toDataURL('image/png').split(',')[1];
      return png && png.length <= $MAX_ENCODED_CHARS ? png : null;
    })()
""".trimIndent()

internal suspend fun captureWidgetPreview(view: WebView): Bitmap? {
    val bitmap = runCatching { drawDocument(view) }.getOrNull() ?: return null
    val result = withTimeoutOrNull(300L) {
        suspendCancellableCoroutine<String?> { continuation ->
            view.evaluateJavascript(captureCanvasScript) { continuation.resume(it) }
        }
    } ?: return bitmap
    if (result == "null" || result.length > MAX_ENCODED_CHARS + 2) return bitmap
    return withContext(Dispatchers.Default) {
        // Treat script output as untrusted. Bound the decoded dimensions before allocation.
        try {
            val data = Base64.decode(result.removeSurrounding("\""), Base64.DEFAULT)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
            if (bounds.outWidth !in 1..MAX_OVERLAY_EDGE || bounds.outHeight !in 1..MAX_OVERLAY_EDGE) return@withContext bitmap
            val overlay = BitmapFactory.decodeByteArray(data, 0, data.size) ?: return@withContext bitmap
            Canvas(bitmap).drawBitmap(overlay, null, Rect(0, 0, bitmap.width, bitmap.height), null)
            overlay.recycle()
        } catch (_: IllegalArgumentException) {
            // A malformed data URL should not discard the document preview.
        }
        bitmap
    }
}
