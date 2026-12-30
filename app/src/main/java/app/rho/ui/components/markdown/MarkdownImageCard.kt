package app.rho.ui.components.markdown

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import app.rho.ui.icons.RhoIcons
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isUnspecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.rho.ui.components.FastMarkdownMediaLookup
import app.rho.ui.components.ImageViewerDialog
import app.rho.ui.components.ImageViewerItem
import app.rho.ui.components.ImageViewerRequest
import app.rho.ui.components.LoadingFeedback
import app.rho.ui.components.ResolvedMarkdownMedia
import app.rho.ui.components.imageReferer
import app.rho.ui.components.resolveFastMarkdownMedia
import app.rho.ui.components.resolveSafeMarkdownMedia
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import java.io.File
import coil3.compose.rememberAsyncImagePainter
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Precision
import com.mikepenz.markdown.compose.LocalMarkdownComponents
import com.mikepenz.markdown.compose.LocalMarkdownExtendedSpans
import com.mikepenz.markdown.compose.components.MarkdownComponentModel
import com.mikepenz.markdown.compose.elements.MarkdownParagraph
import com.mikepenz.markdown.model.DefaultMarkdownExtendedSpans
import com.mikepenz.markdown.model.ImageData
import com.mikepenz.markdown.model.ImageTransformer
import com.mikepenz.markdown.model.ImageWidth
import com.mikepenz.markdown.model.PlaceholderConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.ast.ASTNode

private val BLOCKED_IMAGE = ImageData(ColorPainter(Color.Transparent))
private val MAX_MARKDOWN_IMAGE_HEIGHT = 600.dp
private const val DEFAULT_IMAGE_ASPECT_RATIO = 16f / 9f
private const val MIN_IMAGE_ASPECT_RATIO = 0.45f
private const val MAX_IMAGE_ASPECT_RATIO = 3f
private const val IMAGE_STAGE_LOADING = 0
private const val IMAGE_STAGE_ERROR = 1
private const val IMAGE_STAGE_SUCCESS = 2
private const val MAX_ASPECT_RATIO_CACHE_ENTRIES = 512

private val IMAGE_ASPECT_RATIO_CACHE = object : LinkedHashMap<String, Float>(256, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Float>?): Boolean =
        size > MAX_ASPECT_RATIO_CACHE_ENTRIES
}

private fun imageAspectCacheKey(data: Any): String = when (data) {
    is File -> data.absolutePath
    is String -> if (data.startsWith("data:", ignoreCase = true)) {
        "data:${data.length}:${data.hashCode()}"
    } else {
        data
    }
    else -> data.toString()
}

internal fun cachedImageAspectRatio(key: String): Float? =
    synchronized(IMAGE_ASPECT_RATIO_CACHE) { IMAGE_ASPECT_RATIO_CACHE[key] }

internal fun cacheImageAspectRatio(key: String, ratio: Float) {
    synchronized(IMAGE_ASPECT_RATIO_CACHE) {
        IMAGE_ASPECT_RATIO_CACHE[key] = ratio
    }
}

/** Active conversation's workspace root directory lifted outside the chat LazyColumn for safe local media resolution. */
val LocalWorkspaceRoot = compositionLocalOf<File?> { null }

/** A standalone image can reserve its card before the network response supplies dimensions. */
internal fun standaloneImageNode(paragraph: ASTNode): ASTNode? =
    paragraph.children.singleOrNull()?.takeIf { it.type == MarkdownElementTypes.IMAGE }

private val NATIVE_SPAN_BACKGROUNDS = DefaultMarkdownExtendedSpans(null)

@Composable
internal fun RhoMarkdownParagraph(model: MarkdownComponentModel) {
    val image = standaloneImageNode(model.node)
    if (image != null) {
        LocalMarkdownComponents.current.image(model.copy(node = image))
    } else if (remember(model.node) { model.node.needsNativeCodeBackground() }) {
        // Let each Text paint its own code spans, so the caption cannot also tint the title.
        CompositionLocalProvider(LocalMarkdownExtendedSpans provides NATIVE_SPAN_BACKGROUNDS) {
            MarkdownParagraph(model.content, model.node, style = model.typography.paragraph)
        }
    } else {
        MarkdownParagraph(model.content, model.node, style = model.typography.paragraph)
    }
}

/**
 * The renderer probes intrinsicSize inside each inline placeholder before invoking inlineImage.
 * Draw the probe's painter here and leave that second slot empty to avoid two network requests.
 * Real dimensions still let the renderer promote large images to a full card.
 */
