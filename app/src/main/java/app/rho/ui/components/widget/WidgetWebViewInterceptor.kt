package app.rho.ui.components.widget

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import app.rho.core.model.WebPreviewNetworkPolicy
import app.rho.core.protocol.workspace.WorkspaceFs
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.RandomAccessFile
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
 * Pure decision model for WebView sub-resource requests so security and range logic can be
 * thoroughly unit-tested without Android framework stubs.
 */
internal sealed interface WebPreviewRequestDecision {
    /** Serve a bundled widget JS runtime asset from APK assets. */
    data class BundledAsset(val assetPath: String, val isChartJs: Boolean) : WebPreviewRequestDecision

    /** Serve a local file inside the active conversation workspace (supports HTTP Range). */
    data class WorkspaceFile(val relativePath: String) : WebPreviewRequestDecision

    /** Pass through to WebView's default loader (main document, `data:`, `blob:`, or permitted external HTTP(S)). */
    data object AllowNative : WebPreviewRequestDecision

    /** Block an external HTTP(S) request; when [promptHost] is non-null, ask the user whether to allow. */
    data class BlockExternal(val promptHost: String?) : WebPreviewRequestDecision

    /** Hard block disallowed schemes (e.g. `file://`, `content://`) or invalid URLs. */
    data object BlockForbidden : WebPreviewRequestDecision
}

/**
 * Classifies a WebView resource [url] against the virtual [baseUrl], active [networkPolicy],
 * and optional per-component [sessionDecision] (`true` = allowed once, `false` = denied once, `null` = undecided).
 */
internal fun decideWebPreviewRequest(
    url: String?,
    baseUrl: String,
    networkPolicy: WebPreviewNetworkPolicy,
    sessionDecision: Boolean?,
    serveBundledWidgetAssets: Boolean,
): WebPreviewRequestDecision {
    val raw = url?.trim().orEmpty()
    if (raw.isEmpty()) return WebPreviewRequestDecision.BlockForbidden

    if (serveBundledWidgetAssets) {
        when {
            raw.startsWith(WIDGET_RUNTIME_SCRIPT_URL) ->
                return WebPreviewRequestDecision.BundledAsset(WIDGET_RUNTIME_ASSET_PATH, isChartJs = false)
            raw.startsWith(WIDGET_CHARTJS_SCRIPT_URL) ->
                return WebPreviewRequestDecision.BundledAsset(WIDGET_CHARTJS_ASSET_PATH, isChartJs = true)
        }
    }

    val lower = raw.lowercase(Locale.ROOT)
    if (lower == "about:blank" || lower.startsWith("data:") || lower.startsWith("blob:")) {
        return WebPreviewRequestDecision.AllowNative
    }

    val normalizedBase = if (baseUrl.endsWith("/")) baseUrl else "$baseUrl/"
    if (lower.startsWith(normalizedBase.lowercase(Locale.ROOT))) {
        val afterBase = raw.substring(normalizedBase.length)
            .substringBefore('?')
            .substringBefore('#')
        if (afterBase.isEmpty() || afterBase == "/") {
            return WebPreviewRequestDecision.AllowNative
        }
        val decoded = percentDecodePath(afterBase)
        return WebPreviewRequestDecision.WorkspaceFile(decoded)
    }

    if (lower.startsWith("http://") || lower.startsWith("https://")) {
        return when (networkPolicy) {
            WebPreviewNetworkPolicy.ALLOW -> WebPreviewRequestDecision.AllowNative
            WebPreviewNetworkPolicy.BLOCK -> WebPreviewRequestDecision.BlockExternal(promptHost = null)
            WebPreviewNetworkPolicy.ASK -> when (sessionDecision) {
                true -> WebPreviewRequestDecision.AllowNative
                false -> WebPreviewRequestDecision.BlockExternal(promptHost = null)
                null -> WebPreviewRequestDecision.BlockExternal(promptHost = extractUrlHost(raw) ?: raw)
            }
        }
    }

    return WebPreviewRequestDecision.BlockForbidden
}

/**
 * Shared request interceptor for inline [RhoWidgetCard], inline SVG WebView fallback,
 * fullscreen widget preview, and HTML preview:
 * - Serves bundled `preact + hooks + htm` and lazy-loaded `Chart.js` from APK assets.
 * - Safely serves read-only files from [workspaceRoot] for same-origin relative paths (with HTTP Range 206 support).
 * - Enforces [networkPolicy] (`ALLOW`, `ASK`, `BLOCK`) for external HTTP(S) sub-resources.
 * - Unconditionally blocks `file://`, `content://`, and other non-web schemes.
 */
