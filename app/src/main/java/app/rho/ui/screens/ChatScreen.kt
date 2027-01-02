package app.rho.ui.screens

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.layout.onSizeChanged
import app.rho.ui.components.RhoInfoBanner
import app.rho.ui.icons.RhoIcons
import app.rho.ui.motion.RhoReveal
import app.rho.ui.theme.RhoTone
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.rememberDrawerState
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import app.rho.core.model.Conversation
import app.rho.ui.audio.AudioMiniBarHost
import app.rho.ui.components.ImageViewerItem
import app.rho.ui.components.ImageViewerRequest
import app.rho.ui.components.widget.WidgetTouchWebView
import app.rho.core.model.AttachmentImportResult
import app.rho.ui.screens.chat.BottomOverlayMetricsState
import app.rho.ui.screens.chat.ChatActions
import app.rho.ui.screens.chat.ChatComposerHost
import app.rho.ui.screens.chat.ChatComposerHostActions
import app.rho.ui.screens.chat.ChatComposerHostState
import app.rho.ui.screens.chat.ChatComposerState
import app.rho.ui.screens.chat.ChatDrawerActions
import app.rho.ui.screens.chat.ChatDrawerSheetContent
import app.rho.ui.screens.chat.ChatOverlayDialogActions
import app.rho.ui.screens.chat.ChatOverlayDialogState
import app.rho.ui.screens.chat.ChatOverlayDialogs
import app.rho.ui.screens.chat.ChatTimelineCallbacks
import app.rho.ui.screens.chat.ChatTimelineLayoutMetrics
import app.rho.ui.screens.chat.ChatTimelinePane
import app.rho.ui.screens.chat.ChatTopBar
import app.rho.ui.screens.chat.ChatUiState
import app.rho.ui.screens.chat.DrawerConversationItem
import app.rho.ui.screens.chat.PrewarmedChatStore
import app.rho.ui.screens.chat.ViewportHeightState
import app.rho.ui.screens.chat.computeActiveToolCount
import app.rho.ui.screens.chat.rememberChatPreparation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private class DrawerTransitionJobHolder {
    var job: Job? = null
}

