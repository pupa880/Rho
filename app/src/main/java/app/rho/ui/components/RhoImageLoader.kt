package app.rho.ui.components

import android.content.Context
import android.os.Build
import app.rho.core.model.AppSettings
import app.rho.core.protocol.WorkspaceFs
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.gif.AnimatedImageDecoder
import coil3.gif.GifDecoder
import coil3.memory.MemoryCache
import coil3.network.CacheStrategy
import coil3.network.NetworkRequest
import coil3.network.NetworkResponse
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.Options
import coil3.request.crossfade
import coil3.svg.SvgDecoder
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

private const val MAX_DISK_CACHE_BYTES = 80L * 1024L * 1024L
private const val MEMORY_CACHE_PERCENT = 0.15
private const val IMAGE_HTTP_TIMEOUT_SECONDS = 20L

/**
 * Configures the process-wide Coil 3 singleton [ImageLoader] backed by OkHttp (with default
 * User-Agent header), animated GIF/WebP decoding, SVG decoding, and shared memory/disk caches.
 */
fun installRhoImageLoader(
    userAgentProvider: () -> String = { AppSettings.DEFAULT_FIREFOX_USER_AGENT },
) {
    SingletonImageLoader.setSafe { context ->
        buildRhoImageLoader(context = context, userAgentProvider = userAgentProvider)
    }
}

// Coil's default strategy can serve a cached 404 indefinitely, including on explicit retry.
@OptIn(ExperimentalCoilApi::class)
private object ImageCacheStrategy : CacheStrategy by CacheStrategy.DEFAULT {
    override suspend fun read(
        cacheResponse: NetworkResponse,
        networkRequest: NetworkRequest,
        options: Options,
    ): CacheStrategy.ReadResult = if (cacheResponse.code in 200..299) {
        CacheStrategy.ReadResult(cacheResponse)
    } else {
        CacheStrategy.ReadResult(networkRequest)
    }
}

