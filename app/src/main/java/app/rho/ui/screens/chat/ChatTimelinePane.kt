package app.rho.ui.screens.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.rho.core.model.Attachment
import app.rho.core.model.ChatMessage
import app.rho.ui.components.LoadingFeedback
import app.rho.ui.components.ProvideQuoteTextContextMenu
import app.rho.ui.components.ProvideRhoMarkdownEnvironment
import app.rho.ui.components.QuoteInterceptingClipboard
import app.rho.ui.components.QuoteTextToolbar
import app.rho.ui.components.RetryFeedback
import app.rho.ui.components.StickyThinkingHeader
import app.rho.ui.components.StickyThinkingHeaderBar
import app.rho.ui.icons.RhoIcons
import app.rho.ui.motion.RhoReveal
import app.rho.ui.theme.RhoIconSize
import app.rho.ui.components.widget.LocalWidgetWebViewPool
import app.rho.ui.components.widget.WebNetworkPermissionDialog
import app.rho.ui.components.widget.WidgetTouchWebView
import app.rho.ui.components.widget.WidgetWebViewPool
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Isolated observable holder for bottom composer overlay height so frame-by-frame IME/banner
 * height changes only invalidate timeline bottom padding/spacer rather than recomposing
 * ChatScreen's TopBar, Drawer, ComposerHost, or OverlayDialogs.
 */
@Stable
internal class BottomOverlayMetricsState {
    var heightPx by mutableIntStateOf(0)
}

/**
 * Isolated observable holder for timeline viewport height so layout/banner height changes only
 * invalidate the bottom spacer item instead of subcomposing [ChatScreen] via `BoxWithConstraints`.
 */
@Stable
internal class ViewportHeightState {
    var heightPx by mutableIntStateOf(0)
}

/**
 * Non-snapshot holder for LazyColumn viewport coordinates so onGloballyPositioned never writes
 * Compose snapshot state or triggers recompositions.
 */
private class ViewportMetricsHolder {
    var topInWindowY: Float = Float.NaN
}

private class QuoteMenuHideHolder {
    var hide: () -> Unit = {}
}

@Immutable
internal data class ChatTimelineLayoutMetrics(
    val viewportHeightState: ViewportHeightState,
    val bottomOverlayMetrics: BottomOverlayMetricsState,
)

@Immutable
internal data class ChatTimelineCallbacks(
    val onBackgroundTap: () -> Unit,
    val onQuoteText: (String) -> Unit,
    val onEditUserMessage: (ChatMessage) -> Unit,
    val onOpenImageViewer: (images: List<Attachment>, initialIndex: Int) -> Unit,
    val onClearEditing: () -> Unit,
)

@Immutable
private data class ChatTimelineUiState(
    val chatItems: List<ChatListItem>,
    val lastUserItemIndex: Int,
    val lastTurnItemKeys: Set<String>,
    val lastUserTopSpacingDp: Dp,
    val isStreaming: Boolean,
    val expandedActivityGroupIds: Set<String>,
)

@Immutable
private data class ChatTimelineViewport(
    val viewportHeightState: ViewportHeightState,
    val bottomOverlayHeightDpProvider: () -> Dp,
    val listAlpha: State<Float>,
    val onViewportTopChanged: (Float) -> Unit,
)

