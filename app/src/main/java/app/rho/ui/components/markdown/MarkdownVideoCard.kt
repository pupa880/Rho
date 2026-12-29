package app.rho.ui.components.markdown

import android.media.MediaMetadataRetriever
import android.util.LruCache
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.rho.ui.components.VideoPlayerDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

private data class VideoThumbEntry(
    val thumbnail: ImageBitmap?,
    val aspectRatio: Float,
    val durationMs: Long?,
    val approxBytes: Int,
)

private val VIDEO_THUMB_CACHE = object : LruCache<String, VideoThumbEntry>(16 * 1024 * 1024) {
    override fun sizeOf(key: String, value: VideoThumbEntry): Int = value.approxBytes.coerceAtLeast(1024)
}

private suspend fun loadVideoThumb(file: File): VideoThumbEntry = withContext(Dispatchers.IO) {
    val cacheKey = "${file.absolutePath}:${file.lastModified()}:${file.length()}"
    VIDEO_THUMB_CACHE.get(cacheKey)?.let { return@withContext it }

    val entry = runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            val dur = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val effW = if (rot == 90 || rot == 270) h else w
            val effH = if (rot == 90 || rot == 270) w else h
            val ratio = if (effW > 0 && effH > 0) (effW.toFloat() / effH.toFloat()).coerceIn(0.55f, 2.2f) else 16f / 9f
            val bmp = retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            val bytes = bmp?.allocationByteCount ?: 1024
            VideoThumbEntry(
                thumbnail = bmp?.asImageBitmap(),
                aspectRatio = ratio,
                durationMs = dur,
                approxBytes = bytes,
            )
        } finally {
            runCatching { retriever.release() }
        }
    }.getOrElse {
        VideoThumbEntry(thumbnail = null, aspectRatio = 16f / 9f, durationMs = null, approxBytes = 1024)
    }

    VIDEO_THUMB_CACHE.put(cacheKey, entry)
    entry
}

private fun formatVideoDuration(ms: Long): String {
    val totalSec = ((ms + 500L) / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0) {
        String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    } else {
        String.format(Locale.US, "%d:%02d", m, s)
    }
}

/**
 * Lightweight thumbnail card for a local workspace video rendered inside Markdown.
 * Tapping opens the fullscreen [VideoPlayerDialog] so LazyColumn scrolling stays completely smooth.
 */
@Composable
internal fun MarkdownVideoCard(
    file: File,
    alt: String,
    modifier: Modifier = Modifier,
) {
    var showPlayer by remember(file.absolutePath) { mutableStateOf(false) }
    val thumb by produceState<VideoThumbEntry?>(initialValue = null, key1 = file.absolutePath, key2 = file.lastModified()) {
        value = loadVideoThumb(file)
    }
    val ratio = thumb?.aspectRatio ?: (16f / 9f)
    val title = alt.ifBlank { file.name }

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 360.dp)
                .aspectRatio(ratio)
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClickLabel = "播放视频") { showPlayer = true },
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                val bitmap = thumb?.thumbnail
                Crossfade(
                    targetState = bitmap,
                    animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
                    label = "video_card_thumb",
                ) { frame ->
                    if (frame != null) {
                        Box(modifier = Modifier.fillMaxSize()) {
                            Image(
                                bitmap = frame,
                                contentDescription = title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(Color.Black.copy(alpha = 0.22f)),
                            )
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Videocam,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                                modifier = Modifier.size(40.dp),
                            )
                        }
                    }
                }

                Surface(
                    shape = CircleShape,
                    color = Color.Black.copy(alpha = 0.62f),
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(54.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Outlined.PlayArrow,
                            contentDescription = "播放",
                            tint = Color.White,
                            modifier = Modifier.size(32.dp),
                        )
                    }
                }

                val durationMs = thumb?.durationMs?.takeIf { it > 0L }
                androidx.compose.animation.AnimatedVisibility(
                    visible = durationMs != null,
                    enter = fadeIn(tween(160, easing = FastOutSlowInEasing)),
                    exit = fadeOut(tween(120)),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(8.dp),
                ) {
                    if (durationMs != null) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = Color.Black.copy(alpha = 0.68f),
                        ) {
                            Text(
                                text = formatVideoDuration(durationMs),
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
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

    if (showPlayer) {
        VideoPlayerDialog(
            file = file,
            title = title,
            onDismiss = { showPlayer = false },
        )
    }
}
