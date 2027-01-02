package app.rho.ui.screens.chat

import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

internal val CHAT_MESSAGE_START_SPACING = 18.dp
internal val CHAT_LIST_TOP_PADDING = 12.dp
internal val CHAT_LIST_BOTTOM_EXTRA_PADDING = 16.dp
private const val IME_DISMISS_WAIT_TIMEOUT_MS = 400L
// Grace period after streaming stops so ActivityGroupCard's 240ms preview exit and 220ms fold
// exit finish cleanly under the constant streaming pad before settling to exactDeficitPx.
internal const val STREAMING_PAD_SETTLE_DELAY_MS = 360L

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
 * Constant bottom spacer held while the latest user turn is pinned and actively streaming.
 *
 * Because the user bubble's height is constant, `turnVisibleHeight + (usableHeight - userVisibleHeight)`
 * equals `usableHeight + assistantHeight >= usableHeight` on every frame regardless of how much
 * the assistant reply shrinks or folds, mathematically preventing `LazyColumn` clamping without
 * 1-frame `onSizeChanged` lag or per-animation shrink reserves.
 */
internal fun computeStreamingPinnedSpacerPx(
    usableHeightPx: Int,
    lastUserItemIndex: Int,
    userOuterHeightPx: Int,
    lastUserTopSpacingPx: Int,
): Int {
    if (lastUserItemIndex <= 0 || usableHeightPx <= 0) return 0
    if (userOuterHeightPx <= 0) return usableHeightPx
    val userVisibleHeightPx = (userOuterHeightPx - lastUserTopSpacingPx).coerceAtLeast(0)
    return (usableHeightPx - userVisibleHeightPx).coerceAtLeast(0)
}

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
 * - Constant streaming bottom pad while pinned, settling cleanly to exact deficit once idle
 */
