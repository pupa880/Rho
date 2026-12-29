package app.rho.ui.screens.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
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
import app.rho.ui.components.verticalRevealEnter
import app.rho.ui.components.verticalRevealExit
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
 * Non-snapshot holder for LazyColumn viewport coordinates so onGloballyPositioned never writes
 * Compose snapshot state or triggers recompositions.
 */
private class ViewportMetricsHolder {
    var topInWindowY: Float = Float.NaN
}

private class StickyHeaderSnapshotHolder {
    var last: StickyThinkingHeader? = null
}

private class QuoteMenuHideHolder {
    var hide: () -> Unit = {}
}

@Composable
internal fun ChatTimelinePane(
    state: ChatUiState,
    actions: ChatActions,
    preparation: ChatPreparation,
    viewportHeight: Dp,
    hasProviders: Boolean,
    bottomOverlayMetrics: BottomOverlayMetricsState,
    onBackgroundTap: () -> Unit,
    onQuoteText: (String) -> Unit,
    onEditUserMessage: (ChatMessage) -> Unit,
    onOpenImageViewer: (images: List<Attachment>, initialIndex: Int) -> Unit,
    onClearEditing: () -> Unit,
    modifier: Modifier = Modifier,
) {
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
        activeConvId = activeConvId,
        waitingForChat = waitingForChat,
        chatItems = chatItems,
        lastUserItemIndex = lastUserItemIndex,
        lastUserTopSpacingDp = lastUserTopSpacingDp,
        lastTurnItemKeys = lastTurnItemKeys,
        bottomOverlayHeightPxProvider = { bottomOverlayMetrics.heightPx },
        hasMessages = hasMessages,
        pendingJumpToLastUserTurn = state.pendingJumpToLastUserTurn,
        scrollToUserMessageId = state.scrollToUserMessageId,
        scrollToItemKey = state.scrollToItemKey,
        savedScrollPosition = state.savedScrollPosition,
        onSaveScrollPosition = actions.onSaveScrollPosition,
        onAcknowledgeJumpToLastUserTurn = actions.onAcknowledgeJumpToLastUserTurn,
        onAcknowledgeUserScroll = actions.onAcknowledgeUserScroll,
        onAcknowledgeItemScroll = actions.onAcknowledgeItemScroll,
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
    val currentOnQuoteText by rememberUpdatedState(onQuoteText)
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

    val currentOnBackgroundTap by rememberUpdatedState(onBackgroundTap)
    val currentOnEditUserMessage by rememberUpdatedState(onEditUserMessage)
    val currentOnOpenImageViewer by rememberUpdatedState(onOpenImageViewer)
    val currentOnClearEditing by rememberUpdatedState(onClearEditing)
    val currentListState by rememberUpdatedState(listState)
    val currentScrollController by rememberUpdatedState(scrollController)
    val currentViewportHeight by rememberUpdatedState(viewportHeight)
    val currentLastUserItemIndex by rememberUpdatedState(lastUserItemIndex)
    val currentLastTurnItemKeys by rememberUpdatedState(lastTurnItemKeys)
    val currentLastUserTopSpacingPx by rememberUpdatedState(with(density) { lastUserTopSpacingDp.roundToPx() })
    val chatBackground = remember {
        Modifier.fillMaxSize().onChatBackgroundTap { currentOnBackgroundTap() }
    }

    val codeBg = MaterialTheme.colorScheme.surfaceContainerHighest
    val codeHeaderBg = MaterialTheme.colorScheme.surfaceContainerHigh
    val itemCallbacks = remember(activeConvId, codeBg, codeHeaderBg, actions, quoteToolbar, listTopPaddingPx, density) {
        ChatItemRenderCallbacks(
            conversationId = activeConvId,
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
            onActivityShrinkStart = { token, heightPx, heightIncludedInOuter ->
                val usableHeightPx = computeChatListUsableHeightPx(
                    viewportHeight = currentViewportHeight,
                    bottomOverlayHeightDp = resolveBottomOverlayHeightDp(),
                    density = density,
                )
                currentScrollController.beginShrinkReserve(
                    token = token,
                    heightPx = heightPx,
                    heightIncludedInOuter = heightIncludedInOuter,
                    usableHeightPx = usableHeightPx,
                    lastUserItemIndex = currentLastUserItemIndex,
                    lastTurnItemKeys = currentLastTurnItemKeys,
                    lastUserTopSpacingPx = currentLastUserTopSpacingPx,
                )
            },
            onActivityShrinkEnd = { token ->
                currentScrollController.endShrinkReserve(token)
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
            LoadingFeedback("正在加载会话…", Modifier.align(Alignment.Center), immediate = initialChat)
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
                        ChatTimelineLazyColumn(
                            listState = listState,
                            chatItems = chatItems,
                            lastUserItemIndex = lastUserItemIndex,
                            lastTurnItemKeys = lastTurnItemKeys,
                            lastUserTopSpacingDp = lastUserTopSpacingDp,
                            viewportHeight = viewportHeight,
                            bottomOverlayHeightDpProvider = resolveBottomOverlayHeightDp,
                            listAlpha = listAlpha,
                            isStreaming = isStreaming,
                            expandedActivityGroupIds = expandedActivityGroupIds,
                            itemCallbacks = itemCallbacks,
                            scrollController = scrollController,
                            chatBackground = chatBackground,
                            onViewportTopChanged = { viewportMetrics.topInWindowY = it },
                        )
                    }
                }
            }
        }

        StickyThinkingHeaderOverlay(
            header = if (hasMessages) stickyThinkingHeader else null,
            modifier = Modifier.align(Alignment.TopCenter),
        )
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
 * Isolated scope for [bottomOverlayHeightDpProvider] reads so frame-by-frame IME and composer
 * banner height animations only re-measure the LazyColumn padding & bottom spacer without
 * recomposing [ChatTimelinePane]'s CompositionLocals, WebView pool setup, or overlays.
 */
