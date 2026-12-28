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
import androidx.compose.runtime.mutableIntStateOf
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

internal val CHAT_MESSAGE_START_SPACING = 18.dp
internal val CHAT_LIST_TOP_PADDING = 12.dp
internal val CHAT_LIST_BOTTOM_EXTRA_PADDING = 16.dp
private const val IME_DISMISS_WAIT_TIMEOUT_MS = 400L

internal enum class ChatScrollMode {
    RESTORING,
    PINNED_TO_LAST_USER_TURN,
    FREE_BROWSING,
}

/**
 * Pure, testable calculation of the exact bottom spacer height required so the latest user turn
 * can sit at the top of the viewport without ever creating scrollable blank space below it.
 *
 * - First turn (`lastUserItemIndex <= 0`) needs zero spacer because nothing precedes it.
 * - Multi-turn conversations pad only the exact deficit `usableHeight - turnVisibleHeight`.
 * - Once the turn meets or exceeds `usableHeight`, the spacer is `0.dp`.
 */
internal fun computeExactBottomSpacerPx(
    usableHeightPx: Int,
    lastUserItemIndex: Int,
    lastTurnItemKeysEmpty: Boolean,
    turnOuterHeightPx: Int,
    lastUserTopSpacingPx: Int,
): Int {
    if (lastUserItemIndex <= 0 || lastTurnItemKeysEmpty || usableHeightPx <= 0) return 0
    if (turnOuterHeightPx <= 0) return usableHeightPx
    val turnVisibleHeightPx = (turnOuterHeightPx - lastUserTopSpacingPx).coerceAtLeast(0)
    return (usableHeightPx - turnVisibleHeightPx).coerceAtLeast(0)
}

/**
 * Applies a temporary post-shrink spacer floor while collapse animations run inside the pinned
 * last turn so `turnVisibleHeight(t) + spacer >= usableHeight` on every frame without clamping.
 */
internal fun computeBottomSpacerWithFloorPx(
    exactDeficitPx: Int,
    shrinkFloorSpacerPx: Int,
): Int = maxOf(exactDeficitPx, shrinkFloorSpacerPx)

internal fun computeChatListUsableHeightPx(
    viewportHeight: Dp,
    bottomOverlayHeightDp: Dp,
    density: Density,
): Int = with(density) {
    (viewportHeight - CHAT_LIST_TOP_PADDING - bottomOverlayHeightDp - CHAT_LIST_BOTTOM_EXTRA_PADDING)
        .coerceAtLeast(0.dp)
        .roundToPx()
}

private data class PinGuardState(
    val firstIndex: Int,
    val firstOffset: Int,
    val isScrolling: Boolean,
    val turnOuterHeightPx: Int,
    val bottomOverlayHeightPx: Int,
)

/**
 * Single source of truth for chat timeline scroll coordination:
 * - Cold/switch initial positioning (jump to latest user turn vs. restored scroll offset)
 * - Explicit mode transitions (user drag immediately releases pinning into [ChatScrollMode.FREE_BROWSING])
 * - Animated jump to newly sent user messages (including IME dismiss recalibration)
 * - Exact bottom spacer computation and layout-contraction pin recovery
 */
