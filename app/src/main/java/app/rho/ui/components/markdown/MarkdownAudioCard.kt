package app.rho.ui.components.markdown

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.rho.ui.audio.AudioMetaEntry
import app.rho.ui.audio.AudioPlaybackController
import app.rho.ui.audio.AudioTrackSource
import app.rho.ui.audio.LocalAudioSourceContext
import app.rho.ui.audio.buildAudioTrackKey
import app.rho.ui.audio.computeAudioProgressFraction
import app.rho.ui.audio.formatAudioTime
import app.rho.ui.audio.loadAudioMeta
import app.rho.ui.components.PREVIEW_COLOR_ANIM_SPEC
import app.rho.ui.components.previewIconFadeThroughTransform
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.io.File

private enum class AudioButtonVisualState {
    IDLE,
    PLAYING,
    BUFFERING,
    ERROR,
}

/**
 * Slim, transparent inline audio card for workspace audio files rendered via Markdown
 * `![title](uploads/clip.mp3)`. Delegates playback to the global [AudioPlaybackController]
 * so scrolling away or switching conversations never interrupts audio.
 */
@Composable
internal fun MarkdownAudioCard(
    file: File,
    alt: String,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val sourceContext = LocalAudioSourceContext.current
    val trackKey = remember(file.absolutePath, file.lastModified(), file.length()) {
        buildAudioTrackKey(file)
    }
    val meta by produceState<AudioMetaEntry?>(initialValue = null, key1 = trackKey) {
        value = loadAudioMeta(file)
    }

    // Subscribe only to the slice relevant to this card so other cards never recompose on updates.
    val cardPlaybackFlow = remember(trackKey) {
        AudioPlaybackController.state
            .map { s ->
                val isThisActive = s.activeTrack?.trackKey == trackKey
                CardAudioSlice(
                    isActive = isThisActive,
                    isPlaying = isThisActive && s.isPlaying,
                    isBuffering = isThisActive && s.isBuffering,
                    hasError = s.errorTrackKey == trackKey && s.errorMessage != null,
                    errorMessage = if (s.errorTrackKey == trackKey) s.errorMessage else null,
                    durationMs = if (isThisActive && s.durationMs > 0L) s.durationMs else 0L,
                )
            }
            .distinctUntilChanged()
    }
    val slice by cardPlaybackFlow.collectAsState(initial = CardAudioSlice())

    val displayTitle = remember(alt, meta, file.name) {
        alt.trim().ifBlank { meta?.title ?: file.name }
    }
    val track = remember(trackKey, file, displayTitle, meta, sourceContext) {
        AudioTrackSource(
            trackKey = trackKey,
            file = file,
            title = displayTitle,
            artist = meta?.artist,
            conversationId = sourceContext?.conversationId,
            itemKey = sourceContext?.itemKey,
            durationHintMs = meta?.durationMs,
        )
    }

    val effectiveDuration = if (slice.durationMs > 0L) slice.durationMs else (meta?.durationMs ?: 0L)

    val colorScheme = MaterialTheme.colorScheme
    val targetCardColor = when {
        slice.hasError -> colorScheme.errorContainer.copy(alpha = 0.14f)
        slice.isPlaying -> colorScheme.primary.copy(alpha = 0.06f)
        slice.isActive -> colorScheme.primary.copy(alpha = 0.03f)
        else -> Color.Transparent
    }
    val targetBorderColor = when {
        slice.hasError -> colorScheme.error.copy(alpha = 0.35f)
        slice.isPlaying -> colorScheme.primary.copy(alpha = 0.38f)
        slice.isActive -> colorScheme.primary.copy(alpha = 0.28f)
        else -> colorScheme.outlineVariant.copy(alpha = 0.40f)
    }
    val targetButtonBg = when {
        slice.hasError -> colorScheme.errorContainer
        slice.isActive -> colorScheme.primary.copy(alpha = 0.14f)
        else -> colorScheme.surfaceContainerHighest.copy(alpha = 0.85f)
    }
    val targetButtonTint = when {
        slice.hasError -> colorScheme.onErrorContainer
        slice.isActive -> colorScheme.primary
        else -> colorScheme.onSurface
    }

    val cardColor = animateColorAsState(targetCardColor, PREVIEW_COLOR_ANIM_SPEC, label = "audio_card_bg")
    val borderColor = animateColorAsState(targetBorderColor, PREVIEW_COLOR_ANIM_SPEC, label = "audio_card_border")
    val buttonBg = animateColorAsState(targetButtonBg, PREVIEW_COLOR_ANIM_SPEC, label = "audio_btn_bg")
    val buttonTint = animateColorAsState(targetButtonTint, PREVIEW_COLOR_ANIM_SPEC, label = "audio_btn_tint")

    val buttonState = when {
        slice.isBuffering -> AudioButtonVisualState.BUFFERING
        slice.hasError -> AudioButtonVisualState.ERROR
        slice.isPlaying -> AudioButtonVisualState.PLAYING
        else -> AudioButtonVisualState.IDLE
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .drawBehind {
                val corner = CornerRadius(12.dp.toPx(), 12.dp.toPx())
                drawRoundRect(color = cardColor.value, cornerRadius = corner)
                val strokePx = 0.5.dp.toPx()
                val half = strokePx / 2f
                drawRoundRect(
                    color = borderColor.value,
                    topLeft = Offset(half, half),
                    size = Size(size.width - strokePx, size.height - strokePx),
                    cornerRadius = corner,
                    style = Stroke(width = strokePx),
                )
            }
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        AudioPlayControlButton(
            buttonState = buttonState,
            buttonBg = buttonBg,
            buttonTint = buttonTint,
            onClick = { AudioPlaybackController.toggle(context, track) },
        )

        AudioCardTitleAndProgress(
            trackKey = trackKey,
            title = displayTitle,
            isActive = slice.isActive,
            errorMessage = slice.errorMessage,
            durationMs = effectiveDuration,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun AudioPlayControlButton(
    buttonState: AudioButtonVisualState,
    buttonBg: State<Color>,
    buttonTint: State<Color>,
    onClick: () -> Unit,
) {
    val tint = buttonTint.value
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = buttonBg.value,
        modifier = Modifier.size(34.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            AnimatedContent(
                targetState = buttonState,
                transitionSpec = { previewIconFadeThroughTransform() },
                label = "audio_card_btn_icon",
            ) { visual ->
                when (visual) {
                    AudioButtonVisualState.BUFFERING -> CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 1.8.dp,
                        color = tint,
                    )
                    AudioButtonVisualState.ERROR -> Icon(
                        imageVector = Icons.Outlined.ErrorOutline,
                        contentDescription = "重试播放",
                        tint = tint,
                        modifier = Modifier.size(18.dp),
                    )
                    AudioButtonVisualState.PLAYING -> Icon(
                        imageVector = Icons.Outlined.Pause,
                        contentDescription = "暂停",
                        tint = tint,
                        modifier = Modifier.size(18.dp),
                    )
                    AudioButtonVisualState.IDLE -> Icon(
                        imageVector = Icons.Outlined.PlayArrow,
                        contentDescription = "播放",
                        tint = tint,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

private data class CardAudioSlice(
    val isActive: Boolean = false,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val hasError: Boolean = false,
    val errorMessage: String? = null,
    val durationMs: Long = 0L,
)

/**
 * Isolates high-frequency position ticks so only the active card's time text and slim progress
 * track recompose during playback.
 */
@Composable
private fun AudioCardTitleAndProgress(
    trackKey: String,
    title: String,
    isActive: Boolean,
    errorMessage: String?,
    durationMs: Long,
    modifier: Modifier = Modifier,
) {
    val activePosMs = if (isActive) {
        AudioPlaybackController.positionMs.collectAsState().value
    } else {
        0L
    }
    val savedPosFlow = remember(trackKey) {
        AudioPlaybackController.savedPositions
            .map { it[trackKey] ?: 0L }
            .distinctUntilChanged()
    }
    val savedPosMs by savedPosFlow.collectAsState(initial = 0L)
    var scrubbing by remember(trackKey) { mutableStateOf(false) }
    var scrubPosMs by remember(trackKey) { mutableLongStateOf(0L) }

    val effectivePosMs = when {
        scrubbing -> scrubPosMs
        isActive -> activePosMs
        else -> savedPosMs
    }
    val fraction = computeAudioProgressFraction(effectivePosMs, durationMs)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = errorMessage ?: title,
                style = MaterialTheme.typography.bodyMedium,
                color = if (errorMessage != null) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = formatAudioTime(effectivePosMs, durationMs),
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }

        SlimAudioProgressBar(
            fraction = fraction,
            enabled = durationMs > 0L,
            showThumb = isActive || scrubbing || savedPosMs > 0L,
            isDragging = scrubbing,
            onSeekPreview = { nextFraction ->
                val target = (nextFraction * durationMs).toLong().coerceIn(0L, durationMs)
                if (!scrubbing) {
                    scrubbing = true
                    if (isActive) AudioPlaybackController.setScrubbing(true)
                }
                scrubPosMs = target
            },
            onSeekCommit = { nextFraction ->
                val target = (nextFraction * durationMs).toLong().coerceIn(0L, durationMs)
                scrubPosMs = target
                scrubbing = false
                if (isActive) AudioPlaybackController.setScrubbing(false)
                AudioPlaybackController.seekToForTrack(trackKey, target)
            },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun SlimAudioProgressBar(
    fraction: Float,
    enabled: Boolean,
    showThumb: Boolean,
    isDragging: Boolean,
    onSeekPreview: (Float) -> Unit,
    onSeekCommit: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val activeColor = MaterialTheme.colorScheme.primary
    val trackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
    val thumbDiameter by animateDpAsState(
        targetValue = when {
            isDragging -> 11.dp
            showThumb -> 8.dp
            else -> 0.dp
        },
        animationSpec = tween(durationMillis = 120),
        label = "audio_thumb_size",
    )
    val currentOnPreview by rememberUpdatedState(onSeekPreview)
    val currentOnCommit by rememberUpdatedState(onSeekCommit)
    val clamped = fraction.coerceIn(0f, 1f)

    Box(
        modifier = modifier
            .height(20.dp)
            .semantics {
                progressBarRangeInfo = ProgressBarRangeInfo(clamped, 0f..1f)
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures { offset ->
                    val f = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                    currentOnCommit(f)
                }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                var lastFraction = clamped
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        lastFraction = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                        currentOnPreview(lastFraction)
                    },
                    onDragEnd = {
                        currentOnCommit(lastFraction)
                    },
                    onDragCancel = {
                        currentOnCommit(lastFraction)
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        lastFraction = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                        currentOnPreview(lastFraction)
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val trackHeightPx = 3.dp.toPx()
            val centerY = size.height / 2f
            val thumbRadius = thumbDiameter.toPx() / 2f
            val padX = 4.dp.toPx()
            val trackStart = padX
            val trackEnd = (size.width - padX).coerceAtLeast(trackStart)
            val trackWidth = trackEnd - trackStart
            val corner = CornerRadius(trackHeightPx / 2f, trackHeightPx / 2f)

            drawRoundRect(
                color = trackColor,
                topLeft = Offset(trackStart, centerY - trackHeightPx / 2f),
                size = Size(trackWidth, trackHeightPx),
                cornerRadius = corner,
            )

            val fillWidth = trackWidth * clamped
            if (fillWidth > 0.5f) {
                drawRoundRect(
                    color = activeColor,
                    topLeft = Offset(trackStart, centerY - trackHeightPx / 2f),
                    size = Size(fillWidth, trackHeightPx),
                    cornerRadius = corner,
                )
            }

            if (thumbRadius > 0.5f) {
                val thumbX = (trackStart + fillWidth).coerceIn(trackStart, trackEnd)
                drawCircle(
                    color = activeColor,
                    radius = thumbRadius,
                    center = Offset(thumbX, centerY),
                )
            }
        }
    }
}
