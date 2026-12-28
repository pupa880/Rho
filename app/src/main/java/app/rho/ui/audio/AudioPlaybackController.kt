package app.rho.ui.audio

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Process-wide singleton facade over [RhoAudioService]'s [MediaController].
 * Keeps [positionMs] isolated from [state] so 200ms progress polling only recomposes the active
 * audio card and slim mini bar while idle/paused playback consumes 0% CPU.
 *
 * Also preserves per-track playback positions across pause, track switches, mini-bar dismissal,
 * and process restarts, clearing a track's saved position back to 0 only once it finishes playing.
 */
object AudioPlaybackController {
    private const val PREFS_NAME = "rho_audio_positions"
    private const val MAX_SAVED_POSITIONS = 200

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow(AudioPlaybackUiState())
    val state: StateFlow<AudioPlaybackUiState> = _state.asStateFlow()

    private val _positionMs = MutableStateFlow(0L)
    val positionMs: StateFlow<Long> = _positionMs.asStateFlow()

    private val _savedPositions = MutableStateFlow<Map<String, Long>>(emptyMap())
    val savedPositions: StateFlow<Map<String, Long>> = _savedPositions.asStateFlow()

    private var appContext: Context? = null
    private var positionsLoaded = false
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var pollJob: Job? = null
    private var pendingCommand: ((MediaController) -> Unit)? = null
    private var activeTrackKey: String? = null
    private var isUserScrubbing: Boolean = false
    private var justEndedTrackKey: String? = null