internal object SafeMarkdownImageTransformer : ImageTransformer {
    @Composable
    override fun transform(link: String): ImageData {
        val source = remember(link) { decodeMarkdownImageKey(link) } ?: return BLOCKED_IMAGE
        val url = source.url.trim().removeSurrounding("<", ">")
        val workspaceRoot = LocalWorkspaceRoot.current
        val media = rememberResolvedMarkdownMedia(url, workspaceRoot).media ?: return BLOCKED_IMAGE
        val coilData: Any = when (media) {
            is ResolvedMarkdownMedia.RemoteImage -> media.url
            is ResolvedMarkdownMedia.DataImage -> media.dataUrl
            is ResolvedMarkdownMedia.LocalImage -> media.file
            is ResolvedMarkdownMedia.LocalVideo,
            is ResolvedMarkdownMedia.LocalAudio,
            -> return BLOCKED_IMAGE
        }
        // Bound the probe to the largest card we can show, even for full-resolution photos.
        val context = LocalContext.current
        val maxHeight = with(LocalDensity.current) { MAX_MARKDOWN_IMAGE_HEIGHT.roundToPx() }.coerceAtLeast(1)
        val width = LocalWindowInfo.current.containerSize.width.takeIf { it > 0 } ?: maxHeight
        val request = remember(context, coilData, source.referer, width, maxHeight) {
            ImageRequest.Builder(context)
                .data(coilData)
                .apply {
                    if (media is ResolvedMarkdownMedia.RemoteImage) imageReferer(media.url, source.referer)
                }
                .size(width, maxHeight)
                .precision(Precision.INEXACT)
                .build()
        }
        return ImageData(rememberAsyncImagePainter(request))
    }

