package app.rho.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import app.rho.ui.icons.RhoIcons
import app.rho.ui.theme.RhoIconSize
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.rho.core.model.Attachment
import app.rho.core.model.Modality
import app.rho.ui.components.markdown.cacheImageAspectRatio
import app.rho.ui.components.markdown.cachedImageAspectRatio
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.size.Precision

private const val THUMB_STAGE_LOADING = 0
private const val THUMB_STAGE_ERROR = 1
private const val THUMB_STAGE_SUCCESS = 2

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
    var aspectRatio by remember(attachment.uri) {
        mutableFloatStateOf(cachedImageAspectRatio(attachment.uri) ?: 0f)
    }
    var loadStage by remember(attachment.uri, maxSizePx) { mutableIntStateOf(THUMB_STAGE_LOADING) }

    val request = remember(context, attachment.uri, maxSizePx) {
        ImageRequest.Builder(context)
            .data(toCoilImageModel(attachment.uri))
            .size(maxSizePx)
            .precision(Precision.INEXACT)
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
        AsyncImage(
            model = request,
            contentDescription = attachment.displayName,
            contentScale = contentScale,
            onLoading = { loadStage = THUMB_STAGE_LOADING },
            onSuccess = { state ->
                val img = state.result.image
                if (img.width > 0 && img.height > 0) {
                    val ratio = img.width.toFloat() / img.height.toFloat()
                    aspectRatio = ratio
                    cacheImageAspectRatio(attachment.uri, ratio)
                }
                loadStage = THUMB_STAGE_SUCCESS
            },
            onError = { loadStage = THUMB_STAGE_ERROR },
            modifier = Modifier.fillMaxSize(),
        )
        when (loadStage) {
            THUMB_STAGE_LOADING -> LoadingFeedback("正在加载缩略图", compact = true)
            THUMB_STAGE_ERROR -> Icon(
                imageVector = RhoIcons.BrokenImage,
                contentDescription = "缩略图加载失败",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(RhoIconSize.lg),
            )
        }
    }
}
