package app.rho.ui.components.widget

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.util.Locale

private const val WIDGET_RUNTIME_ASSET_PATH = "widget/preact-htm.min.js"
private const val WIDGET_CHARTJS_ASSET_PATH = "widget/chart.umd.min.js"

private val assetCacheLock = Any()

@Volatile
private var cachedRuntimeBytes: ByteArray? = null

@Volatile
private var cachedChartJsBytes: ByteArray? = null

private fun loadAssetCached(context: Context, assetPath: String, isChartJs: Boolean): ByteArray {
    val existing = if (isChartJs) cachedChartJsBytes else cachedRuntimeBytes
    if (existing != null) return existing
    return synchronized(assetCacheLock) {
        val doubleCheck = if (isChartJs) cachedChartJsBytes else cachedRuntimeBytes
        if (doubleCheck != null) return doubleCheck
        context.applicationContext.assets
            .open(assetPath)
            .use { it.readBytes() }
            .also { bytes ->
                if (isChartJs) {
                    cachedChartJsBytes = bytes
                } else {
                    cachedRuntimeBytes = bytes
                }
            }
    }
}

/**
 * Shared offline request interceptor for both inline [RhoWidgetCard] and fullscreen widget preview:
 * - Serves bundled `preact + hooks + htm` and lazy-loaded `Chart.js` from APK assets.
 * - Allows local `https://rho-widget.local/`, `data:`, `blob:`, and `about:blank`.
 * - Blocks every external network or file request with HTTP 403.
 */
fun interceptWidgetRequest(
    context: Context,
    request: WebResourceRequest?,
): WebResourceResponse? {
    val url = request?.url?.toString() ?: return blockedResponse()
    val jsAsset = when {
        url.startsWith(WIDGET_RUNTIME_SCRIPT_URL) -> WIDGET_RUNTIME_ASSET_PATH to false
        url.startsWith(WIDGET_CHARTJS_SCRIPT_URL) -> WIDGET_CHARTJS_ASSET_PATH to true
        else -> null
    }
    if (jsAsset != null) {
        val bytes = runCatching {
            loadAssetCached(context, jsAsset.first, jsAsset.second)
        }.getOrNull() ?: return blockedResponse()
        return WebResourceResponse(
            "application/javascript",
            "UTF-8",
            200,
            "OK",
            mapOf("Cache-Control" to "public, max-age=31536000, immutable"),
            ByteArrayInputStream(bytes),
        )
    }
    return if (isAllowedWidgetRequestUrl(url)) null else blockedResponse()
}

/**
 * Checks whether [url] is a safe external link (`http://`, `https://`, or `mailto:`) that may be
 * opened outside the offline widget sandbox via the system handler.
 */
fun isExternalWidgetLinkUrl(url: String?): Boolean {
    val trimmed = url?.trim().orEmpty()
    if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return false
    val lower = trimmed.lowercase(Locale.ROOT)
    if (lower.startsWith("http://") || lower.startsWith("https://")) {
        val afterScheme = trimmed.substringAfter("://")
        val host = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
        return host.isNotBlank()
    }
    if (lower.startsWith("mailto:")) {
        return trimmed.substringAfter(':').isNotBlank()
    }
    return false
}

/**
 * Shared navigation handler for both inline [RhoWidgetCard] and fullscreen widget preview:
 * - Allows internal `https://rho-widget.local/`, `data:`, `blob:`, and `about:blank` navigation.
 * - Opens safe user-initiated external links (`http`/`https`/`mailto`) in the system browser/app
 *   instead of silently swallowing the click or leaving the sandbox.
 * - Blocks all other schemes (e.g. `file://`, `content://`, `javascript:`, `intent://`) and
 *   non-gesture redirects.
 */
fun handleWidgetUrlLoading(
    context: Context,
    request: WebResourceRequest?,
): Boolean {
    val url = request?.url?.toString()
    if (isAllowedWidgetRequestUrl(url)) return false
    val safeUrl = url?.trim().orEmpty()
    if (request?.isForMainFrame == true && request.hasGesture() && isExternalWidgetLinkUrl(safeUrl)) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(safeUrl)).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (_: Throwable) {
        }
    }
    return true
}

private fun blockedResponse(): WebResourceResponse = WebResourceResponse(
    "text/plain",
    "UTF-8",
    403,
    "Blocked",
    emptyMap(),
    ByteArrayInputStream(ByteArray(0)),
)