@Stable
internal class ChatScrollController(
    val listState: LazyListState,
    initialMode: ChatScrollMode,
    initialStreamingPad: Boolean = false,
) {
    var mode by mutableStateOf(initialMode)
        private set

    var isStreamingPadActive by mutableStateOf(
        initialStreamingPad && initialMode == ChatScrollMode.PINNED_TO_LAST_USER_TURN,
    )
        private set

    var userDragGeneration by mutableStateOf(0)
        private set

    private val turnItemHeightsPx = mutableStateMapOf<String, Int>()
    private var measuredUserKey by mutableStateOf<String?>(null)
    private var measuredUserOuterHeightPx by mutableIntStateOf(0)

    fun onUserDragStarted() {
        userDragGeneration++
        mode = ChatScrollMode.FREE_BROWSING
        isStreamingPadActive = false
    }

    fun pinToLastUserTurn(streamingPad: Boolean = false) {
        mode = ChatScrollMode.PINNED_TO_LAST_USER_TURN
        if (streamingPad) {
            isStreamingPadActive = true
        }
    }

    fun updateStreamingPad(active: Boolean) {
        val effective = active && mode == ChatScrollMode.PINNED_TO_LAST_USER_TURN
        if (isStreamingPadActive != effective) {
            isStreamingPadActive = effective
        }
    }

    fun releasePin() {
        if (mode == ChatScrollMode.PINNED_TO_LAST_USER_TURN) {
            mode = ChatScrollMode.FREE_BROWSING
            isStreamingPadActive = false
        }
    }

    fun retainTurnItemKeys(keys: Set<String>) {
        turnItemHeightsPx.keys.retainAll(keys)
        if (measuredUserKey != null && measuredUserKey !in keys) {
            measuredUserKey = null
            measuredUserOuterHeightPx = 0
        }
    }

    fun recordTurnItemHeight(
        key: String,
        heightPx: Int,
        isLastUserItem: Boolean = false,
    ) {
        if (turnItemHeightsPx[key] != heightPx) {
            turnItemHeightsPx[key] = heightPx
        }
        if (isLastUserItem && (measuredUserKey != key || measuredUserOuterHeightPx != heightPx)) {
            measuredUserKey = key
            measuredUserOuterHeightPx = heightPx
        }
    }

    fun measuredTurnOuterHeightPx(lastTurnItemKeys: Set<String>): Int =
        lastTurnItemKeys.sumOf { turnItemHeightsPx[it] ?: 0 }

    fun computeBottomSpacerPx(
        usableHeightPx: Int,
        lastUserItemIndex: Int,
        lastUserItemKey: String?,
        lastTurnItemKeys: Set<String>,
        lastUserTopSpacingPx: Int,
    ): Int {
        if (isStreamingPadActive &&
            mode == ChatScrollMode.PINNED_TO_LAST_USER_TURN &&
            lastUserItemIndex > 0
        ) {
            val userOuterPx = if (measuredUserKey == lastUserItemKey && lastUserItemKey != null) {
                measuredUserOuterHeightPx
            } else {
                lastUserItemKey?.let { turnItemHeightsPx[it] } ?: 0
            }
            return computeStreamingPinnedSpacerPx(
                usableHeightPx = usableHeightPx,
                lastUserItemIndex = lastUserItemIndex,
                userOuterHeightPx = userOuterPx,
                lastUserTopSpacingPx = lastUserTopSpacingPx,
            )
        }
        return computeExactBottomSpacerPx(
            usableHeightPx = usableHeightPx,
            lastUserItemIndex = lastUserItemIndex,
            lastTurnItemKeysEmpty = lastTurnItemKeys.isEmpty(),
            turnOuterHeightPx = measuredTurnOuterHeightPx(lastTurnItemKeys),
            lastUserTopSpacingPx = lastUserTopSpacingPx,
        )
    }

    fun computeBottomSpacerDp(
        viewportHeight: Dp,
        bottomOverlayHeightDp: Dp,
        lastUserItemIndex: Int,
        lastUserItemKey: String?,
        lastTurnItemKeys: Set<String>,
        lastUserTopSpacingDp: Dp,
        density: Density,
    ): Dp {
        val usableHeightPx = computeChatListUsableHeightPx(
            viewportHeight = viewportHeight,
            bottomOverlayHeightDp = bottomOverlayHeightDp,
            density = density,
        )
        val spacerPx = computeBottomSpacerPx(
            usableHeightPx = usableHeightPx,
            lastUserItemIndex = lastUserItemIndex,
            lastUserItemKey = lastUserItemKey,
            lastTurnItemKeys = lastTurnItemKeys,
            lastUserTopSpacingPx = with(density) { lastUserTopSpacingDp.roundToPx() },
        )
        return with(density) { spacerPx.toDp() }
    }
}

@Immutable
internal data class ChatScrollConfig(
    val activeConvId: String?,
    val waitingForChat: Boolean,
    val chatItems: List<ChatListItem>,
    val lastUserItemIndex: Int,
    val lastUserTopSpacingDp: Dp,
    val lastTurnItemKeys: Set<String>,
    val isStreaming: Boolean,
    val hasMessages: Boolean,
    val pendingJumpToLastUserTurn: Boolean,
    val scrollToUserMessageId: String? = null,
    val scrollToItemKey: String? = null,
    val savedScrollPosition: Pair<Int, Int>? = null,
)

@Immutable
internal data class ChatScrollCallbacks(
    val bottomOverlayHeightPxProvider: () -> Int,
    val onSaveScrollPosition: (conversationId: String, firstVisibleItemIndex: Int, firstVisibleItemScrollOffset: Int) -> Unit = { _, _, _ -> },
    val onAcknowledgeJumpToLastUserTurn: () -> Unit = {},
    val onAcknowledgeUserScroll: (String) -> Unit = {},
    val onAcknowledgeItemScroll: (String) -> Unit = {},
)