@Composable
internal fun ChatTimelinePane(
    state: ChatUiState,
    actions: ChatActions,
    preparation: ChatPreparation,
    layoutMetrics: ChatTimelineLayoutMetrics,
    hasProviders: Boolean,
    callbacks: ChatTimelineCallbacks,
    modifier: Modifier = Modifier,
) {
    val viewportHeightState = layoutMetrics.viewportHeightState
    val bottomOverlayMetrics = layoutMetrics.bottomOverlayMetrics
    val activeConvId = state.activeConversation?.id
    var initialChat by remember { mutableStateOf(activeConvId != null) }
    val prepared = preparation.content
    val waitingForChat = activeConvId != null && prepared == null
    LaunchedEffect(waitingForChat) { if (!waitingForChat) initialChat = false }
    val hasMessages = prepared?.hasMessages == true
    val chatItems = prepared?.items.orEmpty()
    val lastUserItemIndex = prepared?.lastUserIndex ?: -1
    val lastTurnItemKeys = prepared?.lastTurnKeys.orEmpty()
    val isStreaming = state.streamingMessageId != null
    val listAlpha = animateFloatAsState(if (waitingForChat) 0f else 1f, tween(140), label = "chat_ready")

    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val listTopPaddingPx = with(density) { CHAT_LIST_TOP_PADDING.toPx() }
    val lastUserTopSpacingDp = if (lastUserItemIndex > 0) {
        computeChatItemTopSpacing(
            prev = chatItems.getOrNull(lastUserItemIndex - 1),
            current = chatItems[lastUserItemIndex],
        )
    } else {
        0.dp
    }

    val scrollController = rememberChatScrollController(
        config = ChatScrollConfig(
            activeConvId = activeConvId,
            waitingForChat = waitingForChat,
            chatItems = chatItems,
            lastUserItemIndex = lastUserItemIndex,
            lastUserTopSpacingDp = lastUserTopSpacingDp,
            lastTurnItemKeys = lastTurnItemKeys,
            isStreaming = isStreaming,
            hasMessages = hasMessages,
            pendingJumpToLastUserTurn = state.pendingJumpToLastUserTurn,
            scrollToUserMessageId = state.scrollToUserMessageId,
            scrollToItemKey = state.scrollToItemKey,
            savedScrollPosition = state.savedScrollPosition,
        ),
        callbacks = ChatScrollCallbacks(
            bottomOverlayHeightPxProvider = { bottomOverlayMetrics.heightPx },
            onSaveScrollPosition = actions.onSaveScrollPosition,
            onAcknowledgeJumpToLastUserTurn = actions.onAcknowledgeJumpToLastUserTurn,
            onAcknowledgeUserScroll = actions.onAcknowledgeUserScroll,
            onAcknowledgeItemScroll = actions.onAcknowledgeItemScroll,
        ),
    )
    val listState = scrollController.listState

    val appContext = LocalContext.current.applicationContext
    val widgetWebViewPool = remember(appContext) { WidgetWebViewPool(appContext) }
    val lifecycleOwner = LocalLifecycleOwner.current
    var activityResumed by remember { mutableStateOf(true) }

    LaunchedEffect(widgetWebViewPool, state.activeWorkspaceDir, state.webPreviewNetworkPolicy) {
        widgetWebViewPool.updateEnvironment(
            workspaceDir = state.activeWorkspaceDir,
            policy = state.webPreviewNetworkPolicy,
        )
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> activityResumed = true
                Lifecycle.Event.ON_PAUSE -> activityResumed = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(widgetWebViewPool, activityResumed, state.isForeground) {
        widgetWebViewPool.setForeground(activityResumed && state.isForeground)
    }

    // Auto-activate visible widgets & animated SVGs once scrolling settles; zero work during scroll.
    LaunchedEffect(listState, activeConvId, widgetWebViewPool, state.isForeground) {
        if (!state.isForeground) return@LaunchedEffect
        snapshotFlow {
            widgetWebViewPool.candidateVersion
            if (listState.isScrollInProgress) {
                null
            } else {
                listState.layoutInfo.visibleItemsInfo.mapNotNull { info ->
                    val key = info.key as? String ?: return@mapNotNull null
                    if (widgetWebViewPool.isRegisteredCandidate(key)) key else null
                }
            }
        }
            .distinctUntilChanged()
            .collectLatest { visibleWidgetKeys ->
                widgetWebViewPool.setScrolling(visibleWidgetKeys == null)
                if (visibleWidgetKeys == null) return@collectLatest
                delay(80L)
                widgetWebViewPool.syncVisibleWidgets(visibleWidgetKeys)
            }
    }

    DisposableEffect(widgetWebViewPool) {
        onDispose { widgetWebViewPool.release() }
    }

    val view = LocalView.current
    val imeInsets = WindowInsets.ime
    val isImeVisible by remember(imeInsets, density) {
        derivedStateOf { imeInsets.getBottom(density) > 0 }
    }
    // Dismissing a widget keyboard otherwise leaves its caret blinking while reading.
    LaunchedEffect(view, imeInsets, density) {
        var wasVisible = false
        snapshotFlow { isImeVisible }.collect { visible ->
            if (wasVisible && !visible && view.hasWindowFocus() && view.isInTouchMode) {
                (view.findFocus() as? WidgetTouchWebView)?.clearFocus()
            }
            wasVisible = visible
        }
    }

    val widgetImeHeight = rememberWidgetImeHeight(listState, widgetWebViewPool, state.isForeground)
    val currentWidgetImeHeight by rememberUpdatedState(widgetImeHeight)
    val resolveBottomOverlayHeightDp = remember(bottomOverlayMetrics, density) {
        { maxOf(with(density) { bottomOverlayMetrics.heightPx.toDp() }, currentWidgetImeHeight) }
    }

    val viewportMetrics = remember { ViewportMetricsHolder() }
    var stickyThinkingHeader by remember(activeConvId) { mutableStateOf<StickyThinkingHeader?>(null) }
    var expandedActivityGroupIds by remember(activeConvId) { mutableStateOf(emptySet<String>()) }

    val realClipboard = LocalClipboard.current
    val currentOnQuoteText by rememberUpdatedState(callbacks.onQuoteText)
    val interceptingClipboard = remember(realClipboard) {
        QuoteInterceptingClipboard(realClipboard) { currentOnQuoteText(it) }
    }
    val quoteToolbar = remember(view, interceptingClipboard) {
        QuoteTextToolbar(view) { onCopyRequested ->
            interceptingClipboard.captureVia(onCopyRequested)
        }
    }
    val newQuoteMenuHideHolder = remember { QuoteMenuHideHolder() }
    DisposableEffect(quoteToolbar) {
        onDispose { quoteToolbar.hide() }
    }

    val currentOnBackgroundTap by rememberUpdatedState(callbacks.onBackgroundTap)
    val currentOnEditUserMessage by rememberUpdatedState(callbacks.onEditUserMessage)
    val currentOnOpenImageViewer by rememberUpdatedState(callbacks.onOpenImageViewer)
    val currentOnClearEditing by rememberUpdatedState(callbacks.onClearEditing)
    val currentListState by rememberUpdatedState(listState)
    val chatBackground = remember {
        Modifier.fillMaxSize().onChatBackgroundTap { currentOnBackgroundTap() }
    }

    val isRhoAgent = state.activeConversation?.isRhoAgent == true
    val hiddenOlderMessageCount = prepared?.hiddenOlderMessageCount ?: 0
    val pendingEarlierAnchor = remember(activeConvId) { arrayOfNulls<Pair<String, Int>>(1) }
    val currentChatItemsForAnchor by rememberUpdatedState(chatItems)
    val triggerLoadEarlier = remember(preparation, listState, pendingEarlierAnchor) {
        {
            val itemsNow = currentChatItemsForAnchor
            val firstIdx = listState.firstVisibleItemIndex
            val firstItem = itemsNow.getOrNull(firstIdx)
            val anchor = if (firstItem != null && firstItem !is ChatListItem.LoadEarlierBanner) {
                firstItem.key to listState.firstVisibleItemScrollOffset
            } else {
                itemsNow.firstOrNull { it !is ChatListItem.LoadEarlierBanner }?.let { it.key to 0 }
            }
            pendingEarlierAnchor[0] = anchor
            preparation.loadMoreEarlier()
        }
    }

    // Restore visual scroll anchor after prepending older messages so the viewport never jumps.
    LaunchedEffect(chatItems, activeConvId) {
        val anchor = pendingEarlierAnchor[0] ?: return@LaunchedEffect
        val newIdx = chatItems.indexOfFirst { it.key == anchor.first }
        if (newIdx >= 0) {
            pendingEarlierAnchor[0] = null
            listState.scrollToItem(index = newIdx, scrollOffset = anchor.second)
        }
    }

    // Automatically expand window if an explicit jump target (e.g. audio mini bar) sits in older history.
    LaunchedEffect(state.scrollToItemKey, hiddenOlderMessageCount, chatItems) {
        val targetKey = state.scrollToItemKey ?: return@LaunchedEffect
        if (hiddenOlderMessageCount > 0 && chatItems.none { it.key == targetKey }) {
            preparation.ensureAllLoaded()
        }
    }

    // Auto-load next older page when the user scrolls up to the LoadEarlierBanner.
    LaunchedEffect(listState, activeConvId, hiddenOlderMessageCount, scrollController.mode) {
        if (hiddenOlderMessageCount <= 0 || scrollController.mode != ChatScrollMode.FREE_BROWSING) return@LaunchedEffect
        snapshotFlow { listState.firstVisibleItemIndex to listState.isScrollInProgress }
            .distinctUntilChanged()
            .collect { (firstIdx, scrolling) ->
                if (firstIdx == 0 && !scrolling && pendingEarlierAnchor[0] == null) {
                    triggerLoadEarlier()
                }
            }
    }

    val codeBg = MaterialTheme.colorScheme.surfaceContainerLow
    val codeHeaderBg = MaterialTheme.colorScheme.surfaceContainer
    val itemCallbacks = remember(activeConvId, isRhoAgent, codeBg, codeHeaderBg, actions, quoteToolbar, listTopPaddingPx, triggerLoadEarlier) {
        ChatItemRenderCallbacks(
            conversationId = activeConvId,
            isRhoAgent = isRhoAgent,
            codeBg = codeBg,
            codeHeaderBg = codeHeaderBg,
            viewportTopInWindowProvider = { viewportMetrics.topInWindowY },
            onToggleActivityGroup = { groupId, nextExpanded ->
                expandedActivityGroupIds = if (nextExpanded) {
                    expandedActivityGroupIds + groupId
                } else {
                    expandedActivityGroupIds - groupId
                }
            },
            onStickyHeaderChange = { groupId, sticky ->
                if (sticky != null) stickyThinkingHeader = sticky
                else if (stickyThinkingHeader?.groupId == groupId) stickyThinkingHeader = null
            },
            onCollapseScrollToHeader = { headerTopY ->
                quoteToolbar.hide()
                newQuoteMenuHideHolder.hide()
                val topY = viewportMetrics.topInWindowY
                if (!topY.isNaN()) {
                    val delta = headerTopY - (topY + listTopPaddingPx)
                    if (delta < 0f) scope.launch { currentListState.animateScrollBy(delta) }
                }
            },
            onEditUserMessage = { msg -> currentOnEditUserMessage(msg) },
            onOpenImageViewer = { images, initialIndex -> currentOnOpenImageViewer(images, initialIndex) },
            onRetryUserMessage = { msg ->
                currentOnClearEditing()
                actions.onRetryFromUserMessage(msg.id)
            },
            onSwitchBranch = { targetId ->
                currentOnClearEditing()
                actions.onSwitchBranch(targetId)
            },
            onRegenerateMessage = actions.onRegenerateMessage,
            onRetryCurrentRound = actions.onRetryCurrentRound,
            onLoadEarlierMessages = triggerLoadEarlier,
            onRunAgentTask = actions.onRunAgentTaskNow,
            onContinueProactiveMessage = actions.onContinueProactiveMessage,
            onPreviewHtml = actions.onPreviewHtml,
            onOpenHtmlCode = actions.onOpenHtmlCode,
            onPreviewWidget = actions.onPreviewWidget,
            onOpenWidgetCode = actions.onOpenWidgetCode,
            onOpenCodeViewer = actions.onOpenCodeViewer,
        )
    }

    Box(modifier = modifier.fillMaxSize()) {
        if (!hasMessages) {
            Box(modifier = chatBackground)
        }
        if (preparation.failed) {
            RetryFeedback("会话加载失败", preparation::retry, Modifier.align(Alignment.Center))
        } else if (waitingForChat) {
            LoadingFeedback(
                label = "正在加载会话…",
                modifier = Modifier.align(Alignment.Center),
                immediate = initialChat,
                delayMs = 50L,
            )
        } else if (!hasMessages) {
            AnimatedVisibility(
                visible = !state.emptyStateDismissed || !hasProviders,
                enter = fadeIn(tween(150)),
                exit = fadeOut(tween(150)),
            ) {
                EmptyChatPlaceholder(
                    hasProviders = hasProviders,
                    onOpenProviders = actions.onOpenProviders,
                    isRhoAgent = state.activeConversation?.isRhoAgent == true,
                    onOpenRhoAgentHub = actions.onOpenRhoAgentHub,
                    modifier = Modifier.padding(bottom = resolveBottomOverlayHeightDp()),
                )
            }
        } else {
            ProvideRhoMarkdownEnvironment(
                workspaceRoot = state.activeWorkspaceDir,
                onPreviewHtml = actions.onPreviewHtml,
                onOpenHtmlCode = actions.onOpenHtmlCode,
                onOpenCodeViewer = actions.onOpenCodeViewer,
            ) {
                ProvideQuoteTextContextMenu(
                    interceptingClipboard = interceptingClipboard,
                    onHideReady = { newQuoteMenuHideHolder.hide = it },
                ) {
                    CompositionLocalProvider(
                        LocalTextToolbar provides quoteToolbar,
                        LocalWidgetWebViewPool provides widgetWebViewPool,
                    ) {
                        val timelineUiState = ChatTimelineUiState(
                            chatItems = chatItems,
                            lastUserItemIndex = lastUserItemIndex,
                            lastTurnItemKeys = lastTurnItemKeys,
                            lastUserTopSpacingDp = lastUserTopSpacingDp,
                            isStreaming = isStreaming,
                            expandedActivityGroupIds = expandedActivityGroupIds,
                        )
                        val timelineViewport = remember(
                            viewportHeightState,
                            resolveBottomOverlayHeightDp,
                            listAlpha,
                            viewportMetrics,
                        ) {
                            ChatTimelineViewport(
                                viewportHeightState = viewportHeightState,
                                bottomOverlayHeightDpProvider = resolveBottomOverlayHeightDp,
                                listAlpha = listAlpha,
                                onViewportTopChanged = { viewportMetrics.topInWindowY = it },
                            )
                        }
                        ChatTimelineLazyColumn(
                            uiState = timelineUiState,
                            scrollController = scrollController,
                            viewport = timelineViewport,
                            itemCallbacks = itemCallbacks,
                            modifier = chatBackground,
                        )
                    }
                }
            }
        }

        StickyThinkingHeaderOverlay(
            header = if (hasMessages) stickyThinkingHeader else null,
            modifier = Modifier.align(Alignment.TopCenter),
        )

        if (hasMessages && !waitingForChat) {
            JumpToBottomButtonOverlay(
                listState = listState,
                lastMessageIndex = chatItems.lastIndex,
                bottomOverlayHeightDpProvider = resolveBottomOverlayHeightDp,
                onJumpToBottom = {
                    scrollController.releasePin()
                    scope.launch {
                        if (chatItems.isNotEmpty()) {
                            listState.animateScrollToItem(index = chatItems.size)
                        }
                    }
                },
                modifier = Modifier.align(Alignment.BottomEnd),
            )
        }
    }

    widgetWebViewPool.pendingNetworkPrompt?.let { prompt ->
        WebNetworkPermissionDialog(
            prompt = prompt,
            onAllow = { widgetWebViewPool.respondToNetworkPrompt(allow = true) },
            onDeny = { widgetWebViewPool.respondToNetworkPrompt(allow = false) },
        )
    }
}

/**
 * Isolated scope for [ChatTimelineViewport.bottomOverlayHeightDpProvider] reads so frame-by-frame
 * IME and composer banner height animations only re-measure the LazyColumn padding & bottom spacer
 * without recomposing [ChatTimelinePane]'s CompositionLocals, WebView pool setup, or overlays.
 */
@Composable
private fun ChatTimelineLazyColumn(
    uiState: ChatTimelineUiState,
    scrollController: ChatScrollController,
    viewport: ChatTimelineViewport,
    itemCallbacks: ChatItemRenderCallbacks,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val chatItems = uiState.chatItems
    val lastUserItemIndex = uiState.lastUserItemIndex
    val lastTurnItemKeys = uiState.lastTurnItemKeys
    val lastUserTopSpacingDp = uiState.lastUserTopSpacingDp
    val isStreaming = uiState.isStreaming
    val expandedActivityGroupIds = uiState.expandedActivityGroupIds
    val bottomOverlayHeightDp = viewport.bottomOverlayHeightDpProvider()
    val lastUserItemKey = chatItems.getOrNull(lastUserItemIndex)?.key
    LazyColumn(
        state = scrollController.listState,
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = CHAT_LIST_TOP_PADDING,
            bottom = bottomOverlayHeightDp + CHAT_LIST_BOTTOM_EXTRA_PADDING,
        ),
        verticalArrangement = Arrangement.Top,
        modifier = modifier
            .graphicsLayer { alpha = viewport.listAlpha.value }
            .onGloballyPositioned { coords ->
                viewport.onViewportTopChanged(coords.positionInWindow().y)
            },
    ) {
        itemsIndexed(
            items = chatItems,
            key = { _, item -> item.key },
            contentType = { _, item -> item.contentType },
        ) { index, item ->
            val isInLastTurn = lastUserItemIndex >= 0 && index >= lastUserItemIndex
            val animateLastTurnItem = isInLastTurn && item !is ChatListItem.UserMessage
            val topSpacing = computeChatItemTopSpacing(
                prev = chatItems.getOrNull(index - 1),
                current = item,
            )
            val isActivityExpanded = item is ChatListItem.AssistantActivity &&
                item.group.id in expandedActivityGroupIds
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (isInLastTurn) {
                            Modifier
                                .then(
                                    if (animateLastTurnItem) {
                                        Modifier.animateItem(
                                            fadeInSpec = if (isStreaming) {
                                                tween(durationMillis = 160, easing = FastOutSlowInEasing)
                                            } else {
                                                null
                                            },
                                            placementSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                                            fadeOutSpec = if (isStreaming) {
                                                null
                                            } else {
                                                tween(durationMillis = 150)
                                            },
                                        )
                                    } else {
                                        Modifier
                                    },
                                )
                                .onSizeChanged { size ->
                                    scrollController.recordTurnItemHeight(
                                        key = item.key,
                                        heightPx = size.height,
                                        isLastUserItem = index == lastUserItemIndex,
                                    )
                                }
                        } else {
                            Modifier
                        },
                    )
                    .padding(top = topSpacing),
            ) {
                ChatListItemContent(
                    item = item,
                    callbacks = itemCallbacks,
                    isStreaming = isStreaming,
                    isActivityExpanded = isActivityExpanded,
                    expandedActivityGroupIds = expandedActivityGroupIds,
                    isInLastTurn = isInLastTurn,
                )
            }
        }
        item(key = "__bottom_spacer__") {
            val viewportHeight = with(density) { viewport.viewportHeightState.heightPx.toDp() }
            val spacerDp = scrollController.computeBottomSpacerDp(
                viewportHeight = viewportHeight,
                bottomOverlayHeightDp = bottomOverlayHeightDp,
                lastUserItemIndex = lastUserItemIndex,
                lastUserItemKey = lastUserItemKey,
                lastTurnItemKeys = lastTurnItemKeys,
                lastUserTopSpacingDp = lastUserTopSpacingDp,
                density = density,
            )
            Spacer(modifier = Modifier.height(spacerDp))
        }
    }
}