    @Composable
    override fun intrinsicSize(painter: Painter): Size {
        if (painter !is AsyncImagePainter) {
            Icon(RhoIcons.BrokenImage, "不支持的图片链接", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            return Size.Unspecified
        }
        val state by painter.state.collectAsState()
        when (val current = state) {
            is AsyncImagePainter.State.Success -> {
                Image(painter, "图片", Modifier.fillMaxSize())
                return current.painter.intrinsicSize
            }
            is AsyncImagePainter.State.Error -> Icon(
                RhoIcons.Refresh,
                "图片加载失败，点击重试",
                Modifier.fillMaxSize().clickable(onClickLabel = "重试", onClick = painter::restart),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                LoadingFeedback("正在加载图片", compact = true)
            }
        }
        return Size.Unspecified
    }

    override fun placeholderConfig(
        link: String,
        density: Density,
        containerSize: Size,
        imageWidth: ImageWidth,
        imageSize: Size,
        imageSizeChanged: ((String, Size) -> Unit)?,
    ): PlaceholderConfig {
        if (imageSize.isUnspecified) return PlaceholderConfig(Size(24f, 24f))
        return super.placeholderConfig(link, density, containerSize, imageWidth, imageSize, imageSizeChanged)
    }
}

private data class MediaResolutionState(
    val media: ResolvedMarkdownMedia?,
    val isResolving: Boolean,
)

@Composable
private fun rememberResolvedMarkdownMedia(
    url: String,
    workspaceRoot: File?,
): MediaResolutionState {
    val fast = remember(url, workspaceRoot) { resolveFastMarkdownMedia(url, workspaceRoot) }
    return when (fast) {
        is FastMarkdownMediaLookup.Resolved -> MediaResolutionState(fast.media, isResolving = false)
        FastMarkdownMediaLookup.Blocked -> MediaResolutionState(null, isResolving = false)
        FastMarkdownMediaLookup.NeedsWorkspaceLookup -> {
            val resolved by produceState(
                initialValue = MediaResolutionState(null, isResolving = true),
                key1 = url,
                key2 = workspaceRoot,
            ) {
                val found = withContext(Dispatchers.IO) {
                    resolveSafeMarkdownMedia(url, workspaceRoot)
                }
                value = MediaResolutionState(found, isResolving = false)
            }
            resolved
        }
    }
}

@Composable
internal fun MarkdownImageCard(
    url: String,
    alt: String,
    isStreaming: Boolean,
    modifier: Modifier = Modifier,
    referer: String? = null,
) {
    val workspaceRoot = LocalWorkspaceRoot.current
    val resolution = rememberResolvedMarkdownMedia(url, workspaceRoot)
    val media = resolution.media
    if (media is ResolvedMarkdownMedia.LocalVideo) {
        MarkdownVideoCard(file = media.file, alt = alt, modifier = modifier)
        return
    }
    if (media is ResolvedMarkdownMedia.LocalAudio) {
        MarkdownAudioCard(file = media.file, alt = alt, modifier = modifier)
        return
    }
    var showViewer by remember(url) { mutableStateOf(false) }
    val title = alt.ifBlank { "图片" }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
            modifier = Modifier.fillMaxWidth().heightIn(max = MAX_MARKDOWN_IMAGE_HEIGHT),
        ) {
            when (media) {
                is ResolvedMarkdownMedia.RemoteImage ->
                    MarkdownAsyncImage(data = media.url, remoteUrlForReferer = media.url, title = title, referer = referer, onOpen = { showViewer = true })
                is ResolvedMarkdownMedia.DataImage ->
                    MarkdownAsyncImage(data = media.dataUrl, remoteUrlForReferer = null, title = title, referer = null, onOpen = { showViewer = true })
                is ResolvedMarkdownMedia.LocalImage ->
                    MarkdownAsyncImage(data = media.file, remoteUrlForReferer = null, title = title, referer = null, onOpen = { showViewer = true })
                null -> if (isStreaming || resolution.isResolving) ImageLoadingPlaceholder() else ImageFailure()
            }
        }
        if (alt.isNotBlank()) {
            Text(
                text = alt,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }

    if (showViewer && media != null) {
        val viewerUri = when (media) {
            is ResolvedMarkdownMedia.RemoteImage -> media.url
            is ResolvedMarkdownMedia.DataImage -> media.dataUrl
            is ResolvedMarkdownMedia.LocalImage -> media.file.absolutePath
        }
        val viewerReferer = if (media is ResolvedMarkdownMedia.RemoteImage) referer else null
        ImageViewerDialog(
            request = remember(viewerUri, title, viewerReferer) {
                ImageViewerRequest(listOf(ImageViewerItem(uri = viewerUri, title = title, referer = viewerReferer)), initialIndex = 0)
            },
            onDismiss = { showViewer = false },
        )
    }
}

@Composable
private fun MarkdownAsyncImage(
    data: Any,
    remoteUrlForReferer: String?,
    title: String,
    referer: String?,
    onOpen: () -> Unit,
) {
    val context = LocalContext.current
    val maxHeightPx = with(LocalDensity.current) { MAX_MARKDOWN_IMAGE_HEIGHT.roundToPx() }.coerceAtLeast(1)
    val targetWidthPx = LocalWindowInfo.current.containerSize.width.takeIf { it > 0 } ?: maxHeightPx
    val aspectKey = remember(data) { imageAspectCacheKey(data) }
    var aspectRatio by remember(aspectKey) {
        mutableFloatStateOf(cachedImageAspectRatio(aspectKey) ?: DEFAULT_IMAGE_ASPECT_RATIO)
    }
    var loadStage by remember(data, referer) { mutableIntStateOf(IMAGE_STAGE_LOADING) }
    var retryNonce by remember(data, referer) { mutableIntStateOf(0) }

    val request = remember(context, data, remoteUrlForReferer, referer, targetWidthPx, maxHeightPx) {
        ImageRequest.Builder(context)
            .data(data)
            .apply {
                if (remoteUrlForReferer != null) imageReferer(remoteUrlForReferer, referer)
            }
            .size(targetWidthPx, maxHeightPx)
            .precision(Precision.INEXACT)
            .crossfade(180)
            .build()
    }

    if (loadStage == IMAGE_STAGE_ERROR) {
        ImageFailure(
            onRetry = {
                loadStage = IMAGE_STAGE_LOADING
                retryNonce++
            },
        )
        return
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(aspectRatio)
            .then(
                if (loadStage == IMAGE_STAGE_SUCCESS) {
                    Modifier.clickable(onClickLabel = "查看大图", onClick = onOpen)
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        key(retryNonce) {
            AsyncImage(
                model = request,
                contentDescription = title,
                contentScale = ContentScale.Fit,
                onLoading = { loadStage = IMAGE_STAGE_LOADING },
                onSuccess = { state ->
                    val image = state.result.image
                    if (image.width > 0 && image.height > 0) {
                        val ratio = (image.width.toFloat() / image.height.toFloat())
                            .coerceIn(MIN_IMAGE_ASPECT_RATIO, MAX_IMAGE_ASPECT_RATIO)
                        aspectRatio = ratio
                        cacheImageAspectRatio(aspectKey, ratio)
                    }
                    loadStage = IMAGE_STAGE_SUCCESS
                },
                onError = { loadStage = IMAGE_STAGE_ERROR },
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (loadStage == IMAGE_STAGE_LOADING) {
            LoadingFeedback("正在加载图片…")
        }
    }
}

@Composable
private fun ImageLoadingPlaceholder() {
    Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f), contentAlignment = Alignment.Center) {
        LoadingFeedback("正在加载图片…")
    }
}

@Composable
private fun ImageFailure(onRetry: (() -> Unit)? = null) {
    val tint = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = Modifier.fillMaxWidth()
            .then(if (onRetry == null) Modifier else Modifier.clickable(onClickLabel = "重试", onClick = onRetry))
            .padding(horizontal = 12.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        Icon(if (onRetry == null) RhoIcons.BrokenImage else RhoIcons.Refresh, null, Modifier.size(20.dp), tint)
        Text(
            if (onRetry == null) "不支持的图片链接" else "图片加载失败，点击重试",
            style = MaterialTheme.typography.bodyMedium,
            color = tint,
        )
    }
}