@OptIn(ExperimentalCoilApi::class)
private fun buildRhoImageLoader(
    context: Context,
    userAgentProvider: () -> String,
): ImageLoader {
    val okHttpClient = OkHttpClient.Builder()
        .connectTimeout(IMAGE_HTTP_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(IMAGE_HTTP_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .callTimeout(IMAGE_HTTP_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .followRedirects(true)
        .addInterceptor { chain ->
            val req = chain.request()
            val builder = req.newBuilder()
            if (req.header("User-Agent").isNullOrBlank()) {
                val ua = userAgentProvider().ifBlank { AppSettings.DEFAULT_FIREFOX_USER_AGENT }
                builder.header("User-Agent", ua)
            }
            chain.proceed(builder.build())
        }
        .build()

    return ImageLoader.Builder(context)
        .components {
            add(OkHttpNetworkFetcherFactory(callFactory = { okHttpClient }, cacheStrategy = { ImageCacheStrategy }))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                add(AnimatedImageDecoder.Factory())
            } else {
                add(GifDecoder.Factory())
            }
            add(SvgDecoder.Factory())
        }
        .memoryCache {
            MemoryCache.Builder()
                .maxSizePercent(context, MEMORY_CACHE_PERCENT)
                .build()
        }
        .diskCache {
            DiskCache.Builder()
                .directory(File(context.cacheDir, "image_cache"))
                .maxSizeBytes(MAX_DISK_CACHE_BYTES)
                .build()
        }
        .crossfade(true)
        .build()
}

/**
 * Normalizes a raw image source string into a Coil 3 model object, wrapping bare local file
 * paths into [File] so Coil's `FileUriFetcher` handles them uniformly alongside `content://`,
 * `file://`, `http(s)://`, and `data:` URIs.
 */
internal fun toCoilImageModel(uriString: String): Any {
    val trimmed = uriString.trim()
    val hasScheme = trimmed.startsWith("http://", ignoreCase = true) ||
        trimmed.startsWith("https://", ignoreCase = true) ||
        trimmed.startsWith("content://", ignoreCase = true) ||
        trimmed.startsWith("file://", ignoreCase = true) ||
        trimmed.startsWith("data:", ignoreCase = true) ||
        trimmed.startsWith("android.resource://", ignoreCase = true)
    return if (hasScheme) trimmed else File(trimmed)
}

/**
 * Resolved Markdown media target after security validation.
 * Only remote HTTP(S) images, base64 `data:image/...` URIs, and files strictly inside the
 * active conversation's sandboxed workspace directory are permitted (`file://` and `content://` remain blocked).
 */
internal sealed interface ResolvedMarkdownMedia {
    data class RemoteImage(val url: String) : ResolvedMarkdownMedia
    data class DataImage(val dataUrl: String) : ResolvedMarkdownMedia
    data class LocalImage(val file: File) : ResolvedMarkdownMedia
    data class LocalVideo(val file: File) : ResolvedMarkdownMedia
    data class LocalAudio(val file: File) : ResolvedMarkdownMedia
}

private val WORKSPACE_VIDEO_EXTENSIONS = setOf("mp4", "webm", "mov", "mkv", "m4v", "3gp")
private val WORKSPACE_AUDIO_EXTENSIONS = setOf("mp3", "wav", "ogg", "opus", "m4a", "flac", "aac")
private val WORKSPACE_IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp", "svg", "avif", "heic", "heif")

internal fun resolveSafeMarkdownMedia(
    raw: String,
    workspaceRoot: File?,
): ResolvedMarkdownMedia? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
        val afterScheme = trimmed.substringAfter("://")
        val host = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
        return if (host.isNotBlank() && !host.any { it.isWhitespace() }) {
            ResolvedMarkdownMedia.RemoteImage(trimmed)
        } else {
            null
        }
    }
    if (trimmed.startsWith("data:", ignoreCase = true)) {
        val commaIdx = trimmed.indexOf(',')
        if (commaIdx <= 5) return null
        val meta = trimmed.substring(5, commaIdx)
        val payload = trimmed.substring(commaIdx + 1)
        return if (meta.startsWith("image/", ignoreCase = true) &&
            meta.contains(";base64", ignoreCase = true) &&
            payload.isNotBlank()
        ) {
            ResolvedMarkdownMedia.DataImage(trimmed)
        } else {
            null
        }
    }

    // Strictly reject arbitrary schemes (`file://`, `content://`, `javascript:`, etc.) except `workspace://`.
    val schemeIdx = trimmed.indexOf("://")
    val isWorkspaceUri = trimmed.startsWith(WorkspaceFs.WORKSPACE_URI_SCHEME, ignoreCase = true)
    if (schemeIdx > 0 && !isWorkspaceUri) return null
    if (':' in trimmed.substringBefore('/') && !isWorkspaceUri) return null

    if (workspaceRoot == null || !workspaceRoot.isDirectory) return null
    val pathNoQuery = trimmed.substringBefore('?').substringBefore('#')
    val resolved = runCatching {
        WorkspaceFs(workspaceRoot).resolve(pathNoQuery)
    }.getOrNull() ?: return null
    if (!resolved.isFile) return null

    val ext = resolved.extension.lowercase()
    return when {
        ext in WORKSPACE_VIDEO_EXTENSIONS -> ResolvedMarkdownMedia.LocalVideo(resolved)
        ext in WORKSPACE_AUDIO_EXTENSIONS -> ResolvedMarkdownMedia.LocalAudio(resolved)
        ext in WORKSPACE_IMAGE_EXTENSIONS -> ResolvedMarkdownMedia.LocalImage(resolved)
        else -> {
            val mime = WorkspaceFs.sniffMime(resolved)
            when {
                mime.startsWith("video/") -> ResolvedMarkdownMedia.LocalVideo(resolved)
                mime.startsWith("audio/") -> ResolvedMarkdownMedia.LocalAudio(resolved)
                mime.startsWith("image/") -> ResolvedMarkdownMedia.LocalImage(resolved)
                else -> null
            }
        }
    }
}

/**
 * Restricts Markdown-referenced images to remote HTTP(S) URLs and base64 `data:image/...` URIs
 * so model outputs cannot trigger local `file://` or `content://` reads.
 */
internal fun isSafeMarkdownImageUrl(raw: String, workspaceRoot: File? = null): Boolean =
    resolveSafeMarkdownMedia(raw, workspaceRoot) != null