@Composable
private fun ChatTimelineLazyColumn(
    listState: androidx.compose.foundation.lazy.LazyListState,
    chatItems: List<ChatListItem>,
    lastUserItemIndex: Int,
    lastTurnItemKeys: Set<String>,
    lastUserTopSpacingDp: Dp,
    viewportHeight: Dp,
    bottomOverlayHeightDpProvider: () -> Dp,
    listAlpha: androidx.compose.runtime.State<Float>,
    isStreaming: Boolean,
    expandedActivityGroupIds: Set<String>,
    itemCallbacks: ChatItemRenderCallbacks,
    scrollController: ChatScrollController,
    chatBackground: Modifier,
    onViewportTopChanged: (Float) -> Unit,
) {
    val density = LocalDensity.current
    val bottomOverlayHeightDp = bottomOverlayHeightDpProvider()
    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = CHAT_LIST_TOP_PADDING,
            bottom = bottomOverlayHeightDp + CHAT_LIST_BOTTOM_EXTRA_PADDING,
        ),
        verticalArrangement = Arrangement.Top,
        modifier = chatBackground
            .graphicsLayer { alpha = listAlpha.value }
            .onGloballyPositioned { coords ->
                onViewportTopChanged(coords.positionInWindow().y)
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
                                    scrollController.recordTurnItemHeight(item.key, size.height)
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
            val spacerDp = scrollController.computeBottomSpacerDp(
                viewportHeight = viewportHeight,
                bottomOverlayHeightDp = bottomOverlayHeightDp,
                lastUserItemIndex = lastUserItemIndex,
                lastTurnItemKeys = lastTurnItemKeys,
                lastUserTopSpacingDp = lastUserTopSpacingDp,
                density = density,
            )
            Spacer(modifier = Modifier.height(spacerDp))
        }
    }
}

@Composable
private fun StickyThinkingHeaderOverlay(
    header: StickyThinkingHeader?,
    modifier: Modifier = Modifier,
) {
    val snapshotHolder = remember { StickyHeaderSnapshotHolder() }
    if (header != null) {
        snapshotHolder.last = header
    }
    val rendered = header ?: snapshotHolder.last
    AnimatedVisibility(
        visible = header != null,
        enter = verticalRevealEnter(expandFrom = Alignment.Top, durationMs = 160),
        exit = verticalRevealExit(shrinkTowards = Alignment.Top, durationMs = 140),
        modifier = modifier,
    ) {
        if (rendered != null) {
            StickyThinkingHeaderBar(state = rendered)
        }
    }
}
