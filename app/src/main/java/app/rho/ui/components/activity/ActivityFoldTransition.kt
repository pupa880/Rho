package app.rho.ui.components.activity

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import app.rho.core.model.ContentBlock
import app.rho.ui.components.MarkdownProseChunk
import app.rho.ui.components.ThinkingPreviewLines
import app.rho.ui.components.ToolCallCompactRow

internal const val ACTIVITY_FOLD_EXIT_DURATION_MS = 220
private const val ACTIVITY_FOLD_FADE_DURATION_MS = 150
private const val MAX_FOLD_MARKDOWN_CHARS = 2000

internal data class ActivityFoldSnapshot(
    val id: Int,
    val blocks: List<ContentBlock>,
)

internal class ActivityFoldTracker {
    var lastIds: Set<String>? = null
    var lastIsActive: Boolean = false
    var wasStreaming: Boolean = false
    var version: Int = 0
    var activeSnapshot: ActivityFoldSnapshot? = null
}

internal fun ContentBlock.activityBlockId(): String = when (this) {
    is ContentBlock.ThinkingBlock -> id
    is ContentBlock.ToolCallBlock -> id
    is ContentBlock.TextBlock -> id
    is ContentBlock.QuoteBlock -> id
}

/**
 * Computes blocks that were just folded into a collapsed [app.rho.ui.components.MessageSegment.ActivityGroup]
 * (for example, the previous progress report text and intermediate tool group when newer progress
 * text arrives during streaming). Returns empty on initial mount so opening a conversation never
 * plays a phantom exit animation.
 */
internal fun extractNewlyFoldedBlocks(
    prevBlockIds: Set<String>?,
    currentItems: List<ContentBlock>,
    isActive: Boolean,
): List<ContentBlock> {
    if (prevBlockIds == null || isActive) return emptyList()
    val folded = currentItems.filter { item ->
        item.activityBlockId() !in prevBlockIds &&
            !(item is ContentBlock.TextBlock && item.text.isBlank())
    }
    return folded
}

private class FoldShrinkLatch {
    var started: Boolean = false
    var token: String = ""
}

/**
 * Renders the just-folded progress report / intermediate activity blocks at full height on frame 0
 * and smoothly collapses them to 0.dp, notifying [onShrinkStart]/[onShrinkEnd] so the pinned turn's
 * bottom spacer holds the post-shrink floor and never clamps backward.
 */
@Composable
internal fun ActivityFoldExitSection(
    groupId: String,
    snapshot: ActivityFoldSnapshot,
    onShrinkStart: ((token: String, heightPx: Int, heightIncludedInOuter: Boolean) -> Unit)?,
    onShrinkEnd: ((token: String) -> Unit)?,
    onFinished: (snapshotId: Int) -> Unit,
) {
    val transitionState = remember(snapshot.id) {
        MutableTransitionState(true).apply { targetState = false }
    }
    val token = "fold:$groupId:${snapshot.id}"
    val latch = remember(snapshot.id) { FoldShrinkLatch().apply { this.token = token } }
    val currentOnShrinkStart by rememberUpdatedState(onShrinkStart)
    val currentOnShrinkEnd by rememberUpdatedState(onShrinkEnd)
    val currentOnFinished by rememberUpdatedState(onFinished)

    LaunchedEffect(transitionState.isIdle, transitionState.currentState, snapshot.id) {
        if (transitionState.isIdle && !transitionState.currentState) {
            if (latch.started) {
                latch.started = false
                currentOnShrinkEnd?.invoke(latch.token)
            }
            currentOnFinished(snapshot.id)
        }
    }

    DisposableEffect(snapshot.id) {
        onDispose {
            if (latch.started) {
                latch.started = false
                currentOnShrinkEnd?.invoke(latch.token)
            }
        }
    }

    AnimatedVisibility(
        visibleState = transitionState,
        exit = shrinkVertically(
            animationSpec = tween(durationMillis = ACTIVITY_FOLD_EXIT_DURATION_MS, easing = FastOutSlowInEasing),
            shrinkTowards = Alignment.Top,
        ) + fadeOut(
            animationSpec = tween(durationMillis = ACTIVITY_FOLD_FADE_DURATION_MS, easing = FastOutSlowInEasing),
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .onSizeChanged { size ->
                    if (!latch.started && size.height > 0) {
                        latch.started = true
                        // Child onSizeChanged fires before the enclosing LazyColumn item reports its
                        // newly expanded outer height, so tell the scroll controller not to subtract
                        // this freshly mounted block's height twice.
                        currentOnShrinkStart?.invoke(latch.token, size.height, false)
                    }
                }
                // Outer ActivityGroupCard Column already adds 4.dp spacing above; +4.dp matches
                // HEADER_CHILD_SPACING (8.dp) on frame 0 and shrinks away cleanly with the block.
                .padding(top = 4.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            for (block in snapshot.blocks) {
                when (block) {
                    is ContentBlock.TextBlock -> {
                        val text = block.text.trim()
                        if (text.isNotEmpty()) {
                            if (text.length <= MAX_FOLD_MARKDOWN_CHARS) {
                                MarkdownProseChunk(markdown = text, isStreaming = false)
                            } else {
                                Text(
                                    text = text,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 8,
                                )
                            }
                        }
                    }

                    is ContentBlock.ThinkingBlock -> {
                        ThinkingPreviewLines(text = block.text)
                    }

                    is ContentBlock.ToolCallBlock -> {
                        ToolCallCompactRow(
                            tool = block,
                            onClick = {},
                            liveTimerEnabled = false,
                        )
                    }

                    is ContentBlock.QuoteBlock -> Unit
                }
            }
        }
    }
}
