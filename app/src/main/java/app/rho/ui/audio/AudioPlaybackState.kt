package app.rho.ui.audio

import android.media.MediaMetadataRetriever
import android.util.LruCache
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

@Immutable
data class AudioMetaEntry(
    val durationMs: Long?,
    val title: String?,
    val artist: String?,
)

@Immutable
data class AudioSourceContext(
    val conversationId: String?,
    val itemKey: String?,
)

/**
 * Provides the owning conversation and LazyColumn item key to inline [MarkdownAudioCard]s
 * so tapping the persistent mini bar can scroll right back to the originating message chunk.
 */
val LocalAudioSourceContext = compositionLocalOf<AudioSourceContext?> { null }

@Immutable
data class AudioTrackSource(
    val trackKey: String,
    val file: File,
    val title: String,
    val artist: String? = null,
    val conversationId: String? = null,
    val itemKey: String? = null,
    val durationHintMs: Long? = null,
)

@Immutable
data class AudioPlaybackUiState(
    val activeTrack: AudioTrackSource? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val durationMs: Long = 0L,
    val errorMessage: String? = null,
    val errorTrackKey: String? = null,
)

private val AUDIO_META_CACHE = LruCache<String, AudioMetaEntry>(64)

fun buildAudioTrackKey(file: File): String =
    "${file.absolutePath}:${file.lastModified()}:${file.length()}"

suspend fun loadAudioMeta(file: File): AudioMetaEntry = withContext(Dispatchers.IO) {
    val cacheKey = buildAudioTrackKey(file)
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

fun computeAudioProgressFraction(positionMs: Long, durationMs: Long): Float {
    if (durationMs <= 0L) return 0f
    return (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
}

fun resolveResumePositionMs(savedPositionMs: Long?, durationMs: Long): Long {
    val saved = savedPositionMs ?: return 0L
    if (saved <= 0L) return 0L
    if (durationMs > 0L && saved >= durationMs) return 0L
    return saved
}

internal fun pruneAudioPositions(
    positions: Map<String, Long>,
    maxEntries: Int = 200,
): Map<String, Long> {
    val cleaned = positions.filterValues { it > 0L }
    if (cleaned.size <= maxEntries) return cleaned
    val keysToKeep = cleaned.keys.toList().takeLast(maxEntries).toSet()
    return cleaned.filterKeys { it in keysToKeep }
}

fun formatAudioTime(positionMs: Long, durationMs: Long): String {
    val posStr = formatClockSeconds(positionMs)
    val durStr = if (durationMs > 0L) formatClockSeconds(durationMs) else "--:--"
    return "$posStr / $durStr"
}

fun formatClockSeconds(ms: Long): String {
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
