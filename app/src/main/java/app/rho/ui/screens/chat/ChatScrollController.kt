package app.rho.ui.screens.chat

import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

internal val CHAT_MESSAGE_START_SPACING = 18.dp
internal val CHAT_LIST_TOP_PADDING = 12.dp
internal val CHAT_LIST_BOTTOM_EXTRA_PADDING = 16.dp
private const val STREAMING_SPACER_FLOOR_HOLD_MS = 320L
private const val IME_DISMISS_WAIT_TIMEOUT_MS = 400L

internal enum class ChatScrollMode {
    RESTORING,
    PINNED_TO_LAST_USER_TURN,
    FREE_BROWSING,
}

/**
 * Single source of truth for chat timeline scroll coordination:
 * - Cold/switch initial positioning (jump to latest user turn vs. restored scroll offset)
 * - Explicit mode transitions (user drag immediately releases pinning into [ChatScrollMode.FREE_BROWSING])
 * - Animated jump to newly sent user messages (including IME dismiss recalibration)
 * - Dynamic bottom spacer computation and anti-contraction pin guard
 */
@Stable
internal class ChatScrollController(
    val listState: LazyListState,
    initialMode: ChatScrollMode,
    initialKeepStreamingSpacerFloor: Boolean,
) {
    var mode by mutableStateOf(initialMode)
        private set

    var keepStreamingSpacerFloor by mutableStateOf(initialKeepStreamingSpacerFloor)
        internal set

    private val turnItemHeightsPx = mutableStateMapOf<String, Int>()

    fun onUserDragStarted() {
        mode = ChatScrollMode.FREE_BROWSING
    }

    fun pinToLastUserTurn() {
        mode = ChatScrollMode.PINNED_TO_LAST_USER_TURN
    }

    fun releasePin() {
        if (mode == ChatScrollMode.PINNED_TO_LAST_USER_TURN) {
            mode = ChatScrollMode.FREE_BROWSING
        }
    }

    fun retainTurnItemKeys(keys: Set<String>) {
        turnItemHeightsPx.keys.retainAll(keys)
    }

    fun recordTurnItemHeight(key: String, heightPx: Int) {
        if (turnItemHeightsPx[key] != heightPx) {
            turnItemHeightsPx[key] = heightPx
        }
    }

    fun computeBottomSpacerDp(
        viewportHeight: Dp,
        bottomOverlayHeightDp: Dp,
        lastTurnItemKeys: Set<String>,
        lastUserTopSpacingDp: Dp,
        density: Density,
    ): Dp {
        if (lastTurnItemKeys.isEmpty()) return 0.dp
        val usableHeightDp = (viewportHeight - CHAT_LIST_TOP_PADDING - bottomOverlayHeightDp - CHAT_LIST_BOTTOM_EXTRA_PADDING)
            .coerceAtLeast(0.dp)
        val turnOuterHeightPx = lastTurnItemKeys.sumOf { turnItemHeightsPx[it] ?: 0 }
        if (turnOuterHeightPx == 0) return usableHeightDp
        val turnVisibleHeightDp = (with(density) { turnOuterHeightPx.toDp() } - lastUserTopSpacingDp)
            .coerceAtLeast(0.dp)
        return if (keepStreamingSpacerFloor && turnVisibleHeightDp < usableHeightDp) {
            usableHeightDp
        } else {
            (usableHeightDp - turnVisibleHeightDp).coerceAtLeast(0.dp)
        }
    }
}