@Stable
internal class ChatScrollController(
    val listState: LazyListState,
    initialMode: ChatScrollMode,
) {
    var mode by mutableStateOf(initialMode)
        private set

    var userDragGeneration by mutableStateOf(0)
        private set

    private val turnItemHeightsPx = mutableStateMapOf<String, Int>()
    private val shrinkHeightsPx = HashMap<String, Int>()
    private val shrinkFloorsPx = HashMap<String, Int>()
    var shrinkFloorSpacerPx by mutableIntStateOf(0)
        private set

    fun onUserDragStarted() {
        userDragGeneration++
        mode = ChatScrollMode.FREE_BROWSING
        clearShrinkReserves()
    }

    fun pinToLastUserTurn() {
        mode = ChatScrollMode.PINNED_TO_LAST_USER_TURN
    }

    fun releasePin() {
        if (mode == ChatScrollMode.PINNED_TO_LAST_USER_TURN) {
            mode = ChatScrollMode.FREE_BROWSING
            clearShrinkReserves()
        }
    }

    fun beginShrinkReserve(
        token: String,
        heightPx: Int,
        heightIncludedInOuter: Boolean,
        usableHeightPx: Int,
        lastUserItemIndex: Int,
        lastTurnItemKeys: Set<String>,
        lastUserTopSpacingPx: Int,
    ) {
        if (heightPx <= 0 ||
            mode != ChatScrollMode.PINNED_TO_LAST_USER_TURN ||
            lastUserItemIndex <= 0 ||
            lastTurnItemKeys.isEmpty()
        ) {
            return
        }
        val baseOuter = measuredTurnOuterHeightPx(lastTurnItemKeys)
        if (baseOuter <= 0) return
        val preShrinkOuter = if (heightIncludedInOuter) baseOuter else baseOuter + heightPx
        val totalShrinking = shrinkHeightsPx.values.sum() - (shrinkHeightsPx[token] ?: 0) + heightPx
        val targetOuter = (preShrinkOuter - totalShrinking).coerceAtLeast(0)
        val targetSpacer = computeExactBottomSpacerPx(
            usableHeightPx = usableHeightPx,
            lastUserItemIndex = lastUserItemIndex,
            lastTurnItemKeysEmpty = false,
            turnOuterHeightPx = targetOuter,
            lastUserTopSpacingPx = lastUserTopSpacingPx,
        )
        shrinkHeightsPx[token] = heightPx
        shrinkFloorsPx[token] = targetSpacer
        shrinkFloorSpacerPx = shrinkFloorsPx.values.maxOrNull() ?: 0
    }

    fun endShrinkReserve(token: String) {
        if (shrinkHeightsPx.remove(token) == null && shrinkFloorsPx.remove(token) == null) return
        shrinkFloorsPx.remove(token)
        shrinkFloorSpacerPx = shrinkFloorsPx.values.maxOrNull() ?: 0
    }

    fun clearShrinkReserves() {
        if (shrinkHeightsPx.isEmpty() && shrinkFloorsPx.isEmpty() && shrinkFloorSpacerPx == 0) return
        shrinkHeightsPx.clear()
        shrinkFloorsPx.clear()
        shrinkFloorSpacerPx = 0
    }

    fun retainTurnItemKeys(keys: Set<String>) {
        turnItemHeightsPx.keys.retainAll(keys)
    }

    fun recordTurnItemHeight(key: String, heightPx: Int) {
        if (turnItemHeightsPx[key] != heightPx) {
            turnItemHeightsPx[key] = heightPx
        }
    }

    fun measuredTurnOuterHeightPx(lastTurnItemKeys: Set<String>): Int =
        lastTurnItemKeys.sumOf { turnItemHeightsPx[it] ?: 0 }

    fun computeBottomSpacerDp(
        viewportHeight: Dp,
        bottomOverlayHeightDp: Dp,
        lastUserItemIndex: Int,
        lastTurnItemKeys: Set<String>,
        lastUserTopSpacingDp: Dp,
        density: Density,
    ): Dp {
        val usableHeightPx = computeChatListUsableHeightPx(
            viewportHeight = viewportHeight,
            bottomOverlayHeightDp = bottomOverlayHeightDp,
            density = density,
        )
        val exactDeficitPx = computeExactBottomSpacerPx(
            usableHeightPx = usableHeightPx,
            lastUserItemIndex = lastUserItemIndex,
            lastTurnItemKeysEmpty = lastTurnItemKeys.isEmpty(),
            turnOuterHeightPx = measuredTurnOuterHeightPx(lastTurnItemKeys),
            lastUserTopSpacingPx = with(density) { lastUserTopSpacingDp.roundToPx() },
        )
        val effectiveFloorPx = if (mode == ChatScrollMode.PINNED_TO_LAST_USER_TURN && lastUserItemIndex > 0) {
            shrinkFloorSpacerPx
        } else {
            0
        }
        val spacerPx = computeBottomSpacerWithFloorPx(exactDeficitPx, effectiveFloorPx)
        return with(density) { spacerPx.toDp() }
    }
}

