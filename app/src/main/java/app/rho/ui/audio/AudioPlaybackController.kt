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

/**
 * Process-wide singleton facade over [RhoAudioService]'s [MediaController].
 * Keeps [positionMs] isolated from [state] so 200ms progress polling only recomposes the active
 * audio card and slim mini bar while idle/paused playback consumes 0% CPU.
 */
object AudioPlaybackController {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow(AudioPlaybackUiState())
    val state: StateFlow<AudioPlaybackUiState> = _state.asStateFlow()

    private val _positionMs = MutableStateFlow(0L)
    val positionMs: StateFlow<Long> = _positionMs.asStateFlow()

    private var appContext: Context? = null
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var pollJob: Job? = null
    private var pendingCommand: ((MediaController) -> Unit)? = null
    private var pendingTrackStartPosMs: MutableMap<String, Long> = mutableMapOf()
    private var activeTrackKey: String? = null
    private var isUserScrubbing: Boolean = false

    /** Optional UI hook registered by MainActivity to gently request POST_NOTIFICATIONS on play. */
    var onRequestNotificationPermission: (() -> Unit)? = null

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            val active = controller ?: return
            if (activeTrackKey == null) {
                syncPolling(false)
                return
            }
            _state.update { it.copy(isPlaying = isPlaying, errorMessage = if (isPlaying) null else it.errorMessage, errorTrackKey = if (isPlaying) null else it.errorTrackKey) }
            if (isPlaying) {
                _positionMs.value = active.currentPosition.coerceAtLeast(0L)
                val dur = active.duration
                if (dur > 0L) {
                    _state.update { it.copy(durationMs = dur) }
                }
            }
            syncPolling(isPlaying)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val active = controller ?: return
            if (activeTrackKey == null) {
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
                // Service also resets player to 0; mirror immediately for zero visual lag.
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
            if (activeTrackKey != null && !isUserScrubbing) {
                _positionMs.value = newPosition.positionMs.coerceAtLeast(0L)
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
        val switchingTrack = activeTrackKey != track.trackKey
        activeTrackKey = track.trackKey
        val startPosMs = pendingTrackStartPosMs.remove(track.trackKey)
            ?: if (switchingTrack) 0L else _positionMs.value

        _positionMs.value = startPosMs.coerceAtLeast(0L)
        _state.value = AudioPlaybackUiState(
            activeTrack = track,
            isPlaying = false,
            isBuffering = true,
            durationMs = track.durationHintMs?.takeIf { it > 0L }
                ?: if (!switchingTrack) _state.value.durationMs else 0L,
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
            mc.setMediaItem(mediaItem, startPosMs.coerceAtLeast(0L))
            mc.prepare()
            mc.play()
        }
    }

    fun pause() {
        val mc = controller
        if (mc != null) {
            mc.pause()
        } else {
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
        withController { mc ->
            if (activeTrackKey != track.trackKey) return@withController
            if (mc.mediaItemCount == 0 || mc.currentMediaItem?.mediaId != track.trackKey) {
                play(context, track)
                return@withController
            }
            if (mc.playbackState == Player.STATE_ENDED) {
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
        if (activeTrackKey == trackKey) {
            _positionMs.value = clamped
            controller?.let { mc ->
                if (mc.currentMediaItem?.mediaId == trackKey) {
                    mc.seekTo(clamped)
                }
            }
        } else {
            pendingTrackStartPosMs[trackKey] = clamped
        }
    }

    fun close() {
        activeTrackKey = null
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
                if (!active.isPlaying || activeTrackKey == null) break
                if (!isUserScrubbing) {
                    _positionMs.value = active.currentPosition.coerceAtLeast(0L)
                    val dur = active.duration
                    if (dur > 0L && dur != _state.value.durationMs) {
                        _state.update { it.copy(durationMs = dur) }
                    }
                }
                delay(200L)
            }
            pollJob = null
        }
    }
}
