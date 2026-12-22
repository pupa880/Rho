package app.rho.ui.screens

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddComment
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import app.rho.core.model.Attachment
import app.rho.core.model.BuiltInToolId
import app.rho.core.model.ChatMessage
import app.rho.core.model.Conversation
import app.rho.core.model.MessageRole
import app.rho.ui.components.ActivityGroupCard
import app.rho.ui.components.ComposerQuote
import app.rho.ui.components.MarkdownProseChunk
import app.rho.ui.components.ProvideRhoMarkdownEnvironment
import app.rho.ui.components.QuoteComposer
import app.rho.ui.components.QuoteInterceptingClipboardManager
import app.rho.ui.components.QuoteTextToolbar
import app.rho.ui.components.StickyThinkingHeader
import app.rho.ui.components.StickyThinkingHeaderBar
import app.rho.ui.components.markdown.CodeBlockCard
import app.rho.ui.components.markdown.LatexBlockCard
import app.rho.ui.components.markdown.SvgCodeBlockCard
import app.rho.ui.components.rememberCodeDownloader
import app.rho.ui.components.toAttachment
import app.rho.ui.screens.chat.AssistantFooterRow
import app.rho.ui.screens.chat.AssistantHeaderRow
import app.rho.ui.screens.chat.ChatActions
import app.rho.ui.screens.chat.ChatDrawerSheetContent
import app.rho.ui.screens.chat.ChatInputOverlay
import app.rho.ui.screens.chat.ChatListItem
import app.rho.ui.screens.chat.ChatUiState
import app.rho.ui.screens.chat.EmptyChatPlaceholder
import app.rho.ui.screens.chat.ModelSwitchBottomSheet
import app.rho.ui.screens.chat.ToolsQuickSheet
import app.rho.ui.screens.chat.UserBubbleItem
import app.rho.ui.screens.chat.buildChatListItems
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File

@Stable
private class ChatComposerState {
    var inputValue by mutableStateOf(TextFieldValue(""))
    var composerQuotes by mutableStateOf<List<ComposerQuote>>(emptyList())
    var editingMessage by mutableStateOf<ChatMessage?>(null)
    var savedDraftBeforeEdit: Triple<TextFieldValue, List<ComposerQuote>, List<Attachment>>? = null
    var showAttachmentPanel by mutableStateOf(false)
    val selectedAttachments = mutableStateListOf<Attachment>()

    val isBlankIdle: Boolean
        get() = editingMessage == null &&
            inputValue.text.isEmpty() &&
            composerQuotes.isEmpty() &&
            selectedAttachments.isEmpty()

    fun addAttachmentIfAbsent(att: Attachment) {
        if (selectedAttachments.none { it.uri == att.uri }) {
            selectedAttachments.add(att)
        }
    }

    fun toggleAttachment(att: Attachment) {
        val existing = selectedAttachments.indexOfFirst { it.uri == att.uri }
        if (existing >= 0) selectedAttachments.removeAt(existing)
        else selectedAttachments.add(att)
    }

    fun insertQuote(quoted: String) {
        val inserted = QuoteComposer.insertQuote(
            currentValue = inputValue,
            currentQuotes = composerQuotes,
            quotedText = quoted,
        )
        inputValue = inserted.value
        composerQuotes = inserted.quotes
    }

    fun startEditing(msg: ChatMessage) {
        if (editingMessage == null) {
            savedDraftBeforeEdit = Triple(
                inputValue,
                composerQuotes,
                selectedAttachments.toList(),
            )
        }
        val restored = QuoteComposer.fromContentBlocks(msg.blocks)
        inputValue = restored.value
        composerQuotes = restored.quotes
        selectedAttachments.clear()
        selectedAttachments.addAll(msg.attachments)
        editingMessage = msg
        showAttachmentPanel = false
    }

    fun clearEditing() {
        editingMessage = null
        savedDraftBeforeEdit = null
    }

    fun cancelEdit() {
        val prev = savedDraftBeforeEdit
        editingMessage = null
        savedDraftBeforeEdit = null
        if (prev != null) {
            inputValue = prev.first
            composerQuotes = prev.second
            selectedAttachments.clear()
            selectedAttachments.addAll(prev.third)
        } else {
            inputValue = TextFieldValue("")
            composerQuotes = emptyList()
            selectedAttachments.clear()
        }
    }