@Composable
private fun JumpToBottomButtonOverlay(
    listState: androidx.compose.foundation.lazy.LazyListState,
    lastMessageIndex: Int,
    bottomOverlayHeightDpProvider: () -> Dp,
    onJumpToBottom: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val showButton by remember(listState, lastMessageIndex) {
        derivedStateOf {
            if (lastMessageIndex < 0) return@derivedStateOf false
            val layoutInfo = listState.layoutInfo
            val lastVisible = layoutInfo.visibleItemsInfo.lastOrNull() ?: return@derivedStateOf false
            when {
                lastVisible.index < lastMessageIndex -> true
                lastVisible.index == lastMessageIndex ->
                    lastVisible.offset + lastVisible.size > layoutInfo.viewportEndOffset + 48
                else -> false
            }
        }
    }
    val bottomPad = bottomOverlayHeightDpProvider() + 12.dp
    RhoReveal(
        visible = showButton,
        modifier = modifier.padding(end = 14.dp, bottom = bottomPad),
        enterDurationMs = 180,
        exitDurationMs = 140,
        label = "chat_jump_to_bottom",
    ) {
        Surface(
            onClick = onJumpToBottom,
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant),
            shadowElevation = 3.dp,
            modifier = Modifier.size(40.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = RhoIcons.ChevronDown,
                    contentDescription = "回到底部",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(RhoIconSize.md),
                )
            }
        }
    }
}

@Composable
private fun StickyThinkingHeaderOverlay(
    header: StickyThinkingHeader?,
    modifier: Modifier = Modifier,
) {
    RhoReveal(
        value = header,
        modifier = modifier,
        expandFrom = Alignment.Top,
        enterDurationMs = 160,
        exitDurationMs = 140,
        label = "sticky_thinking_header",
    ) { rendered ->
        StickyThinkingHeaderBar(state = rendered)
    }
}