@Composable
internal fun rememberChatScrollController(
    config: ChatScrollConfig,
    callbacks: ChatScrollCallbacks,
): ChatScrollController {
    val activeConvId = config.activeConvId
    val waitingForChat = config.waitingForChat
    val chatItems = config.chatItems
    val lastUserItemIndex = config.lastUserItemIndex
    val lastUserTopSpacingDp = config.lastUserTopSpacingDp
    val lastTurnItemKeys = config.lastTurnItemKeys
    val isStreaming = config.isStreaming
    val hasMessages = config.hasMessages
    val pendingJumpToLastUserTurn = config.pendingJumpToLastUserTurn
    val scrollToUserMessageId = config.scrollToUserMessageId
    val scrollToItemKey = config.scrollToItemKey
    val savedScrollPosition = config.savedScrollPosition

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
            initialStreamingPad = isStreaming && initialMode == ChatScrollMode.PINNED_TO_LAST_USER_TURN,
        )
    }

    val currentOnSaveScroll by rememberUpdatedState(callbacks.onSaveScrollPosition)
    val currentOnAckJump by rememberUpdatedState(callbacks.onAcknowledgeJumpToLastUserTurn)
    val currentOnAckScroll by rememberUpdatedState(callbacks.onAcknowledgeUserScroll)
    val currentOnAckItemScroll by rememberUpdatedState(callbacks.onAcknowledgeItemScroll)
    val currentChatItems by rememberUpdatedState(chatItems)
    val currentLastTurnItemKeys by rememberUpdatedState(lastTurnItemKeys)
    val currentIsStreaming by rememberUpdatedState(isStreaming)
    val currentBottomOverlayHeightPx by rememberUpdatedState(callbacks.bottomOverlayHeightPxProvider)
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

    // Keep the constant streaming pad active while pinned and streaming, then settle cleanly to
    // exactDeficitPx once post-stream collapse animations finish.
    val isPinned = controller.mode == ChatScrollMode.PINNED_TO_LAST_USER_TURN
    LaunchedEffect(isStreaming, isPinned, controller) {
        if (!isPinned) {
            controller.updateStreamingPad(false)
        } else if (isStreaming) {
            controller.updateStreamingPad(true)
        } else if (controller.isStreamingPadActive) {
            delay(STREAMING_PAD_SETTLE_DELAY_MS)
            controller.updateStreamingPad(false)
        }
    }

    // Handle jump to latest user turn when opening a conversation from cold start / drawer.
    LaunchedEffect(activeConvId, pendingJumpToLastUserTurn, chatItems.size, lastUserTopSpacingPx, controller) {
        if (!pendingJumpToLastUserTurn) return@LaunchedEffect
        if (lastUserItemIndex >= 0) {
            controller.pinToLastUserTurn(streamingPad = currentIsStreaming)
            if (controller.listState.firstVisibleItemIndex != lastUserItemIndex ||
                controller.listState.firstVisibleItemScrollOffset != lastUserTopSpacingPx
            ) {
                withFrameNanos { }
                controller.listState.scrollToItem(index = lastUserItemIndex, scrollOffset = lastUserTopSpacingPx)
            }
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
            // Activate the constant streaming pad before scrolling so the full spacer is already
            // present during animateScrollToItem, IME dismissal, and early streaming activity.
            if (controller.userDragGeneration == dragGenAtStart &&
                idx == currentChatItems.indexOfLast { it is ChatListItem.UserMessage }
            ) {
                controller.pinToLastUserTurn(streamingPad = true)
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
                controller.pinToLastUserTurn(streamingPad = currentIsStreaming)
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

    // Guard against idle layout contractions (manually collapsing an expanded activity card,
    // switching preview/source, or image/LaTeX settling) clamping the list above the pinned latest
    // user turn. Disabled while the constant streaming pad is active because streaming height
    // changes cannot clamp under `usableHeight - userVisibleHeight`.
    val pinGuardEnabled = isPinned && !controller.isStreamingPadActive
    LaunchedEffect(controller.listState, activeConvId, lastUserItemIndex, lastUserTopSpacingPx, waitingForChat, pinGuardEnabled) {
        if (!pinGuardEnabled || waitingForChat || lastUserItemIndex <= 0) return@LaunchedEffect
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
                        !controller.isStreamingPadActive &&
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
