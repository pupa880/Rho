package app.rho.ui.components.markdown

import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.LruCache
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import app.rho.core.protocol.WorkspaceFs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

private data class AudioMetaEntry(
    val durationMs: Long?,
    val title: String?,
    val artist: String?,
)

private val AUDIO_META_CACHE = LruCache<String, AudioMetaEntry>(64)

private suspend fun loadAudioMeta(file: File): AudioMetaEntry = withContext(Dispatchers.IO) {
    val cacheKey = "${file.absolutePath}:${file.lastModified()}:${file.length()}"
    AUDIO_META_CACHE.get(cacheKey)?.let { return@withContext it }

    val entry = runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            val dur = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?.takeIf { it > 0L }
            val title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
            val artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
            AudioMetaEntry(durationMs = dur, title = title, artist = artist)
        } finally {
            try {
                retriever.release()
            } catch (_: Throwable) {
            }
        }
    }.getOrElse { AudioMetaEntry(durationMs = null, title = null, artist = null) }

    AUDIO_META_CACHE.put(cacheKey, entry)
    entry
}

/**
 * Ensures only a single inline [MarkdownAudioCard] plays audio at a time so multiple cards
 * in the same conversation never overlap.
 */
private object AudioPlaybackCoordinator {
    private var activeToken: Any? = null
    private var activePause: (() -> Unit)? = null

    fun claim(token: Any, onPause: () -> Unit) {
        if (activeToken != null && activeToken !== token) {
            activePause?.invoke()
        }
        activeToken = token
        activePause = onPause
    }

    fun release(token: Any) {
        if (activeToken === token) {
            activeToken = null
            activePause = null
        }
    }
}

/**
 * Compact inline Material 3 audio player card for workspace audio files rendered via Markdown
 * `![title](uploads/clip.mp3)`. Lazily initializes Media3 [ExoPlayer] on first play and stops
 * polling whenever paused so idle cards consume 0% CPU.
 */