fun interceptWebPreviewRequest(
    context: Context,
    request: WebResourceRequest?,
    baseUrl: String = WIDGET_BASE_URL,
    workspaceRoot: File? = null,
    networkPolicy: WebPreviewNetworkPolicy = WebPreviewNetworkPolicy.BLOCK,
    sessionDecision: Boolean? = null,
    serveBundledWidgetAssets: Boolean = (baseUrl == WIDGET_BASE_URL),
    onExternalNetworkAttempt: ((host: String) -> Unit)? = null,
): WebResourceResponse? {
    val url = request?.url?.toString()
    return when (
        val decision = decideWebPreviewRequest(
            url = url,
            baseUrl = baseUrl,
            networkPolicy = networkPolicy,
            sessionDecision = sessionDecision,
            serveBundledWidgetAssets = serveBundledWidgetAssets,
        )
    ) {
        is WebPreviewRequestDecision.BundledAsset -> {
            val bytes = runCatching {
                loadAssetCached(context, decision.assetPath, decision.isChartJs)
            }.getOrNull() ?: return blockedResponse()
            WebResourceResponse(
                "application/javascript",
                "UTF-8",
                200,
                "OK",
                mapOf("Cache-Control" to "public, max-age=31536000, immutable"),
                ByteArrayInputStream(bytes),
            )
        }

        is WebPreviewRequestDecision.WorkspaceFile ->
            serveWorkspaceFileResponse(
                workspaceRoot = workspaceRoot,
                relativePath = decision.relativePath,
                requestHeaders = request?.requestHeaders.orEmpty(),
            )

        WebPreviewRequestDecision.AllowNative -> null

        is WebPreviewRequestDecision.BlockExternal -> {
            decision.promptHost?.let { host -> onExternalNetworkAttempt?.invoke(host) }
            blockedResponse()
        }

        WebPreviewRequestDecision.BlockForbidden -> blockedResponse()
    }
}

/** Backwards-compatible convenience entry point for widget interception. */
fun interceptWidgetRequest(
    context: Context,
    request: WebResourceRequest?,
    workspaceRoot: File? = null,
    networkPolicy: WebPreviewNetworkPolicy = WebPreviewNetworkPolicy.BLOCK,
    sessionDecision: Boolean? = null,
    onExternalNetworkAttempt: ((host: String) -> Unit)? = null,
): WebResourceResponse? = interceptWebPreviewRequest(
    context = context,
    request = request,
    baseUrl = WIDGET_BASE_URL,
    workspaceRoot = workspaceRoot,
    networkPolicy = networkPolicy,
    sessionDecision = sessionDecision,
    serveBundledWidgetAssets = true,
    onExternalNetworkAttempt = onExternalNetworkAttempt,
)

internal data class ByteRange(val start: Long, val endInclusive: Long) {
    val length: Long get() = endInclusive - start + 1L
}

/**
 * Parses a single HTTP `Range: bytes=...` header value against [totalLength].
 * Returns `null` when the header is missing or malformed, or an invalid sentinel when out of bounds.
 */
internal fun parseSingleByteRange(rangeHeader: String?, totalLength: Long): ByteRange? {
    val raw = rangeHeader?.trim().orEmpty()
    if (totalLength <= 0L || !raw.startsWith("bytes=", ignoreCase = true)) return null
    val spec = raw.substring(6).substringBefore(',').trim()
    val dashIdx = spec.indexOf('-')
    if (dashIdx < 0) return null
    val startStr = spec.substring(0, dashIdx).trim()
    val endStr = spec.substring(dashIdx + 1).trim()
    return when {
        startStr.isEmpty() && endStr.isNotEmpty() -> {
            val suffix = endStr.toLongOrNull() ?: return null
            if (suffix <= 0L) return null
            val start = (totalLength - suffix).coerceAtLeast(0L)
            ByteRange(start, totalLength - 1L)
        }
        startStr.isNotEmpty() && endStr.isEmpty() -> {
            val start = startStr.toLongOrNull() ?: return null
            if (start < 0L || start >= totalLength) return ByteRange(-1L, -1L)
            ByteRange(start, totalLength - 1L)
        }
        startStr.isNotEmpty() && endStr.isNotEmpty() -> {
            val start = startStr.toLongOrNull() ?: return null
            val end = endStr.toLongOrNull() ?: return null
            if (start < 0L || end < start || start >= totalLength) return ByteRange(-1L, -1L)
            ByteRange(start, end.coerceAtMost(totalLength - 1L))
        }
        else -> null
    }
}

