package app.rho.ui.screens

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import app.rho.ui.audio.AudioMiniBarHost
import app.rho.ui.components.ImageViewerItem
import app.rho.ui.components.ImageViewerRequest
import app.rho.ui.components.widget.WidgetTouchWebView
import app.rho.ui.data.AttachmentImportResult
import app.rho.ui.screens.chat.BottomOverlayMetricsState
import app.rho.ui.screens.chat.ChatActions
import app.rho.ui.screens.chat.ChatComposerHost
import app.rho.ui.screens.chat.ChatComposerState
import app.rho.ui.screens.chat.ChatDrawerActions
import app.rho.ui.screens.chat.ChatDrawerSheetContent
import app.rho.ui.screens.chat.ChatOverlayDialogs
import app.rho.ui.screens.chat.ChatTimelinePane
import app.rho.ui.screens.chat.ChatTopBar
import app.rho.ui.screens.chat.ChatUiState
import app.rho.ui.screens.chat.DrawerConversationItem
import app.rho.ui.screens.chat.computeActiveToolCount
import app.rho.ui.screens.chat.rememberChatPreparation
import kotlinx.coroutines.launch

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
    val preparation = rememberChatPreparation(state, actions)
    val prepared = preparation.content
    val waitingForChat = activeConvId != null && prepared == null
    val hasMessages = prepared?.hasMessages == true

    val composerState = remember { ChatComposerState() }
    val bottomOverlayMetrics = remember { BottomOverlayMetricsState() }
    var showModelSheet by remember { mutableStateOf(false) }
    var showToolsSheet by remember { mutableStateOf(false) }
    var showWorkspaceSheet by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<DrawerConversationItem?>(null) }
    var imageViewerRequest by remember { mutableStateOf<ImageViewerRequest?>(null) }
    var unsupportedAttachmentDialog by remember { mutableStateOf<AttachmentImportResult.Unsupported?>(null) }

    LaunchedEffect(state.statusBanner) {
        if (!state.statusBanner.isNullOrBlank()) {
            snackbarHostState.showSnackbar(state.statusBanner)
            actions.onDismissBanner()
        }
    }

    val imeInsets = WindowInsets.ime
    val isImeVisible by remember(imeInsets, density) {
        derivedStateOf { imeInsets.getBottom(density) > 0 }
    }
    val composerFocused by inputInteractionSource.collectIsFocusedAsState()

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
                conversations = state.drawerConversations,
                activeConversationId = activeConvId,
                isDrawerOpen = drawerState.isOpen || drawerState.targetValue == DrawerValue.Open,
                actions = drawerActions,
            )
        },
    ) {
        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHostState) },
            containerColor = MaterialTheme.colorScheme.surface,
            topBar = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    ChatTopBar(
                        title = activeConversation?.title ?: "新对话",
                        modelLabel = state.selectedPair?.second?.effectiveName ?: "选择模型",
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
                        onNewConversation = actions.onNewConversation,
                    )
                    AudioMiniBarHost(
                        onLocateTrack = actions.onLocateAudioTrack,
                    )
                }
            },
        ) { innerPadding ->
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = innerPadding.calculateTopPadding()),
            ) {
                val viewportHeight = maxHeight

                ChatTimelinePane(
                    state = state,
                    actions = actions,
                    preparation = preparation,
                    viewportHeight = viewportHeight,
                    hasProviders = hasProviders,
                    bottomOverlayMetrics = bottomOverlayMetrics,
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
                )

                ChatComposerHost(
                    state = state,
                    actions = actions,
                    composerState = composerState,
                    inputFocusRequester = inputFocusRequester,
                    inputInteractionSource = inputInteractionSource,
                    hasMessages = hasMessages,
                    waitingForChat = waitingForChat,
                    hasProviders = hasProviders,
                    drawerClosed = drawerState.isClosed,
                    activeToolCount = activeToolCount,
                    onOpenToolsSheet = { showToolsSheet = true },
                    onUnsupportedAttachment = { unsupportedAttachmentDialog = it },
                    onOverlayHeightChanged = { bottomOverlayMetrics.heightPx = it },
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
        }
    }

    ChatOverlayDialogs(
        state = state,
        actions = actions,
        showModelSheet = showModelSheet,
        onDismissModelSheet = { showModelSheet = false },
        showToolsSheet = showToolsSheet,
        onDismissToolsSheet = { showToolsSheet = false },
        showWorkspaceSheet = showWorkspaceSheet,
        onOpenWorkspaceSheet = { showWorkspaceSheet = true },
        onDismissWorkspaceSheet = { showWorkspaceSheet = false },
        onWorkspaceImportError = { unsupportedAttachmentDialog = it },
        currentEnabledTools = currentEnabledTools,
        configuredWebProviders = configuredWebProviders,
        activeWebProvider = activeWebProvider,
        currentEnabledConnectors = currentEnabledConnectors,
        renameTarget = renameTarget,
        onDismissRename = { renameTarget = null },
        imageViewerRequest = imageViewerRequest,
        onDismissImageViewer = { imageViewerRequest = null },
        unsupportedAttachmentDialog = unsupportedAttachmentDialog,
        onDismissUnsupportedAttachment = { unsupportedAttachmentDialog = null },
    )
}