@Composable
internal fun MarkdownAudioCard(
    file: File,
    alt: String,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val fileKey = remember(file.absolutePath, file.lastModified(), file.length()) {
        "${file.absolutePath}:${file.lastModified()}:${file.length()}"
    }
    val meta by produceState<AudioMetaEntry?>(initialValue = null, key1 = fileKey) {
        value = loadAudioMeta(file)
    }

    val coordinatorToken = remember(fileKey) { Any() }
    var player by remember(fileKey) { mutableStateOf<ExoPlayer?>(null) }
    var isPlaying by remember(fileKey) { mutableStateOf(false) }
    var isBuffering by remember(fileKey) { mutableStateOf(false) }
    var playbackError by remember(fileKey) { mutableStateOf<String?>(null) }
    var positionMs by remember(fileKey) { mutableLongStateOf(0L) }
    var knownDurationMs by remember(fileKey) { mutableLongStateOf(0L) }
    var scrubbing by remember(fileKey) { mutableStateOf(false) }
    var scrubPositionMs by remember(fileKey) { mutableLongStateOf(0L) }

    LaunchedEffect(meta?.durationMs) {
        val probed = meta?.durationMs ?: 0L
        if (probed > 0L && knownDurationMs <= 0L) {
            knownDurationMs = probed
        }
    }

    fun ensurePlayer(): ExoPlayer {
        player?.let { return it }
        return ExoPlayer.Builder(context).build().apply {
            addListener(object : Player.Listener {
                override fun onIsPlayingChanged(playing: Boolean) {
                    isPlaying = playing
                    if (!playing) {
                        AudioPlaybackCoordinator.release(coordinatorToken)
                    }
                }

                override fun onPlaybackStateChanged(state: Int) {
                    isBuffering = state == Player.STATE_BUFFERING
                    val dur = duration
                    if (dur > 0L) knownDurationMs = dur
                    if (state == Player.STATE_ENDED) {
                        seekTo(0L)
                        pause()
                        positionMs = 0L
                        isPlaying = false
                        AudioPlaybackCoordinator.release(coordinatorToken)
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    isPlaying = false
                    isBuffering = false
                    playbackError = error.errorCodeName
                    AudioPlaybackCoordinator.release(coordinatorToken)
                }
            })
            setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
            prepare()
            if (positionMs > 0L) {
                seekTo(positionMs)
            }
            player = this
        }
    }

    fun togglePlayPause() {
        playbackError = null
        val active = ensurePlayer()
        if (active.isPlaying) {
            active.pause()
        } else {
            AudioPlaybackCoordinator.claim(coordinatorToken) { active.pause() }
            if (active.playbackState == Player.STATE_ENDED) {
                active.seekTo(0L)
            }
            active.play()
        }
    }

    // Poll playback position ONLY while actively playing so paused/idle cards do zero work.
    LaunchedEffect(player, isPlaying) {
        val active = player ?: return@LaunchedEffect
        while (isPlaying) {
            if (!scrubbing) {
                positionMs = active.currentPosition.coerceAtLeast(0L)
                val dur = active.duration
                if (dur > 0L) knownDurationMs = dur
            }
            delay(200L)
        }
    }

    DisposableEffect(fileKey) {
        onDispose {
            AudioPlaybackCoordinator.release(coordinatorToken)
            player?.release()
            player = null
        }
    }

    val displayTitle = remember(alt, meta, file.name) {
        alt.trim().ifBlank { meta?.title ?: file.name }
    }
    val subtitle = remember(meta, file.name, file.length(), playbackError) {
        if (playbackError != null) {
            "音频播放失败"
        } else {
            buildList {
                meta?.artist?.let(::add)
                if (displayTitle != file.name) add(file.name)
                add(WorkspaceFs.formatHumanSize(file.length()))
            }.joinToString(" · ")
        }
    }
    val effectivePos = if (scrubbing) scrubPositionMs else positionMs
    val effectiveDuration = knownDurationMs.coerceAtLeast(0L)
    val sliderFraction = if (effectiveDuration > 0L) {
        (effectivePos.toFloat() / effectiveDuration.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                onClick = ::togglePlayPause,
                shape = CircleShape,
                color = if (playbackError != null) {
                    MaterialTheme.colorScheme.errorContainer
                } else {
                    MaterialTheme.colorScheme.primary
                },
                modifier = Modifier.size(40.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    when {
                        isBuffering -> CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                        playbackError != null -> Icon(
                            imageVector = Icons.Outlined.ErrorOutline,
                            contentDescription = "重试播放",
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.size(22.dp),
                        )
                        isPlaying -> Icon(
                            imageVector = Icons.Outlined.Pause,
                            contentDescription = "暂停",
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(22.dp),
                        )
                        else -> Icon(
                            imageVector = Icons.Outlined.PlayArrow,
                            contentDescription = "播放",
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.AudioFile,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = displayTitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = formatAudioTime(effectivePos, effectiveDuration),
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }

                Slider(
                    value = sliderFraction,
                    enabled = effectiveDuration > 0L,
                    onValueChange = { fraction ->
                        scrubbing = true
                        scrubPositionMs = (fraction * effectiveDuration).toLong().coerceIn(0L, effectiveDuration)
                    },
                    onValueChangeFinished = {
                        val target = scrubPositionMs
                        positionMs = target
                        scrubbing = false
                        player?.seekTo(target)
                    },
                    modifier = Modifier.fillMaxWidth(),
                )

                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (playbackError != null) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private fun formatAudioTime(positionMs: Long, durationMs: Long): String {
    val posStr = formatClockSeconds(positionMs)
    val durStr = if (durationMs > 0L) formatClockSeconds(durationMs) else "--:--"
    return "$posStr / $durStr"
}

private fun formatClockSeconds(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    } else {
        String.format(Locale.US, "%02d:%02d", m, s)
    }
}
