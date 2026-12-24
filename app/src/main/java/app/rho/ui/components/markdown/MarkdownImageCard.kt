package app.rho.ui.components.markdown

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.rho.ui.components.ImageViewerDialog
import app.rho.ui.components.ImageViewerItem
import app.rho.ui.components.ImageViewerRequest
import app.rho.ui.components.isSafeMarkdownImageUrl
import coil3.compose.SubcomposeAsyncImage
import coil3.compose.SubcomposeAsyncImageContent
import coil3.request.ImageRequest
import com.mikepenz.markdown.coil3.Coil3ImageTransformerImpl
import com.mikepenz.markdown.model.ImageData
import com.mikepenz.markdown.model.ImageTransformer
import com.mikepenz.markdown.model.ImageWidth
import com.mikepenz.markdown.model.PlaceholderConfig
import com.mikepenz.markdown.model.ReferenceLinkHandler
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.ast.findChildOfType
import org.intellij.markdown.ast.getTextInNode

private val TRANSPARENT_EMPTY_PAINTER = ColorPainter(Color.Transparent)
private val MAX_MARKDOWN_IMAGE_HEIGHT = 600.dp

/**
 * Wraps [Coil3ImageTransformerImpl] so inline Markdown images reuse Coil 3 (HTTP/HTTPS, Base64,
 * GIF, SVG) while strictly blocking local `file://` and `content://` schemes.
 */
internal object SafeMarkdownImageTransformer : ImageTransformer {
    @Composable
    override fun transform(link: String): ImageData {
        if (!isSafeMarkdownImageUrl(link)) {
            return ImageData(painter = TRANSPARENT_EMPTY_PAINTER)
        }
        return Coil3ImageTransformerImpl.transform(link)
    }

    @Composable
    override fun intrinsicSize(painter: Painter): Size =
        Coil3ImageTransformerImpl.intrinsicSize(painter)

    override fun placeholderConfig(
        link: String,
        density: Density,
        containerSize: Size,
        imageWidth: ImageWidth,
        imageSize: Size,
        imageSizeChanged: ((String, Size) -> Unit)?,
    ): PlaceholderConfig = Coil3ImageTransformerImpl.placeholderConfig(
        link = link,
        density = density,
        containerSize = containerSize,
        imageWidth = imageWidth,
        imageSize = imageSize,
        imageSizeChanged = imageSizeChanged,
    )
}

internal data class MarkdownImageTarget(
    val url: String,
    val alt: String,
)

internal fun extractMarkdownImageTarget(
    content: String,
    imageNode: ASTNode,
    referenceLinkHandler: ReferenceLinkHandler,
): MarkdownImageTarget? {
    val inlineLink = imageNode.findChildOfType(MarkdownElementTypes.INLINE_LINK)
    if (inlineLink != null) {
        val rawDest = inlineLink.findChildOfType(MarkdownElementTypes.LINK_DESTINATION)
            ?.getTextInNode(content)
            ?.toString()
            ?.trim()
            ?.removeSurrounding("<", ">")
            .orEmpty()
        val alt = inlineLink.findChildOfType(MarkdownElementTypes.LINK_TEXT)
            ?.getTextInNode(content)
            ?.toString()
            ?.trim()
            ?.removeSurrounding("[", "]")
            .orEmpty()
        if (rawDest.isNotEmpty()) return MarkdownImageTarget(url = rawDest, alt = alt)
    }

    val refLink = imageNode.findChildOfType(MarkdownElementTypes.FULL_REFERENCE_LINK)
        ?: imageNode.findChildOfType(MarkdownElementTypes.SHORT_REFERENCE_LINK)
    if (refLink != null) {
        val label = refLink.findChildOfType(MarkdownElementTypes.LINK_LABEL)
            ?.getTextInNode(content)
            ?.toString()
            .orEmpty()
        val alt = refLink.findChildOfType(MarkdownElementTypes.LINK_TEXT)
            ?.getTextInNode(content)
            ?.toString()
            ?.trim()
            ?.removeSurrounding("[", "]")
            .orEmpty()
        val resolved = if (label.isNotEmpty()) referenceLinkHandler.find(label) else ""
        if (resolved.isNotBlank()) return MarkdownImageTarget(url = resolved.trim(), alt = alt)
    }

    val directDest = imageNode.findChildOfType(MarkdownElementTypes.LINK_DESTINATION)
        ?.getTextInNode(content)
        ?.toString()
        ?.trim()
        ?.removeSurrounding("<", ">")
        .orEmpty()
    return if (directDest.isNotEmpty()) MarkdownImageTarget(url = directDest, alt = "") else null
}

@Composable
internal fun MarkdownImageCard(
    url: String,
    alt: String,
    isStreaming: Boolean,
    modifier: Modifier = Modifier,
) {
    val isSafe = remember(url) { isSafeMarkdownImageUrl(url) }
    var viewerRequest by remember { mutableStateOf<ImageViewerRequest?>(null) }

    if (!isSafe) {
        if (isStreaming) {
            MarkdownImagePlaceholder(text = "正在加载图片…", showSpinner = true, modifier = modifier)
        } else {
            MarkdownImagePlaceholder(
                text = alt.ifBlank { "不支持的图片链接" },
                showSpinner = false,
                modifier = modifier,
            )
        }
        return
    }

    val context = LocalContext.current
    var aspectRatio by remember(url) { mutableFloatStateOf(0f) }
    val request = remember(context, url) {
        ImageRequest.Builder(context)
            .data(url)
            .build()
    }
    val shape = RoundedCornerShape(12.dp)
    val aspectModifier = if (aspectRatio > 0f) {
        Modifier.aspectRatio(aspectRatio.coerceIn(0.45f, 3.0f))
    } else {
        Modifier.fillMaxWidth()
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Surface(
            shape = shape,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = MAX_MARKDOWN_IMAGE_HEIGHT)
                .clip(shape)
                .clickable {
                    viewerRequest = ImageViewerRequest(
                        items = listOf(ImageViewerItem(uri = url, title = alt.ifBlank { "图片" })),
                        initialIndex = 0,
                    )
                },
        ) {
            SubcomposeAsyncImage(
                model = request,
                contentDescription = alt.ifBlank { "图片" },
                contentScale = ContentScale.Fit,
                onSuccess = { state ->
                    val img = state.result.image
                    if (img.width > 0 && img.height > 0) {
                        aspectRatio = img.width.toFloat() / img.height.toFloat()
                    }
                },
                loading = {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(140.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(22.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                },
                error = {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.BrokenImage,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = alt.ifBlank { "图片加载失败" },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                success = {
                    SubcomposeAsyncImageContent(
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(aspectModifier),
                    )
                },
                modifier = Modifier.fillMaxWidth(),
            )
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

    viewerRequest?.let { req ->
        ImageViewerDialog(
            request = req,
            onDismiss = { viewerRequest = null },
        )
    }
}

@Composable
private fun MarkdownImagePlaceholder(
    text: String,
    showSpinner: Boolean,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (showSpinner) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 1.8.dp,
                    color = MaterialTheme.colorScheme.primary,
                )
            } else {
                Icon(
                    imageVector = Icons.Outlined.BrokenImage,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
