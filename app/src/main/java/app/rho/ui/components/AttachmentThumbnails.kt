package app.rho.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.rho.core.model.Attachment
import app.rho.core.model.Modality
import coil3.compose.SubcomposeAsyncImage
import coil3.compose.SubcomposeAsyncImageContent
import coil3.request.ImageRequest

internal fun Attachment.isImageAttachment(): Boolean =
    modality == Modality.IMAGE || mimeType.startsWith("image/", ignoreCase = true)

@Composable
internal fun AttachmentThumbnailImage(
    attachment: Attachment,
    maxSizePx: Int,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    preserveAspectRatio: Boolean = false,
) {
    val context = LocalContext.current
    var aspectRatio by remember(attachment.uri) { mutableFloatStateOf(0f) }

    val request = remember(context, attachment.uri, maxSizePx) {
        ImageRequest.Builder(context)
            .data(toCoilImageModel(attachment.uri))
            .size(maxSizePx)
            .build()
    }

    val aspectModifier = if (preserveAspectRatio && aspectRatio > 0f) {
        Modifier.aspectRatio(aspectRatio.coerceIn(0.45f, 2.2f))
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .then(aspectModifier)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        SubcomposeAsyncImage(
            model = request,
            contentDescription = attachment.displayName,
            contentScale = contentScale,
            onSuccess = { state ->
                val img = state.result.image
                if (img.width > 0 && img.height > 0) {
                    aspectRatio = img.width.toFloat() / img.height.toFloat()
                }
            },
            loading = {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    LoadingFeedback("正在加载缩略图", compact = true)
                }
            },
            error = {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.BrokenImage,
                        contentDescription = "缩略图加载失败",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            },
            success = {
                SubcomposeAsyncImageContent(modifier = Modifier.fillMaxSize())
            },
            modifier = Modifier.fillMaxSize(),
        )
    }
}
