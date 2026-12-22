package app.rho.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.util.LruCache
import android.util.Size
import androidx.compose.foundation.Image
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.rho.core.model.Attachment
import app.rho.core.model.Modality
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

internal fun Attachment.isImageAttachment(): Boolean =
    modality == Modality.IMAGE || mimeType.startsWith("image/", ignoreCase = true)

private object AttachmentThumbnailCache {
    // Keep up to ~12 MB of decoded small thumbnails in memory so scrolling stays smooth.
    private val cache = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun get(key: String): Bitmap? = cache.get(key)

    fun put(key: String, bitmap: Bitmap) {
        cache.put(key, bitmap)
    }
}

@Composable
internal fun AttachmentThumbnailImage(
    attachment: Attachment,
    maxSizePx: Int,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    preserveAspectRatio: Boolean = false,
) {
    val context = LocalContext.current
    val cacheKey = "${attachment.uri}@$maxSizePx"
    var bitmap by remember(cacheKey) { mutableStateOf(AttachmentThumbnailCache.get(cacheKey)) }
    var failed by remember(cacheKey) { mutableStateOf(false) }

    LaunchedEffect(cacheKey) {
        if (bitmap != null) return@LaunchedEffect
        val loaded = withContext(Dispatchers.IO) {
            decodeAttachmentThumbnail(context, attachment.uri, maxSizePx)
        }
        if (loaded != null) {
            AttachmentThumbnailCache.put(cacheKey, loaded)
            bitmap = loaded
        } else {
            failed = true
        }
    }

    val aspectModifier = if (preserveAspectRatio && bitmap != null && bitmap!!.height > 0) {
        val ratio = (bitmap!!.width.toFloat() / bitmap!!.height.toFloat()).coerceIn(0.45f, 2.2f)
        Modifier.aspectRatio(ratio)
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .then(aspectModifier)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        val bmp = bitmap
        when {
            bmp != null -> Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = attachment.displayName,
                contentScale = contentScale,
                modifier = Modifier.fillMaxSize(),
            )
            failed -> Icon(
                imageVector = Icons.Outlined.BrokenImage,
                contentDescription = attachment.displayName,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

private fun decodeAttachmentThumbnail(context: Context, uriString: String, maxSizePx: Int): Bitmap? {
    return runCatching {
        val uri = Uri.parse(uriString)
        if (uri.scheme == "content") {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                runCatching {
                    context.contentResolver.loadThumbnail(uri, Size(maxSizePx, maxSizePx), null)
                }.getOrNull()?.let { return@runCatching it }
            }
            decodeSampledStream(
                openStream = { context.contentResolver.openInputStream(uri) },
                maxSizePx = maxSizePx,
            )
        } else {
            val filePath = if (uri.scheme == "file") uri.path else uriString
            val file = filePath?.let(::File)?.takeIf { it.exists() } ?: return@runCatching null
            decodeSampledStream(
                openStream = { file.inputStream() },
                maxSizePx = maxSizePx,
            )
        }
    }.getOrNull()
}

private fun decodeSampledStream(
    openStream: () -> java.io.InputStream?,
    maxSizePx: Int,
): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    openStream()?.use { BitmapFactory.decodeStream(it, null, bounds) } ?: return null
    val srcW = bounds.outWidth
    val srcH = bounds.outHeight
    if (srcW <= 0 || srcH <= 0) return null

    var sample = 1
    while (srcW / (sample * 2) >= maxSizePx && srcH / (sample * 2) >= maxSizePx) {
        sample *= 2
    }
    val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
    return openStream()?.use { BitmapFactory.decodeStream(it, null, decodeOpts) }
}
