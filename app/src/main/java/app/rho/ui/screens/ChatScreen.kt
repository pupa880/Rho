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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import app.rho.core.model.Attachment
import app.rho.core.model.BuiltInToolId
import app.rho.core.model.ChatMessage
import app.rho.core.model.ContentBlock
import app.rho.core.model.Conversation
import app.rho.core.model.MessageRole
import app.rho.core.model.ModelCapabilities
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProviderConfig
import app.rho.core.model.ReasoningEffort
import app.rho.core.model.WebProviderConfig
import app.rho.ui.components.ComposerQuote
import app.rho.ui.components.QuoteComposer
import app.rho.ui.components.StickyThinkingHeader
import app.rho.ui.components.StickyThinkingHeaderBar
import app.rho.ui.components.rememberCodeDownloader
import app.rho.ui.components.toAttachment
import app.rho.ui.screens.chat.AssistantReplyItem
import app.rho.ui.screens.chat.ChatDrawerSheetContent
import app.rho.ui.screens.chat.ChatInputOverlay
import app.rho.ui.screens.chat.EmptyChatPlaceholder
import app.rho.ui.screens.chat.ModelSwitchBottomSheet
import app.rho.ui.screens.chat.ToolsQuickSheet
import app.rho.ui.screens.chat.UserBubbleItem
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    providers: List<ProviderConfig>,
    conversations: List<Conversation>,
    activeConversation: Conversation?,
    draftReasoningEffort: ReasoningEffort,
    draftEnabledTools: Set<BuiltInToolId> = emptySet(),
    draftEnabledConnectors: Set<app.rho.core.model.ConnectorId> = emptySet(),
    connectorConfigs: Map<app.rho.core.model.ConnectorId, app.rho.core.model.ConnectorConfig> = emptyMap(),
    webProviders: List<WebProviderConfig> = emptyList(),
    activeWebProviderId: String? = null,
    selectedPair: Pair<ProviderConfig, ModelConfig>?,
    streamingMessageId: String?,
    statusBanner: String?,
    scrollToUserMessageId: String?,
    pendingJumpToLastUserTurn: Boolean = false,
    pendingQuotedText: String? = null,
    emptyStateDismissed: Boolean = false,
    onDismissEmptyState: () -> Unit = {},
    defaultSaveDirUri: String? = null,
    defaultSaveDirName: String? = null,
    savedScrollPosition: Pair<Int, Int>? = null,
    onSaveScrollPosition: (conversationId: String, firstVisibleItemIndex: Int, firstVisibleItemScrollOffset: Int) -> Unit = { _, _, _ -> },
    onAcknowledgeJumpToLastUserTurn: () -> Unit = {},
    onAcknowledgePendingQuotedText: () -> Unit = {},
    lookupCapabilities: (String) -> ModelCapabilities? = { null },
    effectiveSupportsTools: (ProviderConfig, ModelConfig) -> Boolean = { _, m -> m.capabilities.effectiveSupportsTools },
    onAcknowledgeUserScroll: (String) -> Unit,
    onDismissBanner: () -> Unit,
    onSelectModel: (ProviderConfig, ModelConfig) -> Unit,
    onSelectReasoningEffort: (ReasoningEffort) -> Unit,
    onToggleTool: (BuiltInToolId) -> Unit = {},
    onToggleConnector: (app.rho.core.model.ConnectorId) -> Unit = {},
    onSelectWebProvider: (String?) -> Unit = {},
    onNewConversation: () -> Unit,
    onOpenConversation: (String) -> Unit,
    onRenameConversation: (String, String) -> Unit,
    onDeleteConversation: (String) -> Unit,
    onSendMessage: (List<ContentBlock>, List<Attachment>) -> Unit,
    onEditAndResendMessage: (String, List<ContentBlock>, List<Attachment>) -> Unit,
    onRegenerateMessage: (String) -> Unit,
    onSwitchBranch: (String) -> Unit = {},
    onStopStreaming: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenProviders: () -> Unit,
    onOpenWebToolsSettings: () -> Unit = {},
    onOpenConnectorsSettings: () -> Unit = {},
    onPreviewHtml: (html: String, title: String) -> Unit,
    onOpenCodeViewer: ((code: String, language: String) -> Unit)? = null,
    onResolveAttachment: suspend (Uri) -> Attachment?,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val activeConvId = activeConversation?.id
    val listState = remember(activeConvId) {
        LazyListState(
            firstVisibleItemIndex = if (!pendingJumpToLastUserTurn) savedScrollPosition?.first ?: 0 else 0,
            firstVisibleItemScrollOffset = if (!pendingJumpToLastUserTurn) savedScrollPosition?.second ?: 0 else 0,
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

    var inputValue by remember { mutableStateOf(TextFieldValue("")) }
    var composerQuotes by remember { mutableStateOf<List<ComposerQuote>>(emptyList()) }
    var editingMessage by remember { mutableStateOf<ChatMessage?>(null) }
    var savedDraftBeforeEdit by remember {
        mutableStateOf<Triple<TextFieldValue, List<ComposerQuote>, List<Attachment>>?>(null)
    }

    var showAttachmentPanel by remember { mutableStateOf(false) }
    var showModelSheet by remember { mutableStateOf(false) }
    var showToolsSheet by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var renameTarget by remember { mutableStateOf<Conversation?>(null) }
    val selectedAttachments = remember { mutableStateListOf<Attachment>() }

    // Clear composer draft & edit state whenever switching to a different conversation (skip initial mount).
    var lastObservedConvId by remember { mutableStateOf(activeConvId) }
    LaunchedEffect(activeConvId) {
        if (activeConvId != lastObservedConvId) {
            val startedFromBlankDraft = lastObservedConvId == null && activeConvId != null &&
                editingMessage == null && inputValue.text.isEmpty() && composerQuotes.isEmpty() && selectedAttachments.isEmpty()
            lastObservedConvId = activeConvId
            if (!startedFromBlankDraft) {
                editingMessage = null
                savedDraftBeforeEdit = null
                inputValue = TextFieldValue("")
                composerQuotes = emptyList()
                selectedAttachments.clear()
                showAttachmentPanel = false
            }
        }
    }

    var pendingFocusAfterQuote by remember { mutableStateOf(false) }

    LaunchedEffect(pendingQuotedText) {
        val quoted = pendingQuotedText ?: return@LaunchedEffect
        val inserted = QuoteComposer.insertQuote(
            currentValue = inputValue,
            currentQuotes = composerQuotes,
            quotedText = quoted,
        )
        inputValue = inserted.value
        composerQuotes = inserted.quotes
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
                onResolveAttachment(uri)?.let { att ->
                    if (selectedAttachments.none { it.uri == att.uri }) selectedAttachments.add(att)
                }
            }
        }
    }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                onResolveAttachment(uri)?.let { att ->
                    if (selectedAttachments.none { it.uri == att.uri }) selectedAttachments.add(att)
                }
            }
        }
    }

    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture(),
    ) { success ->
        val uri = pendingCameraUri
        if (success && uri != null) {
            scope.launch {
                onResolveAttachment(uri)?.let { att ->
                    if (selectedAttachments.none { it.uri == att.uri }) selectedAttachments.add(att)
                }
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

    val messages = remember(activeConversation) { activeConversation?.activeMessages().orEmpty() }
    val branchInfoMap = remember(activeConversation, messages) {
        activeConversation?.branchInfoMap(messages).orEmpty()
    }
    val lastUserIndex = remember(messages) { messages.indexOfLast { it.role == MessageRole.USER } }
    val lastAssistantIndex = remember(messages) { messages.indexOfLast { it.role == MessageRole.ASSISTANT } }
    val lastUserMsgId = if (lastUserIndex >= 0) messages[lastUserIndex].id else null
    val turnItemHeightsPx = remember { mutableStateMapOf<String, Int>() }

    LaunchedEffect(lastUserMsgId) {
        val validIds = if (lastUserIndex >= 0) messages.subList(lastUserIndex, messages.size).map { it.id }.toSet() else emptySet()
        turnItemHeightsPx.keys.retainAll(validIds)
    }

    LaunchedEffect(activeConvId, pendingJumpToLastUserTurn, messages.size) {
        if (!pendingJumpToLastUserTurn) return@LaunchedEffect
        if (lastUserIndex >= 0) {
            withFrameNanos { }
            listState.scrollToItem(index = lastUserIndex, scrollOffset = 0)
            onAcknowledgeJumpToLastUserTurn()
        } else if (messages.isNotEmpty()) {
            onAcknowledgeJumpToLastUserTurn()
        }
    }

    val currentMessages by rememberUpdatedState(messages)
    LaunchedEffect(scrollToUserMessageId) {
        val targetId = scrollToUserMessageId ?: return@LaunchedEffect
        try {
            val idx = snapshotFlow { currentMessages.indexOfFirst { it.id == targetId } }
                .first { it >= 0 }
            withFrameNanos { }
            listState.animateScrollToItem(index = idx, scrollOffset = 0)
            if (listState.firstVisibleItemIndex != idx || listState.firstVisibleItemScrollOffset != 0) {
                listState.scrollToItem(index = idx, scrollOffset = 0)
            }
        } finally {
            onAcknowledgeUserScroll(targetId)
        }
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
    val currentShowAttachmentPanel by rememberUpdatedState(showAttachmentPanel)
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    LaunchedEffect(inputInteractionSource) {
        inputInteractionSource.interactions.collect { interaction ->
            if (interaction is FocusInteraction.Focus || interaction is PressInteraction.Press) {
                if (currentMessagesEmpty && currentHasProviders) {
                    currentOnDismissEmptyState()
                }
                if (currentShowAttachmentPanel) {
                    showAttachmentPanel = false
                }
            }
        }
    }

    val isImeVisible = WindowInsets.ime.getBottom(density) > 0

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = drawerState.isOpen || !isImeVisible,
        drawerContent = {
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
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(
                            start = 16.dp,
                            end = 16.dp,
                            top = 12.dp,
                            bottom = bottomOverlayHeightDp + 16.dp,
                        ),
                        verticalArrangement = Arrangement.spacedBy(18.dp),
                        modifier = Modifier
                            .fillMaxSize()
                            .onGloballyPositioned { coords ->
                                listViewportTopInWindow = coords.positionInWindow().y
                            },
                    ) {
                        itemsIndexed(messages, key = { _, msg -> msg.id }) { index, msg ->
                            val isInLastTurn = lastUserIndex >= 0 && index >= lastUserIndex
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(
                                        if (isInLastTurn) {
                                            Modifier.onSizeChanged { size ->
                                                if (turnItemHeightsPx[msg.id] != size.height) {
                                                    turnItemHeightsPx[msg.id] = size.height
                                                }
                                            }
                                        } else {
                                            Modifier
                                        }
                                    ),
                            ) {
                                when (msg.role) {
                                    MessageRole.USER -> UserBubbleItem(
                                        message = msg,
                                        branchInfo = branchInfoMap[msg.id],
                                        branchSwitchEnabled = !isStreaming,
                                        onSwitchBranch = { targetId ->
                                            editingMessage = null
                                            savedDraftBeforeEdit = null
                                            onSwitchBranch(targetId)
                                        },
                                        onClick = {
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
                                            scope.launch {
                                                withFrameNanos { }
                                                runCatching { inputFocusRequester.requestFocus() }
                                                keyboard?.show()
                                            }
                                        },
                                    )
                                    MessageRole.ASSISTANT -> {
                                        val matchedProvider = providers.firstOrNull { it.id == msg.providerId }
                                        val matchedModel = matchedProvider?.models?.firstOrNull { it.id == msg.modelId }
                                        val contextWindow = matchedModel?.capabilities?.contextWindow
                                            ?: msg.modelId?.let { lookupCapabilities(it)?.contextWindow }
                                        AssistantReplyItem(
                                            message = msg,
                                            providerName = matchedProvider?.name,
                                            isStreaming = msg.id == streamingMessageId,
                                            isLastAssistant = index == lastAssistantIndex,
                                            contextWindow = contextWindow,
                                            branchInfo = branchInfoMap[msg.id],
                                            branchSwitchEnabled = !isStreaming,
                                            onSwitchBranch = { targetId ->
                                                editingMessage = null
                                                savedDraftBeforeEdit = null
                                                onSwitchBranch(targetId)
                                            },
                                            onQuoteText = { quoted ->
                                                val inserted = QuoteComposer.insertQuote(
                                                    currentValue = inputValue,
                                                    currentQuotes = composerQuotes,
                                                    quotedText = quoted,
                                                )
                                                inputValue = inserted.value
                                                composerQuotes = inserted.quotes
                                                scope.launch {
                                                    withFrameNanos { }
                                                    runCatching { inputFocusRequester.requestFocus() }
                                                    keyboard?.show()
                                                }
                                            },
                                            onRegenerate = { onRegenerateMessage(msg.id) },
                                            expandedActivityGroupIds = expandedActivityGroupIds,
                                            onActivityGroupExpandedChange = { groupId, nextExpanded ->
                                                expandedActivityGroupIds = if (nextExpanded) {
                                                    expandedActivityGroupIds + groupId
                                                } else {
                                                    expandedActivityGroupIds - groupId
                                                }
                                            },
                                            stickyThresholdInWindowY = listViewportTopInWindow,
                                            onStickyHeaderChange = { groupId, state ->
                                                if (state != null) {
                                                    stickyThinkingHeader = state
                                                } else if (stickyThinkingHeader?.groupId == groupId) {
                                                    stickyThinkingHeader = null
                                                }
                                            },
                                            onCollapseScrollToHeader = { headerTopY ->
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
                                            onPreviewHtml = onPreviewHtml,
                                            onOpenCodeViewer = onOpenCodeViewer,
                                            onDownloadCode = downloadCode,
                                        )
                                    }
                                    MessageRole.SYSTEM -> Unit
                                }
                            }
                        }
                        item(key = "__bottom_spacer__") {
                            val itemGapDp = 18.dp
                            val usableHeightDp = (viewportHeight - 12.dp - bottomOverlayHeightDp - 16.dp).coerceAtLeast(0.dp)
                            val turnIds = if (lastUserIndex >= 0) {
                                messages.subList(lastUserIndex, messages.size).map { it.id }
                            } else {
                                emptyList()
                            }
                            val turnHeightPx = turnIds.sumOf { turnItemHeightsPx[it] ?: 0 }
                            val turnHeightDp = with(density) { turnHeightPx.toDp() } +
                                itemGapDp * (turnIds.size - 1).coerceAtLeast(0)
                            val spacerDp = if (turnIds.isEmpty()) {
                                0.dp
                            } else if (turnHeightPx == 0) {
                                usableHeightDp
                            } else {
                                (usableHeightDp - turnHeightDp - itemGapDp).coerceAtLeast(0.dp)
                            }
                            Spacer(modifier = Modifier.height(spacerDp))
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

                ChatInputOverlay(
                    selectedPair = selectedPair,
                    inputValue = inputValue,
                    onInputValueChange = { incoming ->
                        val reconciled = QuoteComposer.applyChange(
                            oldValue = inputValue,
                            newValue = incoming,
                            oldQuotes = composerQuotes,
                        )
                        inputValue = reconciled.value
                        composerQuotes = reconciled.quotes
                    },
                    composerQuotes = composerQuotes,
                    editingMessage = editingMessage,
                    onCancelEdit = {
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
                    },
                    selectedAttachments = selectedAttachments,
                    onRemoveAttachment = { id -> selectedAttachments.removeAll { it.id == id } },
                    showAttachmentPanel = showAttachmentPanel,
                    onToggleAttachmentPanel = {
                        val next = !showAttachmentPanel
                        if (next) {
                            keyboard?.hide()
                            focusManager.clearFocus()
                        }
                        showAttachmentPanel = next
                    },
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
                    onSendOrStop = {
                        if (isStreaming && editingMessage == null) {
                            onStopStreaming()
                        } else {
                            val blocks = QuoteComposer.toContentBlocks(inputValue.text, composerQuotes)
                            val atts = selectedAttachments.toList()
                            val editTarget = editingMessage
                            inputValue = TextFieldValue("")
                            composerQuotes = emptyList()
                            selectedAttachments.clear()
                            editingMessage = null
                            savedDraftBeforeEdit = null
                            showAttachmentPanel = false
                            keyboard?.hide()
                            if (editTarget != null) {
                                onEditAndResendMessage(editTarget.id, blocks, atts)
                            } else {
                                onSendMessage(blocks, atts)
                            }
                        }
                    },
                    onToggleRecentPhoto = { photo ->
                        val uriStr = photo.uri.toString()
                        val existing = selectedAttachments.indexOfFirst { it.uri == uriStr }
                        if (existing >= 0) selectedAttachments.removeAt(existing)
                        else selectedAttachments.add(photo.toAttachment())
                    },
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
                        if (currentShowAttachmentPanel) {
                            showAttachmentPanel = false
                        }
                    },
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
