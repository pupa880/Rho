package app.rho.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.rho.core.model.BuiltInToolId
import app.rho.core.model.Conversation
import app.rho.ui.components.ImageViewerDialog
import app.rho.ui.components.ImageViewerItem
import app.rho.ui.components.ImageViewerRequest
import app.rho.ui.components.LoadingFeedback
import app.rho.ui.components.ProvideQuoteTextContextMenu
import app.rho.ui.components.ProvideRhoMarkdownEnvironment
import app.rho.ui.components.QuoteInterceptingClipboard
import app.rho.ui.components.QuoteTextToolbar
import app.rho.ui.components.RetryFeedback
import app.rho.ui.components.StickyThinkingHeader
import app.rho.ui.components.StickyThinkingHeaderBar
import app.rho.ui.components.widget.LocalWidgetWebViewPool
import app.rho.ui.components.widget.WidgetTouchWebView
import app.rho.ui.components.widget.WidgetWebViewPool
import app.rho.ui.data.AttachmentImportResult
import app.rho.ui.screens.chat.ChatActions
import app.rho.ui.screens.chat.ChatComposerOverlaySection
import app.rho.ui.screens.chat.ChatComposerState
import app.rho.ui.screens.chat.ChatDrawerActions
import app.rho.ui.screens.chat.ChatDrawerSheetContent
import app.rho.ui.screens.chat.ChatInputActions
import app.rho.ui.screens.chat.ChatInputCapabilities
import app.rho.ui.screens.chat.ChatItemRenderCallbacks
import app.rho.ui.screens.chat.ChatListItem
import app.rho.ui.screens.chat.ChatListItemContent
import app.rho.ui.screens.chat.ChatTopBar
import app.rho.ui.screens.chat.ChatUiState
import app.rho.ui.screens.chat.EmptyChatPlaceholder
import app.rho.ui.screens.chat.ModelSwitchBottomSheet
import app.rho.ui.screens.chat.RenameConversationDialog
import app.rho.ui.screens.chat.ToolsQuickSheet
import app.rho.ui.screens.chat.ToolsSheetActions
import app.rho.ui.screens.chat.ToolsSheetState
import app.rho.ui.screens.chat.createTempImageUri
import app.rho.ui.screens.chat.onChatBackgroundTap
import app.rho.ui.screens.chat.rememberWidgetImeHeight
import app.rho.ui.screens.chat.rememberChatPreparation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@Composable
fun ChatScreen(
    state: ChatUiState,
    actions: ChatActions,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val density = LocalDensity.current
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val inputFocusRequester = remember { FocusRequester() }
    val inputInteractionSource = remember { MutableInteractionSource() }
    val snackbarHostState = remember { SnackbarHostState() }

    val activeConversation = state.activeConversation
    val activeConvId = activeConversation?.id
    var initialChat by remember { mutableStateOf(activeConvId != null) }
    val preparation = rememberChatPreparation(state, actions)
    val prepared = preparation.content
    val waitingForChat = activeConvId != null && prepared == null
    LaunchedEffect(waitingForChat) { if (!waitingForChat) initialChat = false }
    val hasMessages = prepared?.hasMessages == true
    val chatItems = prepared?.items.orEmpty()
    val lastUserItemIndex = prepared?.lastUserIndex ?: -1
    val lastTurnItemKeys = prepared?.lastTurnKeys.orEmpty()
    val listAlpha = animateFloatAsState(if (waitingForChat) 0f else 1f, tween(140), label = "chat_ready")

    val messageStartSpacingPx = with(density) { 18.dp.roundToPx() }
    val lastUserTopSpacingDp = if (lastUserItemIndex > 0) 18.dp else 0.dp
    val lastUserTopSpacingPx = if (lastUserItemIndex > 0) messageStartSpacingPx else 0
    val listState = remember(activeConvId, waitingForChat) {
        val initialIndex = when {
            state.pendingJumpToLastUserTurn && lastUserItemIndex >= 0 -> lastUserItemIndex
            !state.pendingJumpToLastUserTurn -> state.savedScrollPosition?.first ?: 0
            else -> 0
        }
        val initialOffset = when {
            state.pendingJumpToLastUserTurn && lastUserItemIndex >= 0 -> lastUserTopSpacingPx
            !state.pendingJumpToLastUserTurn -> state.savedScrollPosition?.second ?: 0
            else -> 0
        }
        LazyListState(
            firstVisibleItemIndex = initialIndex,
            firstVisibleItemScrollOffset = initialOffset,
        )
    }
    val currentOnSaveScroll by rememberUpdatedState(actions.onSaveScrollPosition)
    val appContext = LocalContext.current.applicationContext
    val widgetWebViewPool = remember(appContext) { WidgetWebViewPool(appContext) }
    val lifecycleOwner = LocalLifecycleOwner.current
    var activityResumed by remember { mutableStateOf(true) }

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
        onDispose {
            widgetWebViewPool.release()
        }
    }

    DisposableEffect(activeConvId, listState) {
        onDispose {
            if (activeConvId != null && !waitingForChat) {
                currentOnSaveScroll(
                    activeConvId,
                    listState.firstVisibleItemIndex,
                    listState.firstVisibleItemScrollOffset,
                )
            }
        }
    }

    var bottomOverlayHeightPx by remember { mutableIntStateOf(0) }
    val widgetImeHeight = rememberWidgetImeHeight(listState, widgetWebViewPool, state.isForeground)
    val bottomOverlayHeightDp = maxOf(with(density) { bottomOverlayHeightPx.toDp() }, widgetImeHeight)
    var listViewportTopInWindow by remember { mutableFloatStateOf(Float.NaN) }
    val listTopPaddingPx = with(density) { 12.dp.toPx() }
    var stickyThinkingHeader by remember(activeConvId) { mutableStateOf<StickyThinkingHeader?>(null) }
    var expandedActivityGroupIds by remember(activeConvId) { mutableStateOf(emptySet<String>()) }

    val composerState = remember { ChatComposerState() }
    var showModelSheet by remember { mutableStateOf(false) }
    var showToolsSheet by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<Conversation?>(null) }
    var imageViewerRequest by remember { mutableStateOf<ImageViewerRequest?>(null) }
    var unsupportedAttachmentDialog by remember { mutableStateOf<AttachmentImportResult.Unsupported?>(null) }

    // Preserve composer draft across conversation switches; only detach old-conversation edit target.
    var lastObservedConvId by remember { mutableStateOf(activeConvId) }
    LaunchedEffect(activeConvId) {
        if (activeConvId != lastObservedConvId) {
            lastObservedConvId = activeConvId
            if (composerState.editingMessage != null) {
                composerState.clearEditing()
            }
        }
    }

    var pendingFocusAfterQuote by remember { mutableStateOf(false) }
    LaunchedEffect(state.pendingQuotedText) {
        val quoted = state.pendingQuotedText ?: return@LaunchedEffect
        composerState.insertQuote(quoted)
        actions.onAcknowledgePendingQuotedText()
        pendingFocusAfterQuote = true
    }
    LaunchedEffect(pendingFocusAfterQuote) {
        if (!pendingFocusAfterQuote) return@LaunchedEffect
        delay(280L)
        withFrameNanos { }
        try {
            inputFocusRequester.requestFocus()
        } catch (_: Throwable) {
        }
        keyboard?.show()
        pendingFocusAfterQuote = false
    }

    LaunchedEffect(state.pendingComposerRestore?.id) {
        val restore = state.pendingComposerRestore ?: return@LaunchedEffect
        composerState.restoreQueuedContent(restore.blocks, restore.attachments)
        actions.onAcknowledgeComposerRestore(restore.conversationId, restore.id)
        if (restore.focusInput) {
            composerState.showAttachmentPanel = false
            withFrameNanos { }
            try {
                inputFocusRequester.requestFocus()
            } catch (_: Throwable) {
            }
            keyboard?.show()
        }
    }

    var pendingCameraUri by remember { mutableStateOf<Uri?>(null) }
    suspend fun importAttachment(uri: Uri, fromCamera: Boolean = false, recent: Boolean = false) {
        val source = uri.toString()
        composerState.trackAttachmentImport(source) {
            val result = try {
                actions.onResolveAttachment(uri, fromCamera)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                AttachmentImportResult.Unsupported("附件导入失败", "无法读取附件，请重试或重新选择。")
            }
            when (result) {
                is AttachmentImportResult.Success -> if (recent) {
                    composerState.registerRecentPhotoAttachment(source, result.attachment)
                } else {
                    composerState.addAttachmentIfAbsent(result.attachment)
                }
                is AttachmentImportResult.Unsupported -> unsupportedAttachmentDialog = result
            }
        }
    }
    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(),
    ) { uris ->
        scope.launch {
            uris.forEach { uri ->
                importAttachment(uri)
            }
        }
    }
    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            importAttachment(uri)
        }
    }
    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture(),
    ) { success ->
        val uri = pendingCameraUri
        if (success && uri != null) {
            scope.launch {
                importAttachment(uri, fromCamera = true)
            }
        }
        pendingCameraUri = null
    }

    LaunchedEffect(state.statusBanner) {
        if (!state.statusBanner.isNullOrBlank()) {
            snackbarHostState.showSnackbar(state.statusBanner)
            actions.onDismissBanner()
        }
    }

    val turnItemHeightsPx = remember { mutableStateMapOf<String, Int>() }
    LaunchedEffect(lastTurnItemKeys) {
        turnItemHeightsPx.keys.retainAll(lastTurnItemKeys)
    }

    // Track whether the viewport is currently pinned at the top of the latest user turn.
    // Any user drag immediately releases pinning so we never fight manual scrolling.
    var pinnedToLastUserTurn by remember(activeConvId) { mutableStateOf(state.pendingJumpToLastUserTurn) }
    LaunchedEffect(listState, activeConvId) {
        listState.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start) {
                pinnedToLastUserTurn = false
            }
        }
    }

    val selectedPair = state.selectedPair
    val isStreaming = state.streamingMessageId != null
    // Hold full bottom spacer while streaming (and briefly after while collapse animations finish)
    // so shrinking activity previews never reduce LazyColumn scroll range and clamp the user turn downward.
    var keepStreamingSpacerFloor by remember(activeConvId) { mutableStateOf(isStreaming) }
    LaunchedEffect(isStreaming, activeConvId) {
        if (isStreaming) {
            keepStreamingSpacerFloor = true
        } else if (keepStreamingSpacerFloor) {
            delay(320L)
            keepStreamingSpacerFloor = false
        }
    }

    LaunchedEffect(activeConvId, state.pendingJumpToLastUserTurn, chatItems.size) {
        if (!state.pendingJumpToLastUserTurn) return@LaunchedEffect
        if (lastUserItemIndex >= 0) {
            val targetOffset = if (lastUserItemIndex > 0) messageStartSpacingPx else 0
            if (listState.firstVisibleItemIndex != lastUserItemIndex || listState.firstVisibleItemScrollOffset != targetOffset) {
                withFrameNanos { }
                listState.scrollToItem(index = lastUserItemIndex, scrollOffset = targetOffset)
            }
            pinnedToLastUserTurn = true
            actions.onAcknowledgeJumpToLastUserTurn()
        } else if (hasMessages) {
            actions.onAcknowledgeJumpToLastUserTurn()
        }
    }

    val imeInsets = WindowInsets.ime
    val isImeVisible by remember(imeInsets, density) {
        derivedStateOf { imeInsets.getBottom(density) > 0 }
    }
    val currentChatItems by rememberUpdatedState(chatItems)
    LaunchedEffect(state.scrollToUserMessageId, listState) {
        if (waitingForChat) return@LaunchedEffect
        val targetId = state.scrollToUserMessageId ?: return@LaunchedEffect
        try {
            val idx = snapshotFlow {
                currentChatItems.indexOfFirst { it is ChatListItem.UserMessage && it.messageId == targetId }
            }.first { it >= 0 }
            val targetOffset = if (idx > 0) messageStartSpacingPx else 0
            withFrameNanos { }
            listState.animateScrollToItem(index = idx, scrollOffset = targetOffset)
            if (!listState.isScrollInProgress &&
                (listState.firstVisibleItemIndex != idx || listState.firstVisibleItemScrollOffset != targetOffset)
            ) {
                listState.scrollToItem(index = idx, scrollOffset = targetOffset)
            }
            if (isImeVisible) {
                withTimeoutOrNull(400L) { snapshotFlow { isImeVisible }.first { !it } }
                withFrameNanos { }
                if (!listState.isScrollInProgress &&
                    (listState.firstVisibleItemIndex != idx || listState.firstVisibleItemScrollOffset != targetOffset)
                ) {
                    listState.scrollToItem(index = idx, scrollOffset = targetOffset)
                }
            }
            if (idx == currentChatItems.indexOfLast { it is ChatListItem.UserMessage }) {
                pinnedToLastUserTurn = true
            }
        } finally {
            actions.onAcknowledgeUserScroll(targetId)
        }
    }

    // Guard against non-streaming height contractions (e.g. collapsing activity timeline,
    // switching preview/source, or image/LaTeX layout settling) clamping the list above the
    // pinned latest user turn before __bottom_spacer__ recomposes on the next frame.
    val currentPendingScroll by rememberUpdatedState(state.scrollToUserMessageId != null || state.pendingJumpToLastUserTurn)
    LaunchedEffect(listState, activeConvId, lastUserItemIndex, waitingForChat, pinnedToLastUserTurn) {
        if (!pinnedToLastUserTurn || waitingForChat || lastUserItemIndex <= 0) return@LaunchedEffect
        val targetOffset = messageStartSpacingPx
        var lastAttemptedPos: Pair<Int, Int>? = null
        snapshotFlow {
            Triple(
                listState.firstVisibleItemIndex,
                listState.firstVisibleItemScrollOffset,
                listState.isScrollInProgress,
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
                    if (pinnedToLastUserTurn && !listState.isScrollInProgress) {
                        listState.scrollToItem(index = lastUserItemIndex, scrollOffset = targetOffset)
                    }
                }
            } else {
                lastAttemptedPos = null
            }
        }
    }

    val realClipboard = LocalClipboard.current
    val view = LocalView.current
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
    val composerFocused by inputInteractionSource.collectIsFocusedAsState()
    val chatBackground = Modifier.fillMaxSize().onChatBackgroundTap {
        composerState.showAttachmentPanel = false
        if (composerFocused || view.findFocus() is WidgetTouchWebView) {
            keyboard?.hide()
            focusManager.clearFocus()
        }
    }
    val currentOnQuoteText by rememberUpdatedState<(String) -> Unit> { quoted ->
        composerState.insertQuote(quoted)
        scope.launch {
            withFrameNanos { }
            try {
                inputFocusRequester.requestFocus()
            } catch (_: Throwable) {
            }
            keyboard?.show()
        }
    }
    val interceptingClipboard = remember(realClipboard) {
        QuoteInterceptingClipboard(realClipboard) { currentOnQuoteText(it) }
    }
    val quoteToolbar = remember(view, interceptingClipboard) {
        QuoteTextToolbar(view) { onCopyRequested ->
            interceptingClipboard.captureVia(onCopyRequested)
        }
    }
    DisposableEffect(quoteToolbar) {
        onDispose { quoteToolbar.hide() }
    }

    val currentEnabledTools = activeConversation?.enabledTools ?: state.draftEnabledTools
    val currentEnabledConnectors = activeConversation?.enabledConnectors ?: state.draftEnabledConnectors
    val configuredWebProviders = remember(state.webProviders) { state.webProviders.filter { it.isConfigured } }
    val activeWebProvider = remember(configuredWebProviders, state.activeWebProviderId) {
        configuredWebProviders.firstOrNull { it.id == state.activeWebProviderId }
    }
    val activeToolCount = remember(currentEnabledTools, activeWebProvider, currentEnabledConnectors) {
        val webCount = if (activeWebProvider == null) 0
        else currentEnabledTools.count { tool ->
            when (tool) {
                BuiltInToolId.WEB_SEARCH -> activeWebProvider.supportsSearch
                BuiltInToolId.WEB_FETCH -> activeWebProvider.supportsFetch
                BuiltInToolId.CURL, BuiltInToolId.READ_IMAGE, BuiltInToolId.RUN_JS -> false
            }
        }
        val standaloneCount = listOf(BuiltInToolId.CURL, BuiltInToolId.READ_IMAGE, BuiltInToolId.RUN_JS).count { it in currentEnabledTools }
        webCount + standaloneCount + currentEnabledConnectors.size
    }

    val currentOnDismissEmptyState by rememberUpdatedState(actions.onDismissEmptyState)
    val currentMessagesEmpty by rememberUpdatedState(!hasMessages && !waitingForChat)
    val hasProviders = remember(state.providers) { state.providers.any { it.enabled && it.models.isNotEmpty() } }
    val currentHasProviders by rememberUpdatedState(hasProviders)
    LaunchedEffect(inputInteractionSource) {
        inputInteractionSource.interactions.collect { interaction ->
            if (interaction is FocusInteraction.Focus || interaction is PressInteraction.Press) {
                if (currentMessagesEmpty && currentHasProviders) currentOnDismissEmptyState()
                if (composerState.showAttachmentPanel) composerState.showAttachmentPanel = false
            }
        }
    }

    val drawerActions = remember(actions) {
        ChatDrawerActions(
            onNewConversation = {
                actions.onNewConversation()
                scope.launch { drawerState.close() }
            },
            onOpenConversation = { id ->
                actions.onOpenConversation(id)
                scope.launch { drawerState.close() }
            },
            onRenameRequest = { renameTarget = it },
            onDeleteConversation = actions.onDeleteConversation,
            onOpenUsageStats = {
                scope.launch { drawerState.close() }
                actions.onOpenUsageStats()
            },
            onOpenSettings = {
                scope.launch { drawerState.close() }
                actions.onOpenSettings()
            },
        )
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = drawerState.isOpen || !isImeVisible,
        drawerContent = {
            ChatDrawerSheetContent(
                conversations = state.conversations,
                activeConversationId = activeConvId,
                streamingConversationIds = state.streamingConversationIds,
                isDrawerOpen = drawerState.isOpen,
                actions = drawerActions,
            )
        },
    ) {
        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHostState) },
            containerColor = MaterialTheme.colorScheme.surface,
            topBar = {
                ChatTopBar(
                    title = activeConversation?.title ?: "新对话",
                    modelLabel = selectedPair?.second?.effectiveName ?: "选择模型",
                    onOpenDrawer = {
                        focusManager.clearFocus()
                        keyboard?.hide()
                        scope.launch { drawerState.open() }
                    },
                    onOpenModelSheet = {
                        focusManager.clearFocus()
                        keyboard?.hide()
                        showModelSheet = true
                    },
                    onNewConversation = actions.onNewConversation,
                )
            },
        ) { innerPadding ->
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = innerPadding.calculateTopPadding()),
            ) {
                val viewportHeight = maxHeight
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
                            modifier = Modifier.padding(bottom = bottomOverlayHeightDp),
                        )
                    }
                } else {
                    val itemCallbacks = ChatItemRenderCallbacks(
                        isStreaming = isStreaming,
                        codeBg = MaterialTheme.colorScheme.surfaceContainerHighest,
                        codeHeaderBg = MaterialTheme.colorScheme.surfaceContainerHigh,
                        expandedActivityGroupIds = expandedActivityGroupIds,
                        listViewportTopInWindow = listViewportTopInWindow,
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
                            if (!listViewportTopInWindow.isNaN()) {
                                val delta = headerTopY - (listViewportTopInWindow + listTopPaddingPx)
                                if (delta < 0f) scope.launch { listState.animateScrollBy(delta) }
                            }
                        },
                        onEditUserMessage = { msg ->
                            composerState.startEditing(msg)
                            scope.launch {
                                withFrameNanos { }
                                try {
                                    inputFocusRequester.requestFocus()
                                } catch (_: Throwable) {
                                }
                                keyboard?.show()
                            }
                        },
                        onOpenImageViewer = { images, initialIndex ->
                            imageViewerRequest = ImageViewerRequest(
                                items = images.map { att ->
                                    ImageViewerItem(
                                        uri = att.uri,
                                        title = att.displayName,
                                    )
                                },
                                initialIndex = initialIndex,
                            )
                        },
                        onRetryUserMessage = { msg ->
                            composerState.clearEditing()
                            actions.onRetryFromUserMessage(msg.id)
                        },
                        onSwitchBranch = { targetId ->
                            composerState.clearEditing()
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

                    ProvideRhoMarkdownEnvironment(
                        isStreaming = isStreaming,
                        onPreviewHtml = actions.onPreviewHtml,
                        onOpenHtmlCode = actions.onOpenHtmlCode,
                        onOpenCodeViewer = actions.onOpenCodeViewer,
                    ) {
                        ProvideQuoteTextContextMenu(
                            interceptingClipboard = interceptingClipboard,
                        ) {
                            CompositionLocalProvider(
                                LocalTextToolbar provides quoteToolbar,
                                LocalWidgetWebViewPool provides widgetWebViewPool,
                            ) {
                            LazyColumn(
                                state = listState,
                                contentPadding = PaddingValues(
                                    start = 16.dp,
                                    end = 16.dp,
                                    top = 12.dp,
                                    bottom = bottomOverlayHeightDp + 16.dp,
                                ),
                                verticalArrangement = Arrangement.Top,
                                modifier = chatBackground
                                    .graphicsLayer { alpha = listAlpha.value }
                                    .onGloballyPositioned { coords ->
                                        listViewportTopInWindow = coords.positionInWindow().y
                                    },
                            ) {
                                itemsIndexed(
                                    items = chatItems,
                                    key = { _, item -> item.key },
                                    contentType = { _, item -> item.contentType },
                                ) { index, item ->
                                    val isInLastTurn = lastUserItemIndex >= 0 && index >= lastUserItemIndex
                                    val animateLastTurnItem = isInLastTurn && item !is ChatListItem.UserMessage
                                    val topSpacing = when {
                                        index == 0 -> 0.dp
                                        item.isMessageStart -> 18.dp
                                        else -> 8.dp
                                    }
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .then(
                                                if (isInLastTurn) {
                                                    Modifier
                                                        .then(
                                                            if (animateLastTurnItem) {
                                                                Modifier.animateItem(
                                                                    fadeInSpec = null,
                                                                    placementSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                                                                    fadeOutSpec = tween(durationMillis = 150),
                                                                )
                                                            } else {
                                                                Modifier
                                                            }
                                                        )
                                                        .onSizeChanged { size ->
                                                            if (turnItemHeightsPx[item.key] != size.height) {
                                                                turnItemHeightsPx[item.key] = size.height
                                                            }
                                                        }
                                                } else {
                                                    Modifier
                                                }
                                            )
                                            .padding(top = topSpacing),
                                    ) {
                                        ChatListItemContent(item = item, callbacks = itemCallbacks)
                                    }
                                }
                                item(key = "__bottom_spacer__") {
                                    val usableHeightDp = (viewportHeight - 12.dp - bottomOverlayHeightDp - 16.dp)
                                        .coerceAtLeast(0.dp)
                                    val turnOuterHeightPx = lastTurnItemKeys.sumOf { turnItemHeightsPx[it] ?: 0 }
                                    val turnVisibleHeightDp = (with(density) { turnOuterHeightPx.toDp() } - lastUserTopSpacingDp)
                                        .coerceAtLeast(0.dp)
                                    val spacerDp = when {
                                        lastTurnItemKeys.isEmpty() -> 0.dp
                                        turnOuterHeightPx == 0 -> usableHeightDp
                                        keepStreamingSpacerFloor && turnVisibleHeightDp < usableHeightDp -> usableHeightDp
                                        else -> (usableHeightDp - turnVisibleHeightDp).coerceAtLeast(0.dp)
                                    }
                                    Spacer(modifier = Modifier.height(spacerDp))
                                }
                            }
                            }
                        }
                    }
                }

                stickyThinkingHeader?.let { pinned ->
                    if (hasMessages) {
                        StickyThinkingHeaderBar(
                            state = pinned,
                            modifier = Modifier.align(Alignment.TopCenter),
                        )
                    }
                }

                val inputCapabilities = ChatInputCapabilities(
                    selectedPair = selectedPair,
                    supportsVision = selectedPair?.second?.capabilities?.supportsVision == true,
                    supportsReasoning = selectedPair?.second?.capabilities?.let {
                        it.supportsReasoning || it.supportsEffortControl
                    } == true,
                    currentEffort = activeConversation?.reasoningEffort ?: state.draftReasoningEffort,
                    supportsTools = selectedPair?.let { (p, m) -> actions.effectiveSupportsTools(p, m) } == true,
                    activeToolCount = activeToolCount,
                    isStreaming = isStreaming,
                    queuedMessages = state.queuedMessages,
                    applyImePadding = drawerState.isClosed,
                )
                val inputActions = ChatInputActions(
                    onSelectReasoningEffort = actions.onSelectReasoningEffort,
                    onOpenToolsSheet = {
                        focusManager.clearFocus()
                        keyboard?.hide()
                        showToolsSheet = true
                    },
                    onStopStreaming = actions.onStopStreaming,
                    onSendMessage = actions.onSendMessage,
                    onSendQueuedMessagesNow = actions.onSendQueuedMessagesNow,
                    onRemoveQueuedMessage = actions.onRemoveQueuedMessage,
                    onEditAndResendMessage = actions.onEditAndResendMessage,
                    onTakePhoto = {
                        val uri = createTempImageUri(context)
                        pendingCameraUri = uri
                        cameraLauncher.launch(uri)
                    },
                    onPickFromGallery = {
                        photoPickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    onPickFile = { filePickerLauncher.launch(arrayOf("*/*")) },
                    onToggleRecentPhoto = { photo ->
                        val source = photo.uri.toString()
                        if (!composerState.removeRecentPhoto(source)) {
                            scope.launch {
                                importAttachment(photo.uri, recent = true)
                            }
                        }
                    },
                    onInputFocused = {
                        if (currentMessagesEmpty && currentHasProviders) currentOnDismissEmptyState()
                        if (composerState.showAttachmentPanel) composerState.showAttachmentPanel = false
                    },
                    onHideKeyboardAndClearFocus = {
                        keyboard?.hide()
                        focusManager.clearFocus()
                    },
                    onOverlayHeightChanged = { bottomOverlayHeightPx = it },
                )

                ChatComposerOverlaySection(
                    composerState = composerState,
                    capabilities = inputCapabilities,
                    actions = inputActions,
                    inputFocusRequester = inputFocusRequester,
                    inputInteractionSource = inputInteractionSource,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
        }
    }

    if (showModelSheet) {
        ModelSwitchBottomSheet(
            providers = state.providers.filter { it.enabled && it.models.isNotEmpty() },
            selectedPair = selectedPair,
            effectiveSupportsTools = actions.effectiveSupportsTools,
            onDismiss = { showModelSheet = false },
            onSelect = { p, m ->
                actions.onSelectModel(p, m)
                showModelSheet = false
            },
            onOpenProviders = {
                showModelSheet = false
                actions.onOpenProviders()
            },
        )
    }

    if (showToolsSheet) {
        val modelSupportsTools = selectedPair?.let { (p, m) -> actions.effectiveSupportsTools(p, m) } == true
        ToolsQuickSheet(
            state = ToolsSheetState(
                enabledTools = currentEnabledTools,
                configuredProviders = configuredWebProviders,
                activeProvider = activeWebProvider,
                enabledConnectors = currentEnabledConnectors,
                connectorConfigs = state.connectorConfigs,
                supportsTools = modelSupportsTools,
            ),
            actions = ToolsSheetActions(
                onToggleTool = actions.onToggleTool,
                onSelectProvider = actions.onSelectWebProvider,
                onManageProviders = {
                    showToolsSheet = false
                    actions.onOpenWebToolsSettings()
                },
                onToggleConnector = actions.onToggleConnector,
                onManageConnectors = {
                    showToolsSheet = false
                    actions.onOpenConnectorsSettings()
                },
                onManageQuickJs = {
                    showToolsSheet = false
                    actions.onOpenQuickJsSettings()
                },
                onManageCurl = {
                    showToolsSheet = false
                    actions.onOpenCurlSettings()
                },
                onDismiss = { showToolsSheet = false },
            ),
        )
    }

    renameTarget?.let { target ->
        RenameConversationDialog(
            target = target,
            onConfirm = { newTitle ->
                actions.onRenameConversation(target.id, newTitle)
                renameTarget = null
            },
            onDismiss = { renameTarget = null },
        )
    }

    imageViewerRequest?.let { request ->
        ImageViewerDialog(
            request = request,
            onDismiss = { imageViewerRequest = null },
        )
    }

    unsupportedAttachmentDialog?.let { info ->
        AlertDialog(
            onDismissRequest = { unsupportedAttachmentDialog = null },
            title = { Text(info.title) },
            text = { Text(info.message) },
            confirmButton = {
                TextButton(onClick = { unsupportedAttachmentDialog = null }) {
                    Text("知道了")
                }
            },
        )
    }
}
