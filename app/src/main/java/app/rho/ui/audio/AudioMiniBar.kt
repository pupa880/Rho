package app.rho.ui.audio

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.rho.ui.components.previewIconFadeThroughTransform
import app.rho.ui.components.verticalRevealEnter
import app.rho.ui.components.verticalRevealExit

private class MiniBarSnapshotHolder {
    var lastState: AudioPlaybackUiState? = null
}

private enum class MiniBarIconState {
    IDLE,
    PLAYING,
    BUFFERING,
    ERROR,
}

/**
 * Persistent slim audio bar anchored directly below the TopAppBar.
 * Completely hidden (0dp) when no track is active, and caches the last track during its exit
 * animation so dismissal never flashes blank content.
 */
@Composable
fun AudioMiniBarHost(
    onLocateTrack: (AudioTrackSource) -> Unit,
    modifier: Modifier = Modifier,
) {
    val playbackState by AudioPlaybackController.state.collectAsState()
    val snapshotHolder = remember { MiniBarSnapshotHolder() }
    if (playbackState.activeTrack != null) {
        snapshotHolder.lastState = playbackState
    }
    val renderedState = if (playbackState.activeTrack != null) {
        playbackState
    } else {
        snapshotHolder.lastState
    }

    AnimatedVisibility(
        visible = playbackState.activeTrack != null,
        enter = verticalRevealEnter(expandFrom = Alignment.Top, durationMs = 180),
        exit = verticalRevealExit(shrinkTowards = Alignment.Top, durationMs = 160),
        modifier = modifier.fillMaxWidth(),
    ) {
        val state = renderedState
        val track = state?.activeTrack
        if (state != null && track != null) {
            AudioMiniBar(
                state = state,
                track = track,
                onLocateTrack = { onLocateTrack(track) },
            )
        }
    }
}

@Composable
private fun AudioMiniBar(
    state: AudioPlaybackUiState,
    track: AudioTrackSource,
    onLocateTrack: () -> Unit,
) {
    val hasError = state.errorTrackKey == track.trackKey && state.errorMessage != null
    val iconState = when {
        state.isBuffering -> MiniBarIconState.BUFFERING
        hasError -> MiniBarIconState.ERROR
        state.isPlaying -> MiniBarIconState.PLAYING
        else -> MiniBarIconState.IDLE
    }
    val durationMs = if (state.durationMs > 0L) state.durationMs else (track.durationHintMs ?: 0L)
    val trackBgColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f)
    val progressColor = if (hasError) {
        MaterialTheme.colorScheme.error
    } else {
        MaterialTheme.colorScheme.primary
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(38.dp),
            contentAlignment = Alignment.Center,
        ) {
            HorizontalDivider(
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                modifier = Modifier.align(Alignment.TopCenter),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 6.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                IconButton(
                    onClick = { AudioPlaybackController.toggleActive() },
                    modifier = Modifier.size(30.dp),
                ) {
                    AnimatedContent(
                        targetState = iconState,
                        transitionSpec = { previewIconFadeThroughTransform() },
                        label = "audio_mini_bar_icon",
                    ) { visual ->
                        when (visual) {
                            MiniBarIconState.BUFFERING -> CircularProgressIndicator(
                                modifier = Modifier.size(15.dp),
                                strokeWidth = 1.8.dp,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            MiniBarIconState.ERROR -> Icon(
                                imageVector = Icons.Outlined.ErrorOutline,
                                contentDescription = "重试播放",
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(18.dp),
                            )
                            MiniBarIconState.PLAYING -> Icon(
                                imageVector = Icons.Outlined.Pause,
                                contentDescription = "暂停",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                            MiniBarIconState.IDLE -> Icon(
                                imageVector = Icons.Outlined.PlayArrow,
                                contentDescription = "播放",
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(onClickLabel = "定位到音频消息", onClick = onLocateTrack)
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(
                        text = state.errorMessage.takeIf { hasError } ?: track.title,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (hasError) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                AudioMiniBarTimeText(durationMs = durationMs)

                IconButton(
                    onClick = { AudioPlaybackController.close() },
                    modifier = Modifier.size(30.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = "关闭音频条",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            AudioMiniBarProgressLine(
                durationMs = durationMs,
                trackBgColor = trackBgColor,
                progressColor = progressColor,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }
}

@Composable
private fun AudioMiniBarTimeText(durationMs: Long) {
    val positionMs by AudioPlaybackController.positionMs.collectAsState()
    Text(
        text = formatAudioTime(positionMs, durationMs),
        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        modifier = Modifier.padding(end = 2.dp),
    )
}

@Composable
private fun AudioMiniBarProgressLine(
    durationMs: Long,
    trackBgColor: Color,
    progressColor: Color,
    modifier: Modifier = Modifier,
) {
    val positionMs by AudioPlaybackController.positionMs.collectAsState()
    val fraction = computeAudioProgressFraction(positionMs, durationMs)
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(2.dp),
    ) {
        drawRect(
            color = trackBgColor,
            topLeft = Offset.Zero,
            size = Size(size.width, size.height),
        )
        val fillWidth = size.width * fraction
        if (fillWidth > 0.5f) {
            drawRect(
                color = progressColor,
                topLeft = Offset.Zero,
                size = Size(fillWidth, size.height),
            )
        }
    }
}