@Composable
fun ChatScreen(
    state: ChatUiState,
    actions: ChatActions,
) {
    val scope = rememberCoroutineScope()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val density = LocalDensity.current
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val view = LocalView.current
    val inputFocusRequester = remember { FocusRequester() }
    val inputInteractionSource = remember { MutableInteractionSource() }
    val snackbarHostState = remember { SnackbarHostState() }

    val activeConversation = state.activeConversation
    val activeConvId = activeConversation?.id
    val prewarmedChatStore = remember { PrewarmedChatStore() }
    val drawerJobHolder = remember { DrawerTransitionJobHolder() }
    val preparation = rememberChatPreparation(state, actions, prewarmedChatStore)

    val composerState = remember { ChatComposerState() }
    val bottomOverlayMetrics = remember { BottomOverlayMetricsState() }
    val viewportHeightState = remember { ViewportHeightState() }
    val timelineLayoutMetrics = remember(viewportHeightState, bottomOverlayMetrics) {
        ChatTimelineLayoutMetrics(
            viewportHeightState = viewportHeightState,
            bottomOverlayMetrics = bottomOverlayMetrics,
        )
    }
    var showModelSheet by remember { mutableStateOf(false) }
    var showToolsSheet by remember { mutableStateOf(false) }
    var showWorkspaceSheet by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<DrawerConversationItem?>(null) }
    var imageViewerRequest by remember { mutableStateOf<ImageViewerRequest?>(null) }
    var unsupportedAttachmentDialog by remember { mutableStateOf<AttachmentImportResult.Unsupported?>(null) }

    LaunchedEffect(state.statusBanner) {
        val banner = state.statusBanner
        if (!banner.isNullOrBlank()) {
            val isMissingProvider = banner.contains("请先配置提供商")
            val result = snackbarHostState.showSnackbar(
                message = banner,
                actionLabel = if (isMissingProvider) "去配置" else null,
            )
            actions.onDismissBanner()
            if (isMissingProvider && result == SnackbarResult.ActionPerformed) {
                actions.onOpenProviders()
            }
        }
    }

    val imeInsets = WindowInsets.ime
    val drawerGesturesEnabled by remember(drawerState, imeInsets, density) {
        derivedStateOf { drawerState.isOpen || imeInsets.getBottom(density) == 0 }
    }
    val isDrawerClosed by remember(drawerState) {
        derivedStateOf { drawerState.isClosed }
    }
    val isDrawerOpenState = remember(drawerState) {
        derivedStateOf { drawerState.isOpen || drawerState.targetValue == DrawerValue.Open }
    }
    val composerFocused by inputInteractionSource.collectIsFocusedAsState()
    val latestState by rememberUpdatedState(state)
    val latestActiveConvId by rememberUpdatedState(activeConvId)

    val currentEnabledTools = activeConversation?.enabledTools ?: state.draftEnabledTools
    val currentEnabledConnectors = activeConversation?.enabledConnectors ?: state.draftEnabledConnectors
    val configuredWebProviders = remember(state.webProviders) { state.webProviders.filter { it.isConfigured } }
    val activeWebProvider = remember(configuredWebProviders, state.activeWebProviderId) {
        configuredWebProviders.firstOrNull { it.id == state.activeWebProviderId }
    }
    val activeToolCount = remember(currentEnabledTools, activeWebProvider, currentEnabledConnectors) {
        computeActiveToolCount(currentEnabledTools, activeWebProvider, currentEnabledConnectors)
    }
    val hasProviders = remember(state.providers) {
        state.providers.any { it.enabled && it.models.isNotEmpty() }
    }

    fun openOverlayFromDrawer(openAction: () -> Unit) {
        drawerJobHolder.job?.cancel()
        openAction()
        // Wait until the pushed overlay fully covers Chat, then silently snap the drawer shut
        // so the drawer never fights the incoming page slide animation.
        drawerJobHolder.job = scope.launch {
            val covered = withTimeoutOrNull(420L) {
                snapshotFlow { latestState.isForeground }.first { !it }
            } != null
            if (drawerState.currentValue != DrawerValue.Closed) {
                if (covered) {
                    drawerState.snapTo(DrawerValue.Closed)
                } else {
                    drawerState.close()
                }
            }
        }
    }

    fun openConversationWithPrewarm(targetId: String, commitOpen: () -> Unit) {
        drawerJobHolder.job?.cancel()
        if (targetId == latestActiveConvId) {
            drawerJobHolder.job = scope.launch { drawerState.close() }
            return
        }
        val snapshotState = latestState
        val targetConv = actions.findConversation(targetId)
        val targetStreamId = actions.streamingMessageIdFor(targetId)
        drawerJobHolder.job = scope.launch {
            // Pre-build chat items and warm first-screen Markdown ASTs on a background
            // thread in parallel with the drawer close animation, then swap seamlessly
            // once the drawer has finished closing.
            val prepJob = if (targetConv != null) {
                launch(Dispatchers.Default) {
                    try {
                        prewarmedChatStore.prewarm(
                            conversation = targetConv,
                            streamId = targetStreamId,
                            state = snapshotState,
                            actions = actions,
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        // Fall back to standard ChatPreparation on switch.
                    }
                }
            } else {
                null
            }
            drawerState.close()
            if (prepJob != null) {
                val completed = withTimeoutOrNull(60L) { prepJob.join(); true } == true
                if (!completed) {
                    // Cancel stale prewarm so foreground ChatPreparation doesn't compete on CPU.
                    prepJob.cancel()
                }
            }
            commitOpen()
        }
    }

    val drawerActions = remember(actions, drawerState) {
        ChatDrawerActions(
            onNewConversation = {
                prewarmedChatStore.clear()
                drawerJobHolder.job?.cancel()
                drawerJobHolder.job = scope.launch {
                    drawerState.close()
                    actions.onNewConversation()
                }
            },
            onOpenRhoAgent = {
                openConversationWithPrewarm(Conversation.RHO_AGENT_ID, actions.onOpenRhoAgent)
            },
            onOpenRhoAgentHub = { openOverlayFromDrawer(actions.onOpenRhoAgentHub) },
            onOpenConversation = { id ->
                openConversationWithPrewarm(id) { actions.onOpenConversation(id) }
            },
            onRenameRequest = { renameTarget = it },
            onDeleteConversation = actions.onDeleteConversation,
            onOpenUsageStats = { openOverlayFromDrawer(actions.onOpenUsageStats) },
            onOpenSettings = { openOverlayFromDrawer(actions.onOpenSettings) },
        )
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = drawerGesturesEnabled,
        drawerContent = {
            ChatDrawerSheetContent(
                conversations = state.drawerConversations,
                pinnedAgentState = state.pinnedAgentState,
                activeConversationId = activeConvId,
                isDrawerOpenState = isDrawerOpenState,
                actions = drawerActions,
            )
        },
    ) {
        var compactionBannerDismissedAtCount by remember(activeConvId) { mutableStateOf(-1) }
        val activeNodeCount = activeConversation?.nodes?.size ?: 0
        val showCompactionHint = activeConversation?.isRhoAgent == true &&
            state.suggestCompaction &&
            compactionBannerDismissedAtCount != activeNodeCount
        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHostState) },
            containerColor = MaterialTheme.colorScheme.surface,
            topBar = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    ChatTopBar(
                        title = activeConversation?.title ?: "新对话",
                        modelLabel = state.selectedPair?.second?.effectiveName ?: "选择模型",
                        isRhoAgent = activeConversation?.isRhoAgent == true,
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
                        onOpenWorkspaceSheet = {
                            focusManager.clearFocus()
                            keyboard?.hide()
                            showWorkspaceSheet = true
                        },
                        onOpenRhoAgentHub = {
                            focusManager.clearFocus()
                            keyboard?.hide()
                            actions.onOpenRhoAgentHub()
                        },
                        onNewConversation = actions.onNewConversation,
                    )
                    RhoReveal(
                        visible = showCompactionHint,
                        label = "chat_compaction_hint",
                    ) {
                        RhoInfoBanner(
                            text = if (state.isCompactingAgent) {
                                "正在整理记忆并开启新上下文…"
                            } else {
                                "上下文较长，建议整理记忆并开启新上下文"
                            },
                            tone = RhoTone.INFO,
                            icon = RhoIcons.Agent,
                            actionLabel = if (state.isCompactingAgent) null else "立即整理",
                            onActionClick = if (state.isCompactingAgent) null else actions.onCompactRhoAgent,
                            onDismiss = { compactionBannerDismissedAtCount = activeNodeCount },
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                        )
                    }
                    AudioMiniBarHost(
                        onLocateTrack = actions.onLocateAudioTrack,
                    )
                }
            },
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = innerPadding.calculateTopPadding())
                    .onSizeChanged { viewportHeightState.heightPx = it.height },
            ) {
                ChatTimelinePane(
                    state = state,
                    actions = actions,
                    preparation = preparation,
                    layoutMetrics = timelineLayoutMetrics,
                    hasProviders = hasProviders,
                    callbacks = ChatTimelineCallbacks(
                        onBackgroundTap = {
                            composerState.showAttachmentPanel = false
                            if (composerFocused || view.findFocus() is WidgetTouchWebView) {
                                keyboard?.hide()
                                focusManager.clearFocus()
                            }
                        },
                        onQuoteText = { quoted ->
                            composerState.insertQuote(quoted)
                            scope.launch {
                                withFrameNanos { }
                                try {
                                    inputFocusRequester.requestFocus()
                                } catch (_: Throwable) {
                                }
                                keyboard?.show()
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
                                    ImageViewerItem(uri = att.uri, title = att.displayName)
                                },
                                initialIndex = initialIndex,
                            )
                        },
                        onClearEditing = { composerState.clearEditing() },
                    ),
                )

                val composerHostState = ChatComposerHostState(
                    activeConvId = activeConvId,
                    isRhoAgent = activeConversation?.isRhoAgent == true,
                    currentReasoningEffort = activeConversation?.reasoningEffort ?: state.draftReasoningEffort,
                    selectedPair = state.selectedPair,
                    isStreaming = state.streamingMessageId != null,
                    queuedMessages = state.queuedMessages,
                    pendingQuotedText = state.pendingQuotedText,
                    pendingComposerRestore = state.pendingComposerRestore,
                    hasProviders = hasProviders,
                    drawerClosed = isDrawerClosed,
                    activeToolCount = activeToolCount,
                )
                val isMessagesEmptyProvider = remember(preparation, activeConvId) {
                    {
                        val preparedNow = preparation.content
                        if (activeConvId == null) true else (preparedNow != null && !preparedNow.hasMessages)
                    }
                }
                val composerHostActions = remember(isMessagesEmptyProvider, bottomOverlayMetrics) {
                    ChatComposerHostActions(
                        isMessagesEmptyProvider = isMessagesEmptyProvider,
                        onOpenToolsSheet = { showToolsSheet = true },
                        onUnsupportedAttachment = { unsupportedAttachmentDialog = it },
                        onOverlayHeightChanged = { bottomOverlayMetrics.heightPx = it },
                    )
                }
                ChatComposerHost(
                    hostState = composerHostState,
                    actions = actions,
                    hostActions = composerHostActions,
                    composerState = composerState,
                    inputFocusRequester = inputFocusRequester,
                    inputInteractionSource = inputInteractionSource,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
                ChatUpdatePrompt(
                    pending = state.pendingUpdate,
                    idle = state.isForeground && !isDrawerOpenState.value && !composerFocused &&
                        drawerGesturesEnabled && !composerState.showAttachmentPanel &&
                        state.streamingMessageId == null && !state.isCompactingAgent &&
                        state.statusBanner.isNullOrBlank() && !showModelSheet && !showToolsSheet &&
                        !showWorkspaceSheet && renameTarget == null && imageViewerRequest == null &&
                        unsupportedAttachmentDialog == null,
                    onShown = actions.onUpdatePromptShown,
                    modifier = Modifier.align(Alignment.BottomCenter)
                        .offset { IntOffset(0, -bottomOverlayMetrics.heightPx) },
                )
            }
        }
    }

    val overlayDialogActions = remember {
        ChatOverlayDialogActions(
            onDismissModelSheet = { showModelSheet = false },
            onDismissToolsSheet = { showToolsSheet = false },
            onOpenWorkspaceSheet = { showWorkspaceSheet = true },
            onDismissWorkspaceSheet = { showWorkspaceSheet = false },
            onWorkspaceImportError = { unsupportedAttachmentDialog = it },
            onDismissRename = { renameTarget = null },
            onDismissImageViewer = { imageViewerRequest = null },
            onDismissUnsupportedAttachment = { unsupportedAttachmentDialog = null },
        )
    }
    ChatOverlayDialogs(
        state = ChatOverlayDialogState(
            providers = state.providers,
            selectedPair = state.selectedPair,
            connectorConfigs = state.connectorConfigs,
            isRhoAgent = activeConversation?.isRhoAgent == true,
            activeWorkspaceDir = state.activeWorkspaceDir,
            showModelSheet = showModelSheet,
            showToolsSheet = showToolsSheet,
            showWorkspaceSheet = showWorkspaceSheet,
            currentEnabledTools = currentEnabledTools,
            configuredWebProviders = configuredWebProviders,
            activeWebProvider = activeWebProvider,
            currentEnabledConnectors = currentEnabledConnectors,
            renameTarget = renameTarget,
            imageViewerRequest = imageViewerRequest,
            unsupportedAttachmentDialog = unsupportedAttachmentDialog,
        ),
        actions = actions,
        dialogActions = overlayDialogActions,
    )
}