    fun resetDraft() {
        editingMessage = null
        savedDraftBeforeEdit = null
        inputValue = TextFieldValue("")
        composerQuotes = emptyList()
        selectedAttachments.clear()
        showAttachmentPanel = false
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    state: ChatUiState,
    actions: ChatActions,
) {
    val providers = state.providers
    val conversations = state.conversations
    val activeConversation = state.activeConversation
    val draftReasoningEffort = state.draftReasoningEffort
    val draftEnabledTools = state.draftEnabledTools
    val draftEnabledConnectors = state.draftEnabledConnectors
    val connectorConfigs = state.connectorConfigs
    val webProviders = state.webProviders
    val activeWebProviderId = state.activeWebProviderId
    val selectedPair = state.selectedPair
    val streamingMessageId = state.streamingMessageId
    val statusBanner = state.statusBanner
    val scrollToUserMessageId = state.scrollToUserMessageId
    val pendingJumpToLastUserTurn = state.pendingJumpToLastUserTurn
    val pendingQuotedText = state.pendingQuotedText
    val emptyStateDismissed = state.emptyStateDismissed
    val defaultSaveDirUri = state.defaultSaveDirUri
    val defaultSaveDirName = state.defaultSaveDirName
    val savedScrollPosition = state.savedScrollPosition

    val onDismissEmptyState = actions.onDismissEmptyState
    val onSaveScrollPosition = actions.onSaveScrollPosition
    val onAcknowledgeJumpToLastUserTurn = actions.onAcknowledgeJumpToLastUserTurn
    val onAcknowledgePendingQuotedText = actions.onAcknowledgePendingQuotedText
    val lookupCapabilities = actions.lookupCapabilities
    val effectiveSupportsTools = actions.effectiveSupportsTools
    val onAcknowledgeUserScroll = actions.onAcknowledgeUserScroll
    val onDismissBanner = actions.onDismissBanner
    val onSelectModel = actions.onSelectModel
    val onSelectReasoningEffort = actions.onSelectReasoningEffort
    val onToggleTool = actions.onToggleTool
    val onToggleConnector = actions.onToggleConnector
    val onSelectWebProvider = actions.onSelectWebProvider
    val onNewConversation = actions.onNewConversation
    val onOpenConversation = actions.onOpenConversation
    val onRenameConversation = actions.onRenameConversation
    val onDeleteConversation = actions.onDeleteConversation
    val onSendMessage = actions.onSendMessage
    val onEditAndResendMessage = actions.onEditAndResendMessage
    val onRegenerateMessage = actions.onRegenerateMessage
    val onSwitchBranch = actions.onSwitchBranch
    val onStopStreaming = actions.onStopStreaming
    val onOpenSettings = actions.onOpenSettings
    val onOpenProviders = actions.onOpenProviders
    val onOpenWebToolsSettings = actions.onOpenWebToolsSettings
    val onOpenConnectorsSettings = actions.onOpenConnectorsSettings
    val onPreviewHtml = actions.onPreviewHtml
    val onOpenCodeViewer = actions.onOpenCodeViewer
    val onResolveAttachment = actions.onResolveAttachment

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val activeConvId = activeConversation?.id
    val messages = remember(activeConversation) { activeConversation?.activeMessages().orEmpty() }
    val branchInfoMap = remember(activeConversation, messages) {
        activeConversation?.branchInfoMap(messages).orEmpty()
    }
    val lastAssistantIndex = remember(messages) { messages.indexOfLast { it.role == MessageRole.ASSISTANT } }
    val chatItems = remember(messages, providers, branchInfoMap, streamingMessageId, lastAssistantIndex, lookupCapabilities) {
        buildChatListItems(
            messages = messages,
            providers = providers,
            branchInfoMap = branchInfoMap,
            streamingMessageId = streamingMessageId,
            lastAssistantIndex = lastAssistantIndex,
            lookupCapabilities = lookupCapabilities,
        )
    }
    val lastUserItemIndex = remember(chatItems) {
        chatItems.indexOfLast { it is ChatListItem.UserMessage }
    }
    val lastTurnItemKeys = remember(chatItems, lastUserItemIndex) {
        if (lastUserItemIndex >= 0) {
            chatItems.subList(lastUserItemIndex, chatItems.size).map { it.key }.toSet()
        } else {
            emptySet()
        }
    }
    val listState = remember(activeConvId) {
        val initialIndex = when {
            pendingJumpToLastUserTurn && lastUserItemIndex >= 0 -> lastUserItemIndex
            !pendingJumpToLastUserTurn -> savedScrollPosition?.first ?: 0
            else -> 0
        }
        val initialOffset = if (!pendingJumpToLastUserTurn) savedScrollPosition?.second ?: 0 else 0
        LazyListState(
            firstVisibleItemIndex = initialIndex,
            firstVisibleItemScrollOffset = initialOffset,
        )
    }
    val currentListState by rememberUpdatedState(listState)
    val currentOnSaveScroll by rememberUpdatedState(onSaveScrollPosition)
    val snackbarHostState = remember { SnackbarHostState() }
    val keyboard = LocalSoftwareKeyboardController.current
    val inputFocusRequester = remember { FocusRequester() }
    val downloadCode = rememberCodeDownloader(
        defaultSaveDirUri = defaultSaveDirUri,
        defaultSaveDirName = defaultSaveDirName,
    ) { _, message ->
        scope.launch { snackbarHostState.showSnackbar(message) }
    }

    DisposableEffect(activeConvId) {
        onDispose {
            if (activeConvId != null) {
                currentOnSaveScroll(
                    activeConvId,
                    currentListState.firstVisibleItemIndex,
                    currentListState.firstVisibleItemScrollOffset,
                )
            }
        }
    }

    val density = LocalDensity.current
    var bottomOverlayHeightPx by remember { mutableIntStateOf(0) }
    val bottomOverlayHeightDp = with(density) { bottomOverlayHeightPx.toDp() }
    var listViewportTopInWindow by remember { mutableFloatStateOf(Float.NaN) }
    val listTopPaddingPx = with(density) { 12.dp.toPx() }
    var stickyThinkingHeader by remember(activeConvId) { mutableStateOf<StickyThinkingHeader?>(null) }
    var expandedActivityGroupIds by remember(activeConvId) { mutableStateOf(emptySet<String>()) }

    val composerState = remember { ChatComposerState() }

    var showModelSheet by remember { mutableStateOf(false) }
    var showToolsSheet by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<Conversation?>(null) }