@Composable
internal fun rememberChatScrollController(
    activeConvId: String?,
    waitingForChat: Boolean,
    chatItems: List<ChatListItem>,
    lastUserItemIndex: Int,
    lastTurnItemKeys: Set<String>,
    hasMessages: Boolean,
    isStreaming: Boolean,
    pendingJumpToLastUserTurn: Boolean,
    scrollToUserMessageId: String?,
    savedScrollPosition: Pair<Int, Int>?,
    onSaveScrollPosition: (conversationId: String, firstVisibleItemIndex: Int, firstVisibleItemScrollOffset: Int) -> Unit,
    onAcknowledgeJumpToLastUserTurn: () -> Unit,
    onAcknowledgeUserScroll: (String) -> Unit,
): ChatScrollController {
    val density = LocalDensity.current
    val messageStartSpacingPx = with(density) { CHAT_MESSAGE_START_SPACING.roundToPx() }
    val lastUserTopSpacingPx = if (lastUserItemIndex > 0) messageStartSpacingPx else 0

    val controller = remember(activeConvId, waitingForChat) {
        val initialIndex = when {
            pendingJumpToLastUserTurn && lastUserItemIndex >= 0 -> lastUserItemIndex
            !pendingJumpToLastUserTurn -> savedScrollPosition?.first ?: 0
            else -> 0
        }
        val initialOffset = when {
            pendingJumpToLastUserTurn && lastUserItemIndex >= 0 -> lastUserTopSpacingPx
            !pendingJumpToLastUserTurn -> savedScrollPosition?.second ?: 0
            else -> 0
        }
        val initialMode = if (pendingJumpToLastUserTurn) {
            ChatScrollMode.PINNED_TO_LAST_USER_TURN
        } else {
            ChatScrollMode.RESTORING
        }
        ChatScrollController(
            listState = LazyListState(
                firstVisibleItemIndex = initialIndex,
                firstVisibleItemScrollOffset = initialOffset,
            ),
            initialMode = initialMode,
            initialKeepStreamingSpacerFloor = isStreaming,
        )
    }

    val currentOnSaveScroll by rememberUpdatedState(onSaveScrollPosition)
    val currentOnAckJump by rememberUpdatedState(onAcknowledgeJumpToLastUserTurn)
    val currentOnAckScroll by rememberUpdatedState(onAcknowledgeUserScroll)
    val currentChatItems by rememberUpdatedState(chatItems)
    val currentPendingScroll by rememberUpdatedState(scrollToUserMessageId != null || pendingJumpToLastUserTurn)

    DisposableEffect(activeConvId, controller.listState) {
        onDispose {
            if (activeConvId != null && !waitingForChat) {
                currentOnSaveScroll(
                    activeConvId,
                    controller.listState.firstVisibleItemIndex,
                    controller.listState.firstVisibleItemScrollOffset,
                )
            }
        }
    }

    LaunchedEffect(lastTurnItemKeys, controller) {
        controller.retainTurnItemKeys(lastTurnItemKeys)
    }

    // Any user drag immediately releases pinning so we never fight manual scrolling.
    LaunchedEffect(controller.listState, activeConvId) {
        controller.listState.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start) {
                controller.onUserDragStarted()
            }
        }
    }

    // Hold full bottom spacer while streaming (and briefly after while collapse animations finish)
    // so shrinking activity previews never reduce LazyColumn scroll range and clamp the user turn downward.
    LaunchedEffect(isStreaming, activeConvId, controller) {
        if (isStreaming) {
            controller.keepStreamingSpacerFloor = true
        } else if (controller.keepStreamingSpacerFloor) {
            delay(STREAMING_SPACER_FLOOR_HOLD_MS)
            controller.keepStreamingSpacerFloor = false
        }
    }

    // Handle jump to latest user turn when opening a conversation from cold start / drawer.
    LaunchedEffect(activeConvId, pendingJumpToLastUserTurn, chatItems.size, controller) {
        if (!pendingJumpToLastUserTurn) return@LaunchedEffect
        if (lastUserItemIndex >= 0) {
            val targetOffset = if (lastUserItemIndex > 0) messageStartSpacingPx else 0
            if (controller.listState.firstVisibleItemIndex != lastUserItemIndex ||
                controller.listState.firstVisibleItemScrollOffset != targetOffset
            ) {
                withFrameNanos { }
                controller.listState.scrollToItem(index = lastUserItemIndex, scrollOffset = targetOffset)
            }
            controller.pinToLastUserTurn()
            currentOnAckJump()
        } else if (hasMessages) {
            currentOnAckJump()
        }
    }

    val imeInsets = WindowInsets.ime
    val isImeVisible by remember(imeInsets, density) {
        derivedStateOf { imeInsets.getBottom(density) > 0 }
    }

    // Smoothly scroll a newly sent / edited user message to the top of the viewport.
    LaunchedEffect(scrollToUserMessageId, controller.listState, waitingForChat) {
        if (waitingForChat) return@LaunchedEffect
        val targetId = scrollToUserMessageId ?: return@LaunchedEffect
        try {
            val idx = snapshotFlow {
                currentChatItems.indexOfFirst { it is ChatListItem.UserMessage && it.messageId == targetId }
            }.first { it >= 0 }
            val targetOffset = if (idx > 0) messageStartSpacingPx else 0
            withFrameNanos { }
            controller.listState.animateScrollToItem(index = idx, scrollOffset = targetOffset)
            if (!controller.listState.isScrollInProgress &&
                (controller.listState.firstVisibleItemIndex != idx ||
                    controller.listState.firstVisibleItemScrollOffset != targetOffset)
            ) {
                controller.listState.scrollToItem(index = idx, scrollOffset = targetOffset)
            }
            if (isImeVisible) {
                withTimeoutOrNull(IME_DISMISS_WAIT_TIMEOUT_MS) {
                    snapshotFlow { isImeVisible }.first { !it }
                }
                withFrameNanos { }
                if (!controller.listState.isScrollInProgress &&
                    (controller.listState.firstVisibleItemIndex != idx ||
                        controller.listState.firstVisibleItemScrollOffset != targetOffset)
                ) {
                    controller.listState.scrollToItem(index = idx, scrollOffset = targetOffset)
                }
            }
            if (idx == currentChatItems.indexOfLast { it is ChatListItem.UserMessage }) {
                controller.pinToLastUserTurn()
            }
        } finally {
            currentOnAckScroll(targetId)
        }
    }

    // Guard against non-streaming height contractions (e.g. collapsing activity timeline,
    // switching preview/source, or image/LaTeX layout settling) clamping the list above the
    // pinned latest user turn before __bottom_spacer__ recomposes on the next frame.
    val isPinned = controller.mode == ChatScrollMode.PINNED_TO_LAST_USER_TURN
    LaunchedEffect(controller.listState, activeConvId, lastUserItemIndex, waitingForChat, isPinned) {
        if (!isPinned || waitingForChat || lastUserItemIndex <= 0) return@LaunchedEffect
        val targetOffset = messageStartSpacingPx
        var lastAttemptedPos: Pair<Int, Int>? = null
        snapshotFlow {
            Triple(
                controller.listState.firstVisibleItemIndex,
                controller.listState.firstVisibleItemScrollOffset,
                controller.listState.isScrollInProgress,
            )
        }.collect { (firstIdx, firstOffset, scrolling) ->
            if (scrolling || currentPendingScroll) {
                lastAttemptedPos = null
                return@collect
            }
            val clampedAboveUser = firstIdx < lastUserItemIndex ||
                (firstIdx == lastUserItemIndex && firstOffset < targetOffset)
            if (clampedAboveUser) {
                val pos = firstIdx to firstOffset
                if (pos != lastAttemptedPos) {
                    lastAttemptedPos = pos
                    withFrameNanos { }
                    if (controller.mode == ChatScrollMode.PINNED_TO_LAST_USER_TURN &&
                        !controller.listState.isScrollInProgress
                    ) {
                        controller.listState.scrollToItem(index = lastUserItemIndex, scrollOffset = targetOffset)
                    }
                }
            } else {
                lastAttemptedPos = null
            }
        }
    }

    return controller
}
