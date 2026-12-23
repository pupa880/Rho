package app.rho.ui.components.widget

import android.content.Context
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream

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

private fun blockedResponse(): WebResourceResponse = WebResourceResponse(
    "text/plain",
    "UTF-8",
    403,
    "Blocked",
    emptyMap(),
    ByteArrayInputStream(ByteArray(0)),
)