    // Clear composer draft & edit state whenever switching to a different conversation (skip initial mount).
    var lastObservedConvId by remember { mutableStateOf(activeConvId) }
    LaunchedEffect(activeConvId) {
        if (activeConvId != lastObservedConvId) {
            val startedFromBlankDraft = lastObservedConvId == null && activeConvId != null && composerState.isBlankIdle
            lastObservedConvId = activeConvId
            if (!startedFromBlankDraft) {
                composerState.resetDraft()
            }
        }
    }

    var pendingFocusAfterQuote by remember { mutableStateOf(false) }

    LaunchedEffect(pendingQuotedText) {
        val quoted = pendingQuotedText ?: return@LaunchedEffect
        composerState.insertQuote(quoted)
        onAcknowledgePendingQuotedText()
        pendingFocusAfterQuote = true
    }

    LaunchedEffect(pendingFocusAfterQuote) {
        if (!pendingFocusAfterQuote) return@LaunchedEffect
        delay(280L)
        withFrameNanos { }
        runCatching { inputFocusRequester.requestFocus() }
        keyboard?.show()
        pendingFocusAfterQuote = false
    }

    var pendingCameraUri by remember { mutableStateOf<Uri?>(null) }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(),
    ) { uris ->
        scope.launch {
            uris.forEach { uri ->
                onResolveAttachment(uri)?.let { composerState.addAttachmentIfAbsent(it) }
            }
        }
    }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                onResolveAttachment(uri)?.let { composerState.addAttachmentIfAbsent(it) }
            }
        }
    }

    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture(),
    ) { success ->
        val uri = pendingCameraUri
        if (success && uri != null) {
            scope.launch {
                onResolveAttachment(uri)?.let { composerState.addAttachmentIfAbsent(it) }
            }
        }
        pendingCameraUri = null
    }

    LaunchedEffect(statusBanner) {
        if (!statusBanner.isNullOrBlank()) {
            snackbarHostState.showSnackbar(statusBanner)
            onDismissBanner()
        }
    }

    val turnItemHeightsPx = remember { mutableStateMapOf<String, Int>() }

    LaunchedEffect(lastTurnItemKeys) {
        turnItemHeightsPx.keys.retainAll(lastTurnItemKeys)
    }

    LaunchedEffect(activeConvId, pendingJumpToLastUserTurn, chatItems.size) {
        if (!pendingJumpToLastUserTurn) return@LaunchedEffect
        if (lastUserItemIndex >= 0) {
            if (listState.firstVisibleItemIndex != lastUserItemIndex || listState.firstVisibleItemScrollOffset != 0) {
                withFrameNanos { }
                listState.scrollToItem(index = lastUserItemIndex, scrollOffset = 0)
            }
            onAcknowledgeJumpToLastUserTurn()
        } else if (messages.isNotEmpty()) {
            onAcknowledgeJumpToLastUserTurn()
        }
    }

    val currentChatItems by rememberUpdatedState(chatItems)
    LaunchedEffect(scrollToUserMessageId) {
        val targetId = scrollToUserMessageId ?: return@LaunchedEffect
        try {
            val idx = snapshotFlow {
                currentChatItems.indexOfFirst { it is ChatListItem.UserMessage && it.messageId == targetId }
            }.first { it >= 0 }
            withFrameNanos { }
            listState.animateScrollToItem(index = idx, scrollOffset = 0)
            if (listState.firstVisibleItemIndex != idx || listState.firstVisibleItemScrollOffset != 0) {
                listState.scrollToItem(index = idx, scrollOffset = 0)
            }
        } finally {
            onAcknowledgeUserScroll(targetId)
        }
    }

    val realClipboard = LocalClipboardManager.current
    val view = LocalView.current
    val currentOnQuoteText by rememberUpdatedState<(String) -> Unit> { quoted ->
        composerState.insertQuote(quoted)
        scope.launch {
            withFrameNanos { }
            runCatching { inputFocusRequester.requestFocus() }
            keyboard?.show()
        }
    }
    val interceptingClipboard = remember(realClipboard) {
        QuoteInterceptingClipboardManager(realClipboard) { quoted ->
            currentOnQuoteText(quoted)
        }
    }
    val quoteToolbar = remember(view, interceptingClipboard) {
        QuoteTextToolbar(view) { onCopyRequested ->
            interceptingClipboard.captureVia(onCopyRequested)
        }
    }
    DisposableEffect(quoteToolbar) {
        onDispose { quoteToolbar.hide() }
    }

    val supportsVision = selectedPair?.second?.capabilities?.supportsVision == true
    val supportsReasoning = selectedPair?.second?.capabilities?.let {
        it.supportsReasoning || it.supportsEffortControl
    } == true
    val supportsTools = selectedPair?.let { (p, m) -> effectiveSupportsTools(p, m) } == true
    val isStreaming = streamingMessageId != null
    val currentEffort = activeConversation?.reasoningEffort ?: draftReasoningEffort
    val currentEnabledTools = activeConversation?.enabledTools ?: draftEnabledTools
    val currentEnabledConnectors = activeConversation?.enabledConnectors ?: draftEnabledConnectors
    val configuredWebProviders = remember(webProviders) { webProviders.filter { it.isConfigured } }
    val activeWebProvider = remember(configuredWebProviders, activeWebProviderId) {
        configuredWebProviders.firstOrNull { it.id == activeWebProviderId }
    }
    val activeToolCount = remember(currentEnabledTools, activeWebProvider, currentEnabledConnectors) {
        val webCount = if (activeWebProvider == null) 0
        else currentEnabledTools.count { tool ->
            when (tool) {
                BuiltInToolId.WEB_SEARCH -> activeWebProvider.supportsSearch
                BuiltInToolId.WEB_FETCH -> activeWebProvider.supportsFetch
            }
        }
        webCount + currentEnabledConnectors.size
    }

    val currentOnDismissEmptyState by rememberUpdatedState(onDismissEmptyState)
    val currentMessagesEmpty by rememberUpdatedState(messages.isEmpty())
    val hasProviders = remember(providers) { providers.any { it.enabled && it.models.isNotEmpty() } }
    val currentHasProviders by rememberUpdatedState(hasProviders)
    val inputInteractionSource = remember { MutableInteractionSource() }
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    LaunchedEffect(inputInteractionSource) {
        inputInteractionSource.interactions.collect { interaction ->
            if (interaction is FocusInteraction.Focus || interaction is PressInteraction.Press) {
                if (currentMessagesEmpty && currentHasProviders) {
                    currentOnDismissEmptyState()
                }
                if (composerState.showAttachmentPanel) {
                    composerState.showAttachmentPanel = false
                }
            }
        }
    }

    val imeInsets = WindowInsets.ime
    val isImeVisible by remember(imeInsets, density) {
        derivedStateOf { imeInsets.getBottom(density) > 0 }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = drawerState.isOpen || !isImeVisible,
        drawerContent = {
            var searchQuery by remember { mutableStateOf("") }
            ChatDrawerSheetContent(
                conversations = conversations,
                activeConversationId = activeConvId,
                searchQuery = searchQuery,
                onSearchQueryChange = { searchQuery = it },
                onNewConversation = {
                    onNewConversation()
                    scope.launch { drawerState.close() }
                },
                onOpenConversation = { id ->
                    onOpenConversation(id)
                    scope.launch { drawerState.close() }
                },
                onRenameRequest = { renameTarget = it },
                onDeleteConversation = onDeleteConversation,
                onOpenSettings = {
                    scope.launch { drawerState.close() }
                    onOpenSettings()
                },
            )
        },
    ) {
        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHostState) },
            containerColor = MaterialTheme.colorScheme.surface,
            topBar = {
                TopAppBar(
                    navigationIcon = {
                        IconButton(
                            onClick = {
                                keyboard?.hide()
                                scope.launch { drawerState.open() }
                            },
                        ) {
                            Icon(Icons.Outlined.Menu, contentDescription = "菜单")
                        }
                    },
                    title = {
                        Column(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { showModelSheet = true }
                                .padding(vertical = 2.dp),
                        ) {
                            Text(
                                text = activeConversation?.title ?: "新对话",
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = selectedPair?.second?.effectiveName ?: "选择模型",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Icon(
                                    imageVector = Icons.Outlined.KeyboardArrowDown,
                                    contentDescription = "切换模型",
                                    modifier = Modifier.size(14.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    },
                    actions = {
                        IconButton(onClick = onNewConversation) {
                            Icon(Icons.Outlined.AddComment, contentDescription = "新建会话")
                        }
                    },
                )
            },
        ) { innerPadding ->
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = innerPadding.calculateTopPadding()),
            ) {
                val viewportHeight = maxHeight
                if (messages.isEmpty()) {
                    AnimatedVisibility(
                        visible = !emptyStateDismissed || !hasProviders,
                        enter = fadeIn(tween(150)),
                        exit = fadeOut(tween(150)),
                    ) {
                        EmptyChatPlaceholder(
                            hasProviders = hasProviders,
                            onOpenProviders = onOpenProviders,
                            modifier = Modifier.padding(bottom = bottomOverlayHeightDp),
                        )
                    }
                } else {
                    val codeBg = MaterialTheme.colorScheme.surfaceContainerHighest
                    val codeHeaderBg = MaterialTheme.colorScheme.surfaceContainerHigh
                    ProvideRhoMarkdownEnvironment(
                        isStreaming = isStreaming,
                        onPreviewHtml = onPreviewHtml,
                        onOpenCodeViewer = onOpenCodeViewer,
                        onDownloadCode = downloadCode,
                    ) {
                        CompositionLocalProvider(
                            LocalClipboardManager provides interceptingClipboard,
                            LocalTextToolbar provides quoteToolbar,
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
                                modifier = Modifier
                                    .fillMaxSize()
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
                            val topSpacing = when {
                                index == 0 -> 0.dp
                                item.isMessageStart -> 18.dp
                                else -> 8.dp
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = topSpacing)
                                    .then(
                                        if (isInLastTurn) {
                                            Modifier.onSizeChanged { size ->
                                                if (turnItemHeightsPx[item.key] != size.height) {
                                                    turnItemHeightsPx[item.key] = size.height
                                                }
                                            }
                                        } else {
                                            Modifier
                                        }
                                    ),
                            ) {
                                when (item) {
                                    is ChatListItem.UserMessage -> UserBubbleItem(
                                        message = item.message,
                                        branchInfo = item.branchInfo,
                                        branchSwitchEnabled = !isStreaming,
                                        onSwitchBranch = { targetId ->
                                            composerState.clearEditing()
                                            onSwitchBranch(targetId)
                                        },
                                        onClick = {
                                            composerState.startEditing(item.message)
                                            scope.launch {
                                                withFrameNanos { }
                                                runCatching { inputFocusRequester.requestFocus() }
                                                keyboard?.show()
                                            }
                                        },
                                    )

                                    is ChatListItem.AssistantHeader -> AssistantHeaderRow(
                                        modelId = item.modelId,
                                        providerName = item.providerName,
                                    )

                                    is ChatListItem.AssistantActivity -> ActivityGroupCard(
                                        group = item.group,
                                        expanded = item.group.id in expandedActivityGroupIds,
                                        onExpandedChange = { nextExpanded ->
                                            expandedActivityGroupIds = if (nextExpanded) {
                                                expandedActivityGroupIds + item.group.id
                                            } else {
                                                expandedActivityGroupIds - item.group.id
                                            }
                                        },
                                        isInterrupted = item.isInterrupted,
                                        stickyThresholdInWindowY = listViewportTopInWindow,
                                        onStickyHeaderChange = { groupId, state ->
                                            if (state != null) {
                                                stickyThinkingHeader = state
                                            } else if (stickyThinkingHeader?.groupId == groupId) {
                                                stickyThinkingHeader = null
                                            }
                                        },
                                        onCollapseScrollToHeader = { headerTopY ->
                                            quoteToolbar.hide()
                                            if (!listViewportTopInWindow.isNaN()) {
                                                val targetTopY = listViewportTopInWindow + listTopPaddingPx
                                                val delta = headerTopY - targetTopY
                                                if (delta < 0f) {
                                                    scope.launch {
                                                        listState.animateScrollBy(delta)
                                                    }
                                                }
                                            }
                                        },
                                    )

                                    is ChatListItem.AssistantProse -> SelectionContainer {
                                        MarkdownProseChunk(
                                            markdown = item.markdown,
                                            isStreaming = item.isStreaming,
                                        )
                                    }

                                    is ChatListItem.AssistantLatex -> LatexBlockCard(
                                        code = item.code,
                                        languageLabel = item.languageLabel,
                                        isStreaming = item.isStreaming,
                                        headerColor = codeHeaderBg,
                                        bodyColor = codeBg,
                                        onOpenCodeViewer = onOpenCodeViewer,
                                        onDownloadCode = downloadCode,
                                    )

                                    is ChatListItem.AssistantSvg -> SvgCodeBlockCard(
                                        code = item.code,
                                        isStreaming = item.isStreaming,
                                        headerColor = codeHeaderBg,
                                        bodyColor = codeBg,
                                        onOpenCodeViewer = onOpenCodeViewer,
                                        onDownloadCode = downloadCode,
                                    )

                                    is ChatListItem.AssistantCode -> CodeBlockCard(
                                        language = item.language,
                                        code = item.code,
                                        isStreaming = item.isStreaming,
                                        headerColor = codeHeaderBg,
                                        bodyColor = codeBg,
                                        onPreviewHtml = onPreviewHtml,
                                        onOpenCodeViewer = onOpenCodeViewer,
                                        onDownloadCode = downloadCode,
                                    )

                                    is ChatListItem.AssistantStatus -> Text(
                                        text = item.text,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )

                                    is ChatListItem.AssistantError -> Surface(
                                        color = MaterialTheme.colorScheme.errorContainer,
                                        shape = RoundedCornerShape(10.dp),
                                    ) {
                                        Text(
                                            text = item.errorMessage,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onErrorContainer,
                                            modifier = Modifier.padding(10.dp),
                                        )
                                    }

                                    is ChatListItem.AssistantFooter -> AssistantFooterRow(
                                        message = item.message,
                                        isLastAssistant = item.isLastAssistant,
                                        contextWindow = item.contextWindow,
                                        branchInfo = item.branchInfo,
                                        branchSwitchEnabled = !isStreaming,
                                        onSwitchBranch = { targetId ->
                                            composerState.clearEditing()
                                            onSwitchBranch(targetId)
                                        },
                                        onRegenerate = { onRegenerateMessage(item.message.id) },
                                    )
                                }
                            }
                        }
                        item(key = "__bottom_spacer__") {
                            val usableHeightDp = (viewportHeight - 12.dp - bottomOverlayHeightDp - 16.dp).coerceAtLeast(0.dp)
                            val turnHeightPx = lastTurnItemKeys.sumOf { turnItemHeightsPx[it] ?: 0 }
                            val turnHeightDp = with(density) { turnHeightPx.toDp() }
                            val spacerDp = if (lastTurnItemKeys.isEmpty()) {
                                0.dp
                            } else if (turnHeightPx == 0) {
                                usableHeightDp
                            } else {
                                (usableHeightDp - turnHeightDp).coerceAtLeast(0.dp)
                            }
                                Spacer(modifier = Modifier.height(spacerDp))
                            }
                        }
                    }
                    }
                }

                stickyThinkingHeader?.let { pinned ->
                    if (messages.isNotEmpty()) {
                        StickyThinkingHeaderBar(
                            state = pinned,
                            modifier = Modifier.align(Alignment.TopCenter),
                        )
                    }
                }

                ChatComposerOverlaySection(
                    composerState = composerState,
                    selectedPair = selectedPair,
                    supportsVision = supportsVision,
                    supportsReasoning = supportsReasoning,
                    currentEffort = currentEffort,
                    onSelectReasoningEffort = onSelectReasoningEffort,
                    supportsTools = supportsTools,
                    activeToolCount = activeToolCount,
                    onOpenToolsSheet = {
                        keyboard?.hide()
                        showToolsSheet = true
                    },
                    isStreaming = isStreaming,
                    onStopStreaming = onStopStreaming,
                    onSendMessage = onSendMessage,
                    onEditAndResendMessage = onEditAndResendMessage,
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
                    inputFocusRequester = inputFocusRequester,
                    inputInteractionSource = inputInteractionSource,
                    onInputFocused = {
                        if (currentMessagesEmpty && currentHasProviders) {
                            currentOnDismissEmptyState()
                        }
                        if (composerState.showAttachmentPanel) {
                            composerState.showAttachmentPanel = false
                        }
                    },
                    onHideKeyboardAndClearFocus = {
                        keyboard?.hide()
                        focusManager.clearFocus()
                    },
                    onHideKeyboard = { keyboard?.hide() },
                    onOverlayHeightChanged = { bottomOverlayHeightPx = it },
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
        }
    }

    if (showModelSheet) {
        ModelSwitchBottomSheet(
            providers = providers.filter { it.enabled && it.models.isNotEmpty() },
            selectedPair = selectedPair,
            effectiveSupportsTools = effectiveSupportsTools,
            onDismiss = { showModelSheet = false },
            onSelect = { p, m ->
                onSelectModel(p, m)
                showModelSheet = false
            },
            onOpenProviders = {
                showModelSheet = false
                onOpenProviders()
            },
        )
    }

    if (showToolsSheet) {
        ToolsQuickSheet(
            enabledTools = currentEnabledTools,
            configuredProviders = configuredWebProviders,
            activeProvider = activeWebProvider,
            enabledConnectors = currentEnabledConnectors,
            connectorConfigs = connectorConfigs,
            onToggleTool = onToggleTool,
            onSelectProvider = onSelectWebProvider,
            onManageProviders = {
                showToolsSheet = false
                onOpenWebToolsSettings()
            },
            onToggleConnector = onToggleConnector,
            onManageConnectors = {
                showToolsSheet = false
                onOpenConnectorsSettings()
            },
            onDismiss = { showToolsSheet = false },
        )
    }

    renameTarget?.let { target ->
        var text by remember(target.id) { mutableStateOf(target.title) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("重命名会话") },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onRenameConversation(target.id, text)
                        renameTarget = null
                    },
                    enabled = text.isNotBlank(),
                ) { Text("确定") }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text("取消") }
            },
        )
    }
}