@Composable
internal fun rememberChatScrollController(
    activeConvId: String?,
    waitingForChat: Boolean,
    chatItems: List<ChatListItem>,
    lastUserItemIndex: Int,
    lastUserTopSpacingDp: Dp,
    lastTurnItemKeys: Set<String>,
    bottomOverlayHeightPxProvider: () -> Int,
    hasMessages: Boolean,
    pendingJumpToLastUserTurn: Boolean,
    scrollToUserMessageId: String?,
    scrollToItemKey: String? = null,
    savedScrollPosition: Pair<Int, Int>?,
    onSaveScrollPosition: (conversationId: String, firstVisibleItemIndex: Int, firstVisibleItemScrollOffset: Int) -> Unit,
    onAcknowledgeJumpToLastUserTurn: () -> Unit,
    onAcknowledgeUserScroll: (String) -> Unit,
    onAcknowledgeItemScroll: (String) -> Unit = {},
): ChatScrollController {
    val density = LocalDensity.current
    val lastUserTopSpacingPx = with(density) { lastUserTopSpacingDp.roundToPx() }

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
        )
    }

    val currentOnSaveScroll by rememberUpdatedState(onSaveScrollPosition)
    val currentOnAckJump by rememberUpdatedState(onAcknowledgeJumpToLastUserTurn)
    val currentOnAckScroll by rememberUpdatedState(onAcknowledgeUserScroll)
    val currentOnAckItemScroll by rememberUpdatedState(onAcknowledgeItemScroll)
    val currentChatItems by rememberUpdatedState(chatItems)
    val currentLastTurnItemKeys by rememberUpdatedState(lastTurnItemKeys)
    val currentBottomOverlayHeightPx by rememberUpdatedState(bottomOverlayHeightPxProvider)
    val currentPendingScroll by rememberUpdatedState(
        scrollToUserMessageId != null || scrollToItemKey != null || pendingJumpToLastUserTurn,
    )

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

    // Handle jump to latest user turn when opening a conversation from cold start / drawer.
    LaunchedEffect(activeConvId, pendingJumpToLastUserTurn, chatItems.size, lastUserTopSpacingPx, controller) {
        if (!pendingJumpToLastUserTurn) return@LaunchedEffect
        if (lastUserItemIndex >= 0) {
            if (controller.listState.firstVisibleItemIndex != lastUserItemIndex ||
                controller.listState.firstVisibleItemScrollOffset != lastUserTopSpacingPx
            ) {
                withFrameNanos { }
                controller.listState.scrollToItem(index = lastUserItemIndex, scrollOffset = lastUserTopSpacingPx)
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
        val dragGenAtStart = controller.userDragGeneration
        controller.clearShrinkReserves()
        try {
            val idx = snapshotFlow {
                currentChatItems.indexOfFirst { it is ChatListItem.UserMessage && it.messageId == targetId }
            }.first { it >= 0 }
            val targetOffset = with(density) {
                computeChatItemTopSpacing(
                    prev = currentChatItems.getOrNull(idx - 1),
                    current = currentChatItems[idx],
                ).roundToPx()
            }
            withFrameNanos { }
            controller.listState.animateScrollToItem(index = idx, scrollOffset = targetOffset)
            if (controller.userDragGeneration == dragGenAtStart &&
                !controller.listState.isScrollInProgress &&
                (controller.listState.firstVisibleItemIndex != idx ||
                    controller.listState.firstVisibleItemScrollOffset != targetOffset)
            ) {
                controller.listState.scrollToItem(index = idx, scrollOffset = targetOffset)
            }
            // Activate pin guard before waiting for IME dismiss so early streaming shrinks
            // emitted while the keyboard animates down cannot clamp the new user turn backward.
            if (controller.userDragGeneration == dragGenAtStart &&
                idx == currentChatItems.indexOfLast { it is ChatListItem.UserMessage }
            ) {
                controller.pinToLastUserTurn()
            }
            if (controller.userDragGeneration == dragGenAtStart && isImeVisible) {
                withTimeoutOrNull(IME_DISMISS_WAIT_TIMEOUT_MS) {
                    snapshotFlow { isImeVisible }.first { !it }
                }
                withFrameNanos { }
                if (controller.userDragGeneration == dragGenAtStart &&
                    !controller.listState.isScrollInProgress &&
                    (controller.listState.firstVisibleItemIndex != idx ||
                        controller.listState.firstVisibleItemScrollOffset != targetOffset)
                ) {
                    controller.listState.scrollToItem(index = idx, scrollOffset = targetOffset)
                }
            }
            if (controller.userDragGeneration == dragGenAtStart &&
                idx == currentChatItems.indexOfLast { it is ChatListItem.UserMessage }
            ) {
                controller.pinToLastUserTurn()
            }
        } finally {
            currentOnAckScroll(targetId)
        }
    }

    // Smoothly scroll back to an arbitrary chat item (e.g. originating audio card from mini bar).
    LaunchedEffect(scrollToItemKey, controller.listState, waitingForChat) {
        if (waitingForChat) return@LaunchedEffect
        val targetKey = scrollToItemKey ?: return@LaunchedEffect
        val dragGenAtStart = controller.userDragGeneration
        try {
            val idx = withTimeoutOrNull(1500L) {
                snapshotFlow {
                    currentChatItems.indexOfFirst { it.key == targetKey }
                }.first { it >= 0 }
            } ?: return@LaunchedEffect
            if (controller.userDragGeneration != dragGenAtStart) return@LaunchedEffect
            controller.releasePin()
            withFrameNanos { }
            controller.listState.animateScrollToItem(index = idx, scrollOffset = 0)
        } finally {
            currentOnAckItemScroll(targetKey)
        }
    }

    // Guard against layout contractions (collapsing activity timeline, switching preview/source,
    // image/LaTeX settling, or IME/banner height transitions) clamping the list above the pinned
    // latest user turn. Watching measured turn height and overlay height ensures recovery the
    // moment the updated exact spacer becomes available on the next frame.
    val isPinned = controller.mode == ChatScrollMode.PINNED_TO_LAST_USER_TURN
    LaunchedEffect(controller.listState, activeConvId, lastUserItemIndex, lastUserTopSpacingPx, waitingForChat, isPinned) {
        if (!isPinned || waitingForChat || lastUserItemIndex <= 0) return@LaunchedEffect
        var lastAttemptedState: PinGuardState? = null
        snapshotFlow {
            PinGuardState(
                firstIndex = controller.listState.firstVisibleItemIndex,
                firstOffset = controller.listState.firstVisibleItemScrollOffset,
                isScrolling = controller.listState.isScrollInProgress,
                turnOuterHeightPx = controller.measuredTurnOuterHeightPx(currentLastTurnItemKeys),
                bottomOverlayHeightPx = currentBottomOverlayHeightPx(),
            )
        }.collect { snap ->
            if (snap.isScrolling || currentPendingScroll) {
                lastAttemptedState = null
                return@collect
            }
            val clampedAboveUser = snap.firstIndex < lastUserItemIndex ||
                (snap.firstIndex == lastUserItemIndex && snap.firstOffset < lastUserTopSpacingPx)
            if (clampedAboveUser) {
                if (snap != lastAttemptedState) {
                    lastAttemptedState = snap
                    withFrameNanos { }
                    if (controller.mode == ChatScrollMode.PINNED_TO_LAST_USER_TURN &&
                        !controller.listState.isScrollInProgress
                    ) {
                        controller.listState.scrollToItem(
                            index = lastUserItemIndex,
                            scrollOffset = lastUserTopSpacingPx,
                        )
                    }
                }
            } else {
                lastAttemptedState = null
            }
        }
    }

    return controller
}