    /** Optional UI hook registered by MainActivity to gently request POST_NOTIFICATIONS on play. */
    var onRequestNotificationPermission: (() -> Unit)? = null

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            val active = controller ?: return
            val key = activeTrackKey
            if (key == null) {
                syncPolling(false)
                return
            }
            if (isPlaying) {
                justEndedTrackKey = null
            }
            _state.update {
                it.copy(
                    isPlaying = isPlaying,
                    errorMessage = if (isPlaying) null else it.errorMessage,
                    errorTrackKey = if (isPlaying) null else it.errorTrackKey,
                )
            }
            if (isPlaying) {
                _positionMs.value = active.currentPosition.coerceAtLeast(0L)
                val dur = active.duration
                if (dur > 0L) {
                    _state.update { it.copy(durationMs = dur) }
                }
            } else if (justEndedTrackKey != key && active.playbackState != Player.STATE_ENDED) {
                // Save paused position whenever playback stops mid-track (headphone unplug, audio focus loss, notification pause).
                val pos = active.currentPosition.coerceAtLeast(0L)
                if (!isUserScrubbing && pos > 0L) {
                    _positionMs.value = pos
                    savePosition(key, pos)
                }
            }
            syncPolling(isPlaying)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val active = controller ?: return
            val key = activeTrackKey
            if (key == null) {
                syncPolling(false)
                return
            }
            val dur = active.duration.takeIf { it > 0L }
            val isBuffering = playbackState == Player.STATE_BUFFERING
            _state.update { current ->
                current.copy(
                    isBuffering = isBuffering,
                    durationMs = dur ?: current.durationMs,
                )
            }
            if (playbackState == Player.STATE_ENDED) {
                // Reset progress to 0 once playback completes and clear persisted position.
                justEndedTrackKey = key
                clearSavedPosition(key)
                _positionMs.value = 0L
                _state.update { it.copy(isPlaying = false, isBuffering = false) }
                syncPolling(false)
            }
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            val key = activeTrackKey ?: return
            if (isUserScrubbing) return
            val pos = newPosition.positionMs.coerceAtLeast(0L)
            _positionMs.value = pos
            if (justEndedTrackKey != key && reason == Player.DISCONTINUITY_REASON_SEEK) {
                if (pos > 0L) savePosition(key, pos) else clearSavedPosition(key)
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            val key = activeTrackKey
            _state.update {
                it.copy(
                    isPlaying = false,
                    isBuffering = false,
                    errorMessage = "音频播放失败",
                    errorTrackKey = key,
                )
            }
            syncPolling(false)
        }
    }

    fun attach(context: Context) {
        val app = context.applicationContext
        if (appContext == null) {
            appContext = app
        }
        if (!positionsLoaded) {
            positionsLoaded = true
            scope.launch {
                val loaded = withContext(Dispatchers.IO) {
                    val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    buildMap {
                        for ((k, v) in prefs.all) {
                            val pos = (v as? Long) ?: continue
                            if (pos > 0L) put(k, pos)
                        }
                    }
                }
                if (loaded.isNotEmpty()) {
                    // Preserve any newer in-memory updates written while prefs were loading.
                    _savedPositions.update { current ->
                        pruneAudioPositions(loaded + current, MAX_SAVED_POSITIONS)
                    }
                }
            }
        }
    }

    fun toggle(context: Context, track: AudioTrackSource) {
        attach(context)
        val current = _state.value
        if (current.activeTrack?.trackKey == track.trackKey && current.errorTrackKey != track.trackKey) {
            if (current.isPlaying) {
                pause()
            } else {
                resume(track)
            }
        } else {
            play(context, track)
        }
    }

    fun toggleActive() {
        val current = _state.value
        val track = current.activeTrack ?: return
        val ctx = appContext ?: return
        if (current.isPlaying) {
            pause()
        } else {
            resumeOrReplay(ctx, track)
        }
    }

    fun play(context: Context, track: AudioTrackSource) {
        attach(context)
        onRequestNotificationPermission?.invoke()

        val previousKey = activeTrackKey
        val switchingTrack = previousKey != track.trackKey
        if (switchingTrack && previousKey != null) {
            persistActiveTrackPositionBeforeSwitch(previousKey)
        }

        justEndedTrackKey = null
        activeTrackKey = track.trackKey

        val knownDur = track.durationHintMs?.takeIf { it > 0L }
            ?: if (!switchingTrack) _state.value.durationMs else 0L
        val rawSaved = if (!switchingTrack) {
            _positionMs.value.takeIf { it > 0L } ?: _savedPositions.value[track.trackKey]
        } else {
            _savedPositions.value[track.trackKey]
        }
        val startPosMs = resolveResumePositionMs(rawSaved, knownDur)

        _positionMs.value = startPosMs
        _state.value = AudioPlaybackUiState(
            activeTrack = track,
            isPlaying = false,
            isBuffering = true,
            durationMs = knownDur,
            errorMessage = null,
            errorTrackKey = null,
        )

        withController { mc ->
            // Guard against a newer track request superseding this queued command.
            if (activeTrackKey != track.trackKey) return@withController
            val metadata = MediaMetadata.Builder()
                .setTitle(track.title)
                .setArtist(track.artist ?: track.file.name)
                .build()
            val mediaItem = MediaItem.Builder()
                .setMediaId(track.trackKey)
                .setUri(Uri.fromFile(track.file))
                .setMediaMetadata(metadata)
                .build()
            mc.setMediaItem(mediaItem, startPosMs)
            mc.prepare()
            mc.play()
        }
    }

    fun pause() {
        val key = activeTrackKey
        val mc = controller
        if (mc != null) {
            if (key != null && justEndedTrackKey != key && mc.playbackState != Player.STATE_ENDED) {
                val pos = mc.currentPosition.coerceAtLeast(0L)
                if (pos > 0L) {
                    _positionMs.value = pos
                    savePosition(key, pos)
                }
            }
            mc.pause()
        } else {
            if (key != null && justEndedTrackKey != key && _positionMs.value > 0L) {
                savePosition(key, _positionMs.value)
            }
            pendingCommand = null
        }
        _state.update { it.copy(isPlaying = false, isBuffering = false) }
        syncPolling(false)
    }

    private fun resume(track: AudioTrackSource) {
        val ctx = appContext ?: return
        resumeOrReplay(ctx, track)
    }

    private fun resumeOrReplay(context: Context, track: AudioTrackSource) {
        attach(context)
        onRequestNotificationPermission?.invoke()
        if (_state.value.errorTrackKey == track.trackKey) {
            play(context, track)
            return
        }
        justEndedTrackKey = null
        withController { mc ->
            if (activeTrackKey != track.trackKey) return@withController
            if (mc.mediaItemCount == 0 || mc.currentMediaItem?.mediaId != track.trackKey) {
                play(context, track)
                return@withController
            }
            if (mc.playbackState == Player.STATE_ENDED) {
                clearSavedPosition(track.trackKey)
                mc.seekTo(0L)
                _positionMs.value = 0L
            }
            mc.play()
        }
    }

    fun setScrubbing(active: Boolean) {
        isUserScrubbing = active
    }

    fun seekToForTrack(trackKey: String, positionMs: Long) {
        val clamped = positionMs.coerceAtLeast(0L)
        if (clamped > 0L) {
            justEndedTrackKey = if (justEndedTrackKey == trackKey) null else justEndedTrackKey
            savePosition(trackKey, clamped)
        } else {
            clearSavedPosition(trackKey)
        }
        if (activeTrackKey == trackKey) {
            _positionMs.value = clamped
            controller?.let { mc ->
                if (mc.currentMediaItem?.mediaId == trackKey) {
                    mc.seekTo(clamped)
                }
            }
        }
    }

    fun close() {
        val key = activeTrackKey
        if (key != null) {
            persistActiveTrackPositionBeforeSwitch(key)
        }
        activeTrackKey = null
        justEndedTrackKey = null
        pendingCommand = null
        isUserScrubbing = false
        syncPolling(false)
        _positionMs.value = 0L
        _state.value = AudioPlaybackUiState()
        controller?.let { mc ->
            mc.stop()
            mc.clearMediaItems()
        }
    }

    private fun persistActiveTrackPositionBeforeSwitch(trackKey: String) {
        if (justEndedTrackKey == trackKey) {
            clearSavedPosition(trackKey)
            return
        }
        val mc = controller
        if (mc != null && mc.currentMediaItem?.mediaId == trackKey && mc.playbackState == Player.STATE_ENDED) {
            clearSavedPosition(trackKey)
            return
        }
        val pos = if (mc != null && mc.currentMediaItem?.mediaId == trackKey) {
            mc.currentPosition.coerceAtLeast(0L)
        } else {
            _positionMs.value.coerceAtLeast(0L)
        }
        if (pos > 0L) {
            savePosition(trackKey, pos)
        }
    }

    private fun savePosition(trackKey: String, positionMs: Long) {
        if (positionMs <= 0L) {
            clearSavedPosition(trackKey)
            return
        }
        var updatedMap: Map<String, Long>? = null
        _savedPositions.update { current ->
            if (current[trackKey] == positionMs) {
                current
            } else {
                // Move key to end so LRU pruning keeps the most recently played/scrubbed tracks.
                val next = pruneAudioPositions((current - trackKey) + (trackKey to positionMs), MAX_SAVED_POSITIONS)
                updatedMap = next
                next
            }
        }
        updatedMap?.let { persistPositionsAsync(it, changedKey = trackKey, valueMs = positionMs) }
    }

    private fun clearSavedPosition(trackKey: String) {
        var removed = false
        _savedPositions.update { current ->
            if (trackKey in current) {
                removed = true
                current - trackKey
            } else {
                current
            }
        }
        if (removed) {
            persistPositionsAsync(_savedPositions.value, changedKey = trackKey, valueMs = 0L)
        }
    }

    private fun persistPositionsAsync(
        snapshot: Map<String, Long>,
        changedKey: String,
        valueMs: Long,
    ) {
        val ctx = appContext ?: return
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val editor = prefs.edit()
        if (valueMs > 0L) {
            editor.putLong(changedKey, valueMs)
        } else {
            editor.remove(changedKey)
        }
        if (snapshot.size >= MAX_SAVED_POSITIONS) {
            val staleKeys = prefs.all.keys - snapshot.keys
            for (k in staleKeys) editor.remove(k)
        }
        editor.apply()
    }

    private fun withController(command: (MediaController) -> Unit) {
        val existing = controller
        if (existing != null && existing.isConnected) {
            command(existing)
            return
        }
        pendingCommand = command
        if (controllerFuture != null) return
        val ctx = appContext ?: return
        val token = SessionToken(ctx, ComponentName(ctx, RhoAudioService::class.java))
        val future = MediaController.Builder(ctx, token).buildAsync()
        controllerFuture = future
        future.addListener(
            {
                controllerFuture = null
                runCatching { future.get() }
                    .onSuccess { mc ->
                        controller = mc
                        mc.addListener(playerListener)
                        val pending = pendingCommand
                        pendingCommand = null
                        if (pending != null) {
                            pending(mc)
                        }
                    }
                    .onFailure {
                        pendingCommand = null
                        val key = activeTrackKey
                        _state.update {
                            it.copy(
                                isPlaying = false,
                                isBuffering = false,
                                errorMessage = "音频播放失败",
                                errorTrackKey = key,
                            )
                        }
                        syncPolling(false)
                    }
            },
            ContextCompat.getMainExecutor(ctx),
        )
    }

    private fun syncPolling(shouldPoll: Boolean) {
        if (!shouldPoll) {
            pollJob?.cancel()
            pollJob = null
            return
        }
        if (pollJob?.isActive == true) return
        pollJob = scope.launch {
            while (true) {
                val active = controller ?: break
                val key = activeTrackKey ?: break
                if (!active.isPlaying) break
                if (!isUserScrubbing) {
                    val pos = active.currentPosition.coerceAtLeast(0L)
                    _positionMs.value = pos
                    val dur = active.duration
                    if (dur > 0L && dur != _state.value.durationMs) {
                        _state.update { it.copy(durationMs = dur) }
                    }
                    if (justEndedTrackKey != key && pos > 0L) {
                        // Update in-memory saved map quietly without flushing prefs every 200ms.
                        _savedPositions.update { current ->
                            if (current[key] == pos) current else current + (key to pos)
                        }
                    }
                }
                delay(200L)
            }
            pollJob = null
        }
    }
}
