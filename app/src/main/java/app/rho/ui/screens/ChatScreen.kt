package app.rho.ui.screens

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AddComment
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalDrawerSheet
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
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.LocalView
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import app.rho.core.model.Attachment
import app.rho.core.model.BranchInfo
import app.rho.core.model.ChatMessage
import app.rho.core.model.ContentBlock
import app.rho.core.model.Conversation
import app.rho.core.model.MessageRole
import app.rho.core.model.ModelCapabilities
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProviderConfig
import app.rho.core.model.ReasoningEffort
import app.rho.ui.BrandIcon
import app.rho.ui.RhoMark
import app.rho.ui.components.ActivityGroupCard
import app.rho.ui.components.AttachmentPanel
import app.rho.ui.components.ComposerQuote
import app.rho.ui.components.MarkdownText
import app.rho.ui.components.MessageSegment
import app.rho.ui.components.QuoteComposer
import app.rho.ui.components.QuoteInterceptingClipboardManager
import app.rho.ui.components.QuoteTextToolbar
import app.rho.ui.components.QuoteVisualSpan
import app.rho.ui.components.QuoteVisualTransformation
import app.rho.ui.components.UsageFormatter
import app.rho.ui.components.groupContentBlocks
import app.rho.ui.components.rememberCodeDownloader
import app.rho.ui.components.toAttachment
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    providers: List<ProviderConfig>,
    conversations: List<Conversation>,
    activeConversation: Conversation?,
    draftReasoningEffort: ReasoningEffort,
    selectedPair: Pair<ProviderConfig, ModelConfig>?,
    streamingMessageId: String?,
    statusBanner: String?,
    scrollToUserMessageId: String?,
    pendingJumpToLastUserTurn: Boolean = false,
    pendingQuotedText: String? = null,
    defaultSaveDirUri: String? = null,
    defaultSaveDirName: String? = null,
    savedScrollPosition: Pair<Int, Int>? = null,
    onSaveScrollPosition: (conversationId: String, firstVisibleItemIndex: Int, firstVisibleItemScrollOffset: Int) -> Unit = { _, _, _ -> },
    onAcknowledgeJumpToLastUserTurn: () -> Unit = {},
    onAcknowledgePendingQuotedText: () -> Unit = {},
    lookupCapabilities: (String) -> ModelCapabilities? = { null },
    onAcknowledgeUserScroll: () -> Unit,
    onDismissBanner: () -> Unit,
    onSelectModel: (ProviderConfig, ModelConfig) -> Unit,
    onSelectReasoningEffort: (ReasoningEffort) -> Unit,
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
    onPreviewHtml: (html: String, title: String) -> Unit,
    onOpenCodeViewer: ((code: String, language: String) -> Unit)? = null,
    onResolveAttachment: suspend (Uri) -> Attachment?,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val activeConvId = activeConversation?.id
    val listState = key(activeConvId) {
        rememberLazyListState(
            initialFirstVisibleItemIndex = if (!pendingJumpToLastUserTurn) savedScrollPosition?.first ?: 0 else 0,
            initialFirstVisibleItemScrollOffset = if (!pendingJumpToLastUserTurn) savedScrollPosition?.second ?: 0 else 0,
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
    var listViewportTopInWindow by remember { mutableFloatStateOf(0f) }
    val listTopPaddingPx = with(density) { 12.dp.toPx() }

    var inputValue by remember { mutableStateOf(TextFieldValue("")) }
    var composerQuotes by remember { mutableStateOf<List<ComposerQuote>>(emptyList()) }
    var inputLayoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }
    var editingMessage by remember { mutableStateOf<ChatMessage?>(null) }
    var savedDraftBeforeEdit by remember {
        mutableStateOf<Triple<TextFieldValue, List<ComposerQuote>, List<Attachment>>?>(null)
    }

    var showAttachmentPanel by remember { mutableStateOf(false) }
    var showModelSheet by remember { mutableStateOf(false) }
    var showEffortMenu by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var renameTarget by remember { mutableStateOf<Conversation?>(null) }
    val selectedAttachments = remember { mutableStateListOf<Attachment>() }

    LaunchedEffect(activeConvId) {
        editingMessage = null
        savedDraftBeforeEdit = null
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
        // Wait for the slide-back transition from CodeViewerScreen to settle so focus + IME open reliably.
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

    // Track rendered pixel heights of items in the last turn (last user message + following replies)
    // to compute exact bottom spacer S = max(0, H - T) immediately with zero animation lag.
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

    // Jump directly to the last user message at the top when opening a conversation from the drawer / cold start.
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

    // Snap newly sent / edited user message bubble to top of viewport after the frame lays out the spacer;
    // never auto-scroll during streaming.
    LaunchedEffect(scrollToUserMessageId, messages.size) {
        val targetId = scrollToUserMessageId ?: return@LaunchedEffect
        val idx = messages.indexOfFirst { it.id == targetId }
        if (idx >= 0) {
            withFrameNanos { }
            listState.animateScrollToItem(index = idx, scrollOffset = 0)
            onAcknowledgeUserScroll()
        }
    }

    val supportsVision = selectedPair?.second?.capabilities?.supportsVision == true
    val supportsReasoning = selectedPair?.second?.capabilities?.let {
        it.supportsReasoning || it.supportsEffortControl
    } == true
    val isStreaming = streamingMessageId != null
    val currentEffort = activeConversation?.reasoningEffort ?: draftReasoningEffort

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet(modifier = Modifier.widthIn(max = 310.dp)) {
                Column(
                    modifier = Modifier
                        .fillMaxHeight()
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        RhoMark(size = 24.dp)
                        Text("Rho", style = MaterialTheme.typography.titleMedium)
                    }

                    Spacer(modifier = Modifier.height(4.dp))
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("搜索会话…") },
                        leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        singleLine = true,
                        shape = RoundedCornerShape(24.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    FilledTonalButton(
                        onClick = {
                            onNewConversation()
                            scope.launch { drawerState.close() }
                        },
                        shape = RoundedCornerShape(24.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.AddComment,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("新建会话")
                    }
                    Spacer(modifier = Modifier.height(10.dp))

                    val filteredConvs = remember(conversations, searchQuery) {
                        if (searchQuery.isBlank()) conversations
                        else conversations.filter { it.title.contains(searchQuery, ignoreCase = true) }
                    }

                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        items(filteredConvs, key = { it.id }) { conv ->
                            val isActive = conv.id == activeConversation?.id
                            var menuOpen by remember { mutableStateOf(false) }
                            Surface(
                                onClick = {
                                    onOpenConversation(conv.id)
                                    scope.launch { drawerState.close() }
                                },
                                shape = RoundedCornerShape(12.dp),
                                color = if (isActive) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(start = 12.dp, end = 2.dp, top = 6.dp, bottom = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = conv.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Box {
                                        IconButton(
                                            onClick = { menuOpen = true },
                                            modifier = Modifier.size(32.dp),
                                        ) {
                                            Icon(
                                                Icons.Outlined.MoreVert,
                                                contentDescription = "更多操作",
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                        DropdownMenu(
                                            expanded = menuOpen,
                                            onDismissRequest = { menuOpen = false },
                                        ) {
                                            DropdownMenuItem(
                                                text = { Text("重命名") },
                                                leadingIcon = { Icon(Icons.Outlined.Edit, contentDescription = null) },
                                                onClick = {
                                                    menuOpen = false
                                                    renameTarget = conv
                                                },
                                            )
                                            DropdownMenuItem(
                                                text = { Text("删除") },
                                                leadingIcon = { Icon(Icons.Outlined.DeleteOutline, contentDescription = null) },
                                                onClick = {
                                                    menuOpen = false
                                                    onDeleteConversation(conv.id)
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    Surface(
                        onClick = {
                            scope.launch { drawerState.close() }
                            onOpenSettings()
                        },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(Icons.Outlined.Settings, contentDescription = null)
                            Text("设置", style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            }
        },
    ) {
        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHostState) },
            containerColor = MaterialTheme.colorScheme.surface,
            topBar = {
                TopAppBar(
                    navigationIcon = {
                        IconButton(onClick = { scope.launch { drawerState.open() } }) {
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
                    EmptyChatPlaceholder(
                        hasProviders = providers.any { it.enabled && it.models.isNotEmpty() },
                        onOpenProviders = onOpenProviders,
                        modifier = Modifier.padding(bottom = bottomOverlayHeightDp),
                    )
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
                                            onCollapseScrollToHeader = { headerTopY ->
                                                val targetTopY = listViewportTopInWindow + listTopPaddingPx
                                                val delta = headerTopY - targetTopY
                                                if (delta < 0f) {
                                                    scope.launch {
                                                        listState.animateScrollBy(delta)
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
                        // Exact formula S = max(0, H - T):
                        // - Short / brand-new turn (T < H): pads just enough so the last user bubble pins cleanly at top.
                        // - Streaming growth: spacer shrinks pixel-for-pixel as T grows, zero auto-scroll.
                        // - Long reply (T >= H): spacer collapses to 0dp, zero extra blank space at bottom.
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
                                // First frame before layout measurement: give full room so scrollToItem pins to top immediately.
                                usableHeightDp
                            } else {
                                (usableHeightDp - turnHeightDp - itemGapDp).coerceAtLeast(0.dp)
                            }
                            Spacer(modifier = Modifier.height(spacerDp))
                        }
                    }
                }

                // Floating transparent overlay so chat content scrolls smoothly behind the rounded corners.
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(Color.Transparent)
                        .imePadding()
                        .navigationBarsPadding()
                        .onSizeChanged { bottomOverlayHeightPx = it.height },
                ) {
                    Surface(
                        shape = RoundedCornerShape(26.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Column(modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 14.dp, bottom = 8.dp)) {
                            editingMessage?.let { target ->
                                Surface(
                                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = 8.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.Edit,
                                            contentDescription = "编辑消息",
                                            modifier = Modifier.size(16.dp),
                                            tint = MaterialTheme.colorScheme.primary,
                                        )
                                        Text(
                                            text = QuoteComposer.formatPreviewLine(
                                                target.plainText.ifBlank { "（附件消息）" },
                                                maxChars = 48,
                                            ),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        IconButton(
                                            onClick = {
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
                                            modifier = Modifier.size(28.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Outlined.Close,
                                                contentDescription = "取消编辑",
                                                modifier = Modifier.size(16.dp),
                                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                            )
                                        }
                                    }
                                }
                            }

                            if (selectedAttachments.isNotEmpty()) {
                                LazyRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.padding(bottom = 8.dp),
                                ) {
                                    items(selectedAttachments, key = { it.id }) { att ->
                                        Surface(
                                            color = MaterialTheme.colorScheme.surfaceContainerHighest,
                                            shape = RoundedCornerShape(10.dp),
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(start = 8.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                            ) {
                                                Icon(
                                                    Icons.AutoMirrored.Outlined.InsertDriveFile,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(14.dp),
                                                )
                                                Text(
                                                    att.displayName,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.widthIn(max = 110.dp),
                                                )
                                                Icon(
                                                    Icons.Outlined.Close,
                                                    contentDescription = "移除",
                                                    modifier = Modifier
                                                        .size(16.dp)
                                                        .clickable { selectedAttachments.removeAll { it.id == att.id } },
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            val quoteTextColor = MaterialTheme.colorScheme.onSecondaryContainer
                            val quoteBgColor = MaterialTheme.colorScheme.secondaryContainer
                            val (transformedQuotePair, quoteVisualTransformation) = remember(
                                inputValue.text,
                                composerQuotes,
                                quoteTextColor,
                            ) {
                                val pair = QuoteComposer.buildTransformed(
                                    original = AnnotatedString(inputValue.text),
                                    quotes = composerQuotes,
                                    quoteTextColor = quoteTextColor,
                                    quoteBackgroundColor = Color.Transparent,
                                )
                                pair to QuoteVisualTransformation(pair.first)
                            }
                            val quoteVisualSpans = transformedQuotePair.second

                            BasicTextField(
                                value = inputValue,
                                onValueChange = { incoming ->
                                    val reconciled = QuoteComposer.applyChange(
                                        oldValue = inputValue,
                                        newValue = incoming,
                                        oldQuotes = composerQuotes,
                                    )
                                    inputValue = reconciled.value
                                    composerQuotes = reconciled.quotes
                                },
                                minLines = 1,
                                maxLines = 4,
                                visualTransformation = quoteVisualTransformation,
                                onTextLayout = { inputLayoutResult = it },
                                textStyle = MaterialTheme.typography.bodyLarge.copy(
                                    color = MaterialTheme.colorScheme.onSurface,
                                ),
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                modifier = Modifier.focusRequester(inputFocusRequester),
                                decorationBox = { innerTextField ->
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 6.dp, vertical = 4.dp)
                                            .drawBehind {
                                                val layout = inputLayoutResult ?: return@drawBehind
                                                val textLen = layout.layoutInput.text.length
                                                val corner = CornerRadius(8.dp.toPx(), 8.dp.toPx())
                                                val hPad = 1.dp.toPx()
                                                val vPad = 1.dp.toPx()
                                                for (span in quoteVisualSpans) {
                                                    if (span.transformedStart < 0 || span.transformedEnd <= span.transformedStart || span.transformedEnd > textLen) {
                                                        continue
                                                    }
                                                    val startLine = layout.getLineForOffset(span.transformedStart)
                                                    val endLine = layout.getLineForOffset(span.transformedEnd - 1)
                                                    for (line in startLine..endLine) {
                                                        val segStart = if (line == startLine) span.transformedStart else layout.getLineStart(line)
                                                        val segEnd = if (line == endLine) span.transformedEnd - 1 else (layout.getLineEnd(line, true) - 1).coerceAtLeast(segStart)
                                                        val firstBox = layout.getBoundingBox(segStart)
                                                        val lastBox = layout.getBoundingBox(segEnd)
                                                        val left = minOf(firstBox.left, lastBox.left) + hPad
                                                        val right = maxOf(firstBox.right, lastBox.right) - hPad
                                                        val top = layout.getLineTop(line) + vPad
                                                        val bottom = layout.getLineBottom(line) - vPad
                                                        if (right > left && bottom > top) {
                                                            drawRoundRect(
                                                                color = quoteBgColor,
                                                                topLeft = Offset(left, top),
                                                                size = Size(right - left, bottom - top),
                                                                cornerRadius = corner,
                                                            )
                                                        }
                                                    }
                                                }
                                            },
                                    ) {
                                        if (inputValue.text.isEmpty()) {
                                            Text(
                                                text = if (selectedPair == null) "先配置提供商和模型…" else "输入消息…",
                                                style = MaterialTheme.typography.bodyLarge,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        innerTextField()
                                    }
                                },
                            )

                            Spacer(modifier = Modifier.height(6.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    IconButton(
                                        onClick = {
                                            val next = !showAttachmentPanel
                                            if (next) keyboard?.hide()
                                            showAttachmentPanel = next
                                        },
                                        modifier = Modifier.size(36.dp),
                                    ) {
                                        Icon(
                                            imageVector = if (showAttachmentPanel) Icons.Outlined.Close else Icons.Outlined.Add,
                                            contentDescription = "附件",
                                        )
                                    }

                                    if (supportsReasoning) {
                                        val activeCaps = selectedPair?.second?.capabilities
                                        val effortOptions = remember(activeCaps) {
                                            activeCaps?.effectiveEffortOptions() ?: listOf(ReasoningEffort.AUTO)
                                        }
                                        val displayEffort = remember(activeCaps, currentEffort) {
                                            activeCaps?.effectiveDisplayEffort(currentEffort) ?: ReasoningEffort.AUTO
                                        }
                                        val badgeLabel = displayEffort.badgeLabel()
                                        Box {
                                            Surface(
                                                onClick = { showEffortMenu = true },
                                                shape = RoundedCornerShape(18.dp),
                                                color = if (badgeLabel != null) {
                                                    MaterialTheme.colorScheme.secondaryContainer
                                                } else {
                                                    Color.Transparent
                                                },
                                            ) {
                                                Row(
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Outlined.Psychology,
                                                        contentDescription = "思考深度",
                                                        modifier = Modifier.size(20.dp),
                                                        tint = if (badgeLabel != null) {
                                                            MaterialTheme.colorScheme.onSecondaryContainer
                                                        } else {
                                                            MaterialTheme.colorScheme.onSurfaceVariant
                                                        },
                                                    )
                                                    if (badgeLabel != null) {
                                                        Text(
                                                            text = badgeLabel,
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                                                        )
                                                    }
                                                }
                                            }
                                            DropdownMenu(
                                                expanded = showEffortMenu,
                                                onDismissRequest = { showEffortMenu = false },
                                            ) {
                                                effortOptions.forEach { effort ->
                                                    val label = effort.menuLabel()
                                                    val isSelected = effort == displayEffort
                                                    DropdownMenuItem(
                                                        text = {
                                                            Text(
                                                                if (isSelected) "✓ $label" else label,
                                                                color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                                            )
                                                        },
                                                        onClick = {
                                                            onSelectReasoningEffort(effort)
                                                            showEffortMenu = false
                                                        },
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }

                                val canSend = inputValue.text.isNotBlank() || composerQuotes.isNotEmpty() || selectedAttachments.isNotEmpty()
                                FilledIconButton(
                                    onClick = {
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
                                    enabled = (isStreaming && editingMessage == null) || canSend,
                                    colors = IconButtonDefaults.filledIconButtonColors(
                                        containerColor = MaterialTheme.colorScheme.primary,
                                        contentColor = MaterialTheme.colorScheme.onPrimary,
                                    ),
                                    modifier = Modifier.size(38.dp),
                                ) {
                                    Icon(
                                        imageVector = if (isStreaming && editingMessage == null) Icons.Outlined.Stop else Icons.AutoMirrored.Outlined.Send,
                                        contentDescription = if (isStreaming && editingMessage == null) "停止" else "发送",
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }

                    AnimatedVisibility(visible = showAttachmentPanel) {
                        AttachmentPanel(
                            supportsVision = supportsVision,
                            selectedAttachments = selectedAttachments,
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
                            onPickFile = {
                                filePickerLauncher.launch(arrayOf("*/*"))
                            },
                        )
                    }
                }
            }
        }
    }

    if (showModelSheet) {
        ModelSwitchBottomSheet(
            providers = providers.filter { it.enabled && it.models.isNotEmpty() },
            selectedPair = selectedPair,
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

@Composable
private fun EmptyChatPlaceholder(
    hasProviders: Boolean,
    onOpenProviders: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        RhoMark(size = 56.dp)
        Spacer(modifier = Modifier.height(14.dp))
        Text("Rho", style = MaterialTheme.typography.headlineSmall)
        Spacer(modifier = Modifier.height(6.dp))
        if (!hasProviders) {
            Text(
                "还没有可用的模型提供商",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(12.dp))
            Button(onClick = onOpenProviders) { Text("去配置提供商") }
        } else {
            Text(
                "在下方输入消息开始对话",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun BranchSwitcherRow(
    info: BranchInfo,
    enabled: Boolean,
    onSwitchBranch: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val canPrev = enabled && info.prevId != null
    val canNext = enabled && info.nextId != null
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        IconButton(
            onClick = { info.prevId?.let(onSwitchBranch) },
            enabled = canPrev,
            modifier = Modifier.size(28.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.ChevronLeft,
                contentDescription = "上一分支",
                modifier = Modifier.size(18.dp),
                tint = if (canPrev) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                },
            )
        }
        Text(
            text = "${info.index + 1}/${info.count}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        IconButton(
            onClick = { info.nextId?.let(onSwitchBranch) },
            enabled = canNext,
            modifier = Modifier.size(28.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.ChevronRight,
                contentDescription = "下一分支",
                modifier = Modifier.size(18.dp),
                tint = if (canNext) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                },
            )
        }
    }
}

@Composable
private fun UserBubbleItem(
    message: ChatMessage,
    branchInfo: BranchInfo? = null,
    branchSwitchEnabled: Boolean = true,
    onSwitchBranch: (String) -> Unit = {},
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (message.attachments.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                message.attachments.forEach { att ->
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                Icons.AutoMirrored.Outlined.InsertDriveFile,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = att.displayName,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = 140.dp),
                            )
                        }
                    }
                }
            }
        }
        Surface(
            onClick = onClick,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomStart = 20.dp, bottomEnd = 6.dp),
            modifier = Modifier.widthIn(max = 310.dp),
        ) {
            val hasQuotes = message.blocks.any { it is ContentBlock.QuoteBlock }
            if (!hasQuotes) {
                Text(
                    text = message.plainText,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                )
            } else {
                val quoteTextColor = MaterialTheme.colorScheme.onSecondaryContainer
                val quoteBgColor = MaterialTheme.colorScheme.secondaryContainer
                val (transformed, quoteVisualSpans) = remember(message.blocks, quoteTextColor) {
                    val restored = QuoteComposer.fromContentBlocks(message.blocks)
                    QuoteComposer.buildTransformed(
                        original = AnnotatedString(restored.value.text),
                        quotes = restored.quotes,
                        quoteTextColor = quoteTextColor,
                        quoteBackgroundColor = Color.Transparent,
                    )
                }
                var bubbleLayoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }
                Text(
                    text = transformed.text,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    onTextLayout = { bubbleLayoutResult = it },
                    modifier = Modifier
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                        .drawBehind {
                            val layout = bubbleLayoutResult ?: return@drawBehind
                            val textLen = layout.layoutInput.text.length
                            val corner = CornerRadius(8.dp.toPx(), 8.dp.toPx())
                            val hPad = 1.dp.toPx()
                            val vPad = 1.dp.toPx()
                            for (span in quoteVisualSpans) {
                                if (span.transformedStart < 0 || span.transformedEnd <= span.transformedStart || span.transformedEnd > textLen) {
                                    continue
                                }
                                val startLine = layout.getLineForOffset(span.transformedStart)
                                val endLine = layout.getLineForOffset(span.transformedEnd - 1)
                                for (line in startLine..endLine) {
                                    val segStart = if (line == startLine) span.transformedStart else layout.getLineStart(line)
                                    val segEnd = if (line == endLine) span.transformedEnd - 1 else (layout.getLineEnd(line, true) - 1).coerceAtLeast(segStart)
                                    val firstBox = layout.getBoundingBox(segStart)
                                    val lastBox = layout.getBoundingBox(segEnd)
                                    val left = minOf(firstBox.left, lastBox.left) + hPad
                                    val right = maxOf(firstBox.right, lastBox.right) - hPad
                                    val top = layout.getLineTop(line) + vPad
                                    val bottom = layout.getLineBottom(line) - vPad
                                    if (right > left && bottom > top) {
                                        drawRoundRect(
                                            color = quoteBgColor,
                                            topLeft = Offset(left, top),
                                            size = Size(right - left, bottom - top),
                                            cornerRadius = corner,
                                        )
                                    }
                                }
                            }
                        },
                )
            }
        }
        if (branchInfo != null) {
            BranchSwitcherRow(
                info = branchInfo,
                enabled = branchSwitchEnabled,
                onSwitchBranch = onSwitchBranch,
            )
        }
    }
}

@Composable
private fun AssistantReplyItem(
    message: ChatMessage,
    providerName: String?,
    isStreaming: Boolean,
    isLastAssistant: Boolean,
    contextWindow: Int?,
    branchInfo: BranchInfo? = null,
    branchSwitchEnabled: Boolean = true,
    onSwitchBranch: (String) -> Unit = {},
    onQuoteText: (String) -> Unit,
    onRegenerate: () -> Unit,
    onCollapseScrollToHeader: (headerTopInWindowY: Float) -> Unit,
    onPreviewHtml: (html: String, title: String) -> Unit,
    onOpenCodeViewer: ((code: String, language: String) -> Unit)? = null,
    onDownloadCode: (code: String, language: String, onDone: ((Boolean) -> Unit)?) -> Unit,
) {
    val realClipboard = LocalClipboardManager.current
    val view = LocalView.current
    val interceptingClipboard = remember(realClipboard) {
        QuoteInterceptingClipboardManager(realClipboard) { quoted ->
            onQuoteText(quoted)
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
    var showUsagePopup by remember(message.id) { mutableStateOf(false) }
    val segments = remember(message.blocks, isStreaming) {
        groupContentBlocks(message.blocks, isStreaming)
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Model header: vendor icon on the left, model name on the right.
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BrandIcon(modelId = message.modelId, providerName = providerName, size = 18.dp)
            Text(
                text = message.modelId ?: "模型",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        // Keep ActivityGroupCard outside SelectionContainer so clicking/collapsing thinking or tool calls
        // never competes with text selection gestures or leaves a stuck selection magnifier.
        for (segment in segments) {
            when (segment) {
                is MessageSegment.ActivityGroup -> ActivityGroupCard(
                    group = segment,
                    onCollapseScrollToHeader = { headerTopY ->
                        quoteToolbar.hide()
                        onCollapseScrollToHeader(headerTopY)
                    },
                )
                is MessageSegment.Text -> CompositionLocalProvider(
                    LocalClipboardManager provides interceptingClipboard,
                    LocalTextToolbar provides quoteToolbar,
                ) {
                    SelectionContainer {
                        MarkdownText(
                            markdown = segment.block.text,
                            onPreviewHtml = onPreviewHtml,
                            onOpenCodeViewer = onOpenCodeViewer,
                            onDownloadCode = onDownloadCode,
                        )
                    }
                }
            }
        }

        if (isStreaming && message.blocks.isEmpty()) {
            Text(
                text = "正在等待响应…",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        message.errorMessage?.let { err ->
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(10.dp),
            ) {
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(10.dp),
                )
            }
        }

        // Footer (left -> right): token usage (clickable for details), copy icon, regenerate icon.
        if (!isStreaming) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                val usageText = remember(message.usage, message.durationMs, isLastAssistant, contextWindow) {
                    UsageFormatter.buildFooterLabel(
                        message = message,
                        isLastAssistant = isLastAssistant,
                        contextWindow = contextWindow,
                    )
                }
                if (usageText.isNotEmpty()) {
                    Box {
                        Text(
                            text = usageText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { showUsagePopup = true }
                                .padding(horizontal = 4.dp, vertical = 4.dp),
                        )
                        DropdownMenu(
                            expanded = showUsagePopup,
                            onDismissRequest = { showUsagePopup = false },
                        ) {
                            UsageDetailsContent(
                                message = message,
                                contextWindow = contextWindow,
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(2.dp))
                }
                IconButton(
                    onClick = { realClipboard.setText(AnnotatedString(message.plainText)) },
                    modifier = Modifier.size(30.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ContentCopy,
                        contentDescription = "复制",
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(
                    onClick = onRegenerate,
                    modifier = Modifier.size(30.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = "重新生成",
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (branchInfo != null) {
                    Spacer(modifier = Modifier.width(2.dp))
                    BranchSwitcherRow(
                        info = branchInfo,
                        enabled = branchSwitchEnabled,
                        onSwitchBranch = onSwitchBranch,
                    )
                }
            }
        }
    }
}

@Composable
private fun UsageDetailsContent(
    message: ChatMessage,
    contextWindow: Int?,
) {
    val usage = message.usage
    val durationMs = message.durationMs?.takeIf { it > 0 }
    Column(
        modifier = Modifier
            .widthIn(min = 216.dp, max = 288.dp)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = "用量详情",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (usage != null) {
            usage.inputTokens?.let {
                UsageDetailRow("输入 tokens", UsageFormatter.formatExact(it))
            }
            usage.cachedInputTokens?.takeIf { it > 0 }?.let {
                UsageDetailRow("缓存命中", UsageFormatter.formatExact(it))
            }
            usage.cacheMissTokens?.takeIf { it > 0 }?.let {
                UsageDetailRow("缓存未命中", UsageFormatter.formatExact(it))
            }
            usage.outputTokens?.let {
                UsageDetailRow("输出 tokens", UsageFormatter.formatExact(it))
            }
            usage.reasoningTokens?.let {
                UsageDetailRow("思考 tokens", UsageFormatter.formatExact(it))
            }
            usage.extraDetails.forEach { (key, value) ->
                UsageDetailRow(UsageFormatter.extraDetailLabel(key), UsageFormatter.formatExact(value))
            }
            usage.effectiveTotalTokens?.let { total ->
                HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
                UsageDetailRow(
                    label = "总计 tokens",
                    value = UsageFormatter.formatExact(total),
                    emphasize = true,
                )
            }
            if (contextWindow != null && contextWindow > 0) {
                val occupied = usage.effectiveTotalTokens
                if (occupied != null) {
                    val pct = UsageFormatter.formatContextPercent(occupied, contextWindow)
                    val ctxText = "$pct (${UsageFormatter.formatExact(occupied)} / ${UsageFormatter.formatContextWindow(contextWindow)})"
                    UsageDetailRow("上下文占用", ctxText)
                }
            }
        }
        if (durationMs != null) {
            UsageDetailRow("耗时", "${String.format(Locale.US, "%.2f", durationMs / 1000.0)}s")
            usage?.outputTokens?.takeIf { it > 0 }?.let { out ->
                val speed = out / (durationMs / 1000.0)
                UsageDetailRow("生成速度", "${String.format(Locale.US, "%.1f", speed)} tok/s")
            }
        }
    }
}

@Composable
private fun UsageDetailRow(
    label: String,
    value: String,
    emphasize: Boolean = false,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = if (emphasize) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = if (emphasize) FontWeight.Medium else FontWeight.Normal,
        )
        Spacer(modifier = Modifier.width(16.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            fontWeight = if (emphasize) FontWeight.Medium else FontWeight.Normal,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModelSwitchBottomSheet(
    providers: List<ProviderConfig>,
    selectedPair: Pair<ProviderConfig, ModelConfig>?,
    onDismiss: () -> Unit,
    onSelect: (ProviderConfig, ModelConfig) -> Unit,
    onOpenProviders: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("切换模型", style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = onOpenProviders) { Text("管理提供商") }
            }
            if (providers.isEmpty()) {
                Text(
                    "暂无可用模型，请先添加提供商并勾选模型。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 20.dp),
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    providers.forEach { provider ->
                        item(key = "hdr_${provider.id}") {
                            Text(
                                text = provider.name,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 6.dp, bottom = 2.dp),
                            )
                        }
                        items(provider.models, key = { "${provider.id}_${it.id}" }) { model ->
                            val isSelected = selectedPair?.first?.id == provider.id && selectedPair.second.id == model.id
                            Surface(
                                onClick = { onSelect(provider, model) },
                                shape = RoundedCornerShape(12.dp),
                                color = if (isSelected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    BrandIcon(modelId = model.id, providerName = provider.name, size = 20.dp)
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(model.effectiveName, style = MaterialTheme.typography.bodyMedium)
                                        val tags = buildList {
                                            if (model.capabilities.supportsVision) add("视觉")
                                            if (model.capabilities.supportsReasoning) add("思考")
                                            model.capabilities.contextWindow?.let { add("${it / 1000}K") }
                                        }
                                        if (tags.isNotEmpty()) {
                                            Text(
                                                tags.joinToString(" · "),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                    if (isSelected) {
                                        Box(
                                            modifier = Modifier
                                                .size(8.dp)
                                                .clip(CircleShape)
                                                .background(MaterialTheme.colorScheme.primary)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

internal fun ReasoningEffort.menuLabel(): String = when (this) {
    ReasoningEffort.AUTO -> "默认"
    ReasoningEffort.NONE -> "关闭"
    ReasoningEffort.MINIMAL -> "极低"
    ReasoningEffort.LOW -> "低"
    ReasoningEffort.MEDIUM -> "中"
    ReasoningEffort.HIGH -> "高"
    ReasoningEffort.XHIGH -> "超高"
    ReasoningEffort.MAX -> "极高"
}

internal fun ReasoningEffort.badgeLabel(): String? = when (this) {
    ReasoningEffort.AUTO -> null
    ReasoningEffort.NONE -> "关"
    ReasoningEffort.MINIMAL -> "极低"
    ReasoningEffort.LOW -> "低"
    ReasoningEffort.MEDIUM -> "中"
    ReasoningEffort.HIGH -> "高"
    ReasoningEffort.XHIGH -> "超高"
    ReasoningEffort.MAX -> "极高"
}

private fun createTempImageUri(context: Context): Uri {
    val dir = File(context.cacheDir, "camera").apply { mkdirs() }
    val file = File(dir, "rho_${System.currentTimeMillis()}.jpg")
    return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
}