private fun serveWorkspaceFileResponse(
    workspaceRoot: File?,
    relativePath: String,
    requestHeaders: Map<String, String>,
): WebResourceResponse {
    if (workspaceRoot == null || !workspaceRoot.isDirectory) return notFoundResponse()
    val resolved = runCatching {
        WorkspaceFs(workspaceRoot).resolve(relativePath)
    }.getOrNull() ?: return notFoundResponse()
    if (!resolved.isFile || !resolved.canRead()) return notFoundResponse()

    val mime = WorkspaceFs.sniffMime(resolved)
    val encoding = if (mime.startsWith("text/") || mime == "application/json" || mime == "application/javascript" || mime == "image/svg+xml") {
        "UTF-8"
    } else {
        null
    }
    val totalLength = resolved.length()
    val rangeHeader = requestHeaders.entries
        .firstOrNull { it.key.equals("Range", ignoreCase = true) }
        ?.value

    if (!rangeHeader.isNullOrBlank() && totalLength > 0L) {
        val parsedRange = parseSingleByteRange(rangeHeader, totalLength)
        if (parsedRange != null) {
            if (parsedRange.start < 0L) {
                return WebResourceResponse(
                    "text/plain",
                    "UTF-8",
                    416,
                    "Range Not Satisfiable",
                    mapOf("Content-Range" to "bytes */$totalLength", "Accept-Ranges" to "bytes"),
                    ByteArrayInputStream(ByteArray(0)),
                )
            }
            val stream = runCatching {
                BoundedRandomAccessInputStream(resolved, parsedRange.start, parsedRange.length)
            }.getOrNull() ?: return notFoundResponse()
            return WebResourceResponse(
                mime,
                encoding,
                206,
                "Partial Content",
                mapOf(
                    "Accept-Ranges" to "bytes",
                    "Content-Range" to "bytes ${parsedRange.start}-${parsedRange.endInclusive}/$totalLength",
                    "Content-Length" to parsedRange.length.toString(),
                    "Cache-Control" to "no-cache",
                ),
                stream,
            )
        }
    }

    val stream = runCatching { FileInputStream(resolved) }.getOrNull() ?: return notFoundResponse()
    return WebResourceResponse(
        mime,
        encoding,
        200,
        "OK",
        mapOf(
            "Accept-Ranges" to "bytes",
            "Content-Length" to totalLength.toString(),
            "Cache-Control" to "no-cache",
        ),
        stream,
    )
}

/**
 * Streams an exact byte slice `[offset, offset + length)` from a local file for HTTP 206 media seeking.
 */
private class BoundedRandomAccessInputStream(
    file: File,
    offset: Long,
    length: Long,
) : InputStream() {
    private val raf = RandomAccessFile(file, "r").apply { seek(offset) }
    private var remaining: Long = length

    override fun read(): Int {
        if (remaining <= 0L) return -1
        val b = raf.read()
        if (b >= 0) remaining--
        return b
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (remaining <= 0L) return -1
        val toRead = minOf(len.toLong(), remaining).toInt()
        val n = raf.read(b, off, toRead)
        if (n > 0) remaining -= n.toLong()
        return n
    }

    override fun close() {
        raf.close()
    }
}

/**
 * Percent-decodes a URL path without mangling literal `+` characters into spaces.
 */
internal fun percentDecodePath(encoded: String): String {
    if ('%' !in encoded) return encoded
    val out = ByteArrayOutputStream(encoded.length)
    var i = 0
    while (i < encoded.length) {
        val c = encoded[i]
        if (c == '%' && i + 2 < encoded.length) {
            val hi = encoded[i + 1].digitToIntOrNull(16)
            val lo = encoded[i + 2].digitToIntOrNull(16)
            if (hi != null && lo != null) {
                out.write((hi shl 4) or lo)
                i += 3
                continue
            }
        }
        val bytes = c.toString().toByteArray(Charsets.UTF_8)
        out.write(bytes)
        i++
    }
    return String(out.toByteArray(), Charsets.UTF_8)
}

internal fun extractUrlHost(url: String): String? {
    val afterScheme = url.substringAfter("://", missingDelimiterValue = "")
    if (afterScheme.isEmpty()) return null
    val authority = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
    val hostPort = authority.substringAfter('@')
    return hostPort.trim().takeIf { it.isNotEmpty() }
}

/**
 * Checks whether [url] is a safe external link (`http://`, `https://`, or `mailto:`) that may be
 * opened outside the web preview sandbox via the system handler.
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
 * Shared navigation handler for inline [RhoWidgetCard], fullscreen widget preview, and HTML preview:
 * - Allows internal virtual base URL (`https://rho-widget.local/` / `https://rho.local/`), `data:`, `blob:`, `about:blank`.
 * - Opens safe user-initiated external links (`http`/`https`/`mailto`) in the system browser/app.
 * - Blocks all other schemes (e.g. `file://`, `content://`, `javascript:`, `intent://`) and non-gesture redirects.
 */
fun handleWidgetUrlLoading(
    context: Context,
    request: WebResourceRequest?,
    baseUrl: String = WIDGET_BASE_URL,
): Boolean {
    val url = request?.url?.toString()
    val lower = url?.trim()?.lowercase(Locale.ROOT).orEmpty()
    val normalizedBase = (if (baseUrl.endsWith("/")) baseUrl else "$baseUrl/").lowercase(Locale.ROOT)
    if (isAllowedWidgetRequestUrl(url) || lower.startsWith(normalizedBase)) return false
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

private fun notFoundResponse(): WebResourceResponse = WebResourceResponse(
    "text/plain",
    "UTF-8",
    404,
    "Not Found",
    emptyMap(),
    ByteArrayInputStream(ByteArray(0)),
)