private fun createTempImageUri(context: Context): Uri {
    val dir = File(context.cacheDir, "camera").apply { mkdirs() }
    val file = File(dir, "rho_${System.currentTimeMillis()}.jpg")
    return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
}

/**
 * Isolates composer state reads (`inputValue`, quotes, attachments, edit target) inside its own
 * recomposition scope so typing or IME composition never recomposes `ChatScreen`, `LazyColumn`, or `ChatDrawer`.
 */
@Composable
private fun ChatComposerOverlaySection(
    composerState: ChatComposerState,
    selectedPair: Pair<app.rho.core.model.ProviderConfig, app.rho.core.model.ModelConfig>?,
    supportsVision: Boolean,
    supportsReasoning: Boolean,
    currentEffort: app.rho.core.model.ReasoningEffort,
    onSelectReasoningEffort: (app.rho.core.model.ReasoningEffort) -> Unit,
    supportsTools: Boolean,
    activeToolCount: Int,
    onOpenToolsSheet: () -> Unit,
    isStreaming: Boolean,
    onStopStreaming: () -> Unit,
    onSendMessage: (List<app.rho.core.model.ContentBlock>, List<Attachment>) -> Unit,
    onEditAndResendMessage: (String, List<app.rho.core.model.ContentBlock>, List<Attachment>) -> Unit,
    onTakePhoto: () -> Unit,
    onPickFromGallery: () -> Unit,
    onPickFile: () -> Unit,
    inputFocusRequester: FocusRequester,
    inputInteractionSource: MutableInteractionSource,
    onInputFocused: () -> Unit,
    onHideKeyboardAndClearFocus: () -> Unit,
    onHideKeyboard: () -> Unit,
    onOverlayHeightChanged: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    ChatInputOverlay(
        selectedPair = selectedPair,
        inputValue = composerState.inputValue,
        onInputValueChange = { incoming ->
            val reconciled = QuoteComposer.applyChange(
                oldValue = composerState.inputValue,
                newValue = incoming,
                oldQuotes = composerState.composerQuotes,
            )
            composerState.inputValue = reconciled.value
            composerState.composerQuotes = reconciled.quotes
        },
        composerQuotes = composerState.composerQuotes,
        editingMessage = composerState.editingMessage,
        onCancelEdit = composerState::cancelEdit,
        selectedAttachments = composerState.selectedAttachments,
        onRemoveAttachment = { id -> composerState.selectedAttachments.removeAll { it.id == id } },
        showAttachmentPanel = composerState.showAttachmentPanel,
        onToggleAttachmentPanel = {
            val next = !composerState.showAttachmentPanel
            if (next) {
                onHideKeyboardAndClearFocus()
            }
            composerState.showAttachmentPanel = next
        },
        supportsVision = supportsVision,
        supportsReasoning = supportsReasoning,
        currentEffort = currentEffort,
        onSelectReasoningEffort = onSelectReasoningEffort,
        supportsTools = supportsTools,
        activeToolCount = activeToolCount,
        onOpenToolsSheet = onOpenToolsSheet,
        isStreaming = isStreaming,
        onSendOrStop = {
            if (isStreaming && composerState.editingMessage == null) {
                onStopStreaming()
            } else {
                val blocks = QuoteComposer.toContentBlocks(
                    composerState.inputValue.text,
                    composerState.composerQuotes,
                )
                val atts = composerState.selectedAttachments.toList()
                val editTarget = composerState.editingMessage
                composerState.resetDraft()
                onHideKeyboard()
                if (editTarget != null) {
                    onEditAndResendMessage(editTarget.id, blocks, atts)
                } else {
                    onSendMessage(blocks, atts)
                }
            }
        },
        onToggleRecentPhoto = { photo ->
            composerState.toggleAttachment(photo.toAttachment())
        },
        onTakePhoto = onTakePhoto,
        onPickFromGallery = onPickFromGallery,
        onPickFile = onPickFile,
        inputFocusRequester = inputFocusRequester,
        inputInteractionSource = inputInteractionSource,
        onInputFocused = onInputFocused,
        onOverlayHeightChanged = onOverlayHeightChanged,
        modifier = modifier,
    )
}
