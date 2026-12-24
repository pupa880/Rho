package app.rho.ui.components

import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Share request headers and cache identity across Markdown, fullscreen viewing and saving. */
internal fun ImageRequest.Builder.imageReferer(url: String, referer: String?): ImageRequest.Builder = apply {
    val ref = normalizeImageReferer(referer) ?: return@apply
    if (!url.startsWith("https://", true) && !url.startsWith("http://", true)) return@apply
    httpHeaders(NetworkHeaders.Builder().set("Referer", ref).build())
    val key = "$url\nreferer:$ref"
    memoryCacheKey(key)
    diskCacheKey(key)
}

internal fun normalizeImageReferer(raw: String?): String? {
    val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (value.any { it.isWhitespace() || it.code < 32 || it.code == 127 }) return null
    return value.toHttpUrlOrNull()?.toString()
}
