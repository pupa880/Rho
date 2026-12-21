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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import app.rho.core.model.Attachment
import app.rho.core.model.ChatMessage
import app.rho.core.model.Conversation
import app.rho.core.model.MessageRole
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProviderConfig
import app.rho.core.model.ReasoningEffort
import app.rho.ui.BrandIcon
import app.rho.ui.RhoMark
import app.rho.ui.components.ActivityGroupCard
import app.rho.ui.components.AttachmentPanel
import app.rho.ui.components.MarkdownText
import app.rho.ui.components.MessageSegment
import app.rho.ui.components.groupContentBlocks
import app.rho.ui.components.rememberCodeDownloader
import app.rho.ui.components.toAttachment
import kotlinx.coroutines.launch
import java.io.File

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
    onAcknowledgeUserScroll: () -> Unit,
    onDismissBanner: () -> Unit,
    onSelectModel: (ProviderConfig, ModelConfig) -> Unit,
    onSelectReasoningEffort: (ReasoningEffort) -> Unit,
    onNewConversation: () -> Unit,
    onOpenConversation: (String) -> Unit,
    onRenameConversation: (String, String) -> Unit,
    onDeleteConversation: (String) -> Unit,
    onSendMessage: (String, List<Attachment>) -> Unit,
    onRegenerateMessage: (String) -> Unit,
    onStopStreaming: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenProviders: () -> Unit,
    onPreviewHtml: (html: String, title: String) -> Unit,
    onResolveAttachment: suspend (Uri) -> Attachment?,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val listState = rememberLazyListState()
    val snackbarHostState = remember { SnackbarHostState() }
    val keyboard = LocalSoftwareKeyboardController.current
    val downloadCode = rememberCodeDownloader { _, message ->
        scope.launch { snackbarHostState.showSnackbar(message) }
    }

    val density = LocalDensity.current
    var bottomOverlayHeightPx by remember { mutableIntStateOf(0) }
    val bottomOverlayHeightDp = with(density) { bottomOverlayHeightPx.toDp() }

    var inputText by remember { mutableStateOf("") }
    var showAttachmentPanel by remember { mutableStateOf(false) }
    var showModelSheet by remember { mutableStateOf(false) }
    var showEffortMenu by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var renameTarget by remember { mutableStateOf<Conversation?>(null) }
    val selectedAttachments = remember { mutableStateListOf<Attachment>() }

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
    val messages = activeConversation?.messages.orEmpty()
    val lastUserIndex = remember(messages) { messages.indexOfLast { it.role == MessageRole.USER } }
    val lastUserMsgId = if (lastUserIndex >= 0) messages[lastUserIndex].id else null
    val turnItemHeightsPx = remember { mutableStateMapOf<String, Int>() }

    LaunchedEffect(lastUserMsgId) {
        val validIds = if (lastUserIndex >= 0) messages.subList(lastUserIndex, messages.size).map { it.id }.toSet() else emptySet()
        turnItemHeightsPx.keys.retainAll(validIds)
    }

    // Snap newly sent user message bubble to top of viewport after the frame lays out the spacer;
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
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            RhoMark(size = 24.dp)
                            Text("Rho", style = MaterialTheme.typography.titleMedium)
                        }
                        IconButton(
                            onClick = {
                                onNewConversation()
                                scope.launch { drawerState.close() }
                            }
                        ) {
                            Icon(Icons.Outlined.AddComment, contentDescription = "新建会话")
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("搜索会话…") },
                        leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        singleLine = true,
                        shape = RoundedCornerShape(24.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(modifier = Modifier.height(8.dp))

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
                        modifier = Modifier.fillMaxSize(),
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
                                    MessageRole.USER -> UserBubbleItem(msg)
                                    MessageRole.ASSISTANT -> {
                                        val providerName = providers.firstOrNull { it.id == msg.providerId }?.name
                                        AssistantReplyItem(
                                            message = msg,
                                            providerName = providerName,
                                            isStreaming = msg.id == streamingMessageId,
                                            onRegenerate = { onRegenerateMessage(msg.id) },
                                            onPreviewHtml = onPreviewHtml,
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
                        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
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

                            BasicTextField(
                                value = inputText,
                                onValueChange = { inputText = it },
                                minLines = 1,
                                maxLines = 4,
                                textStyle = MaterialTheme.typography.bodyLarge.copy(
                                    color = MaterialTheme.colorScheme.onSurface,
                                ),
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                decorationBox = { innerTextField ->
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 4.dp, vertical = 4.dp),
                                    ) {
                                        if (inputText.isEmpty()) {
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

                            Spacer(modifier = Modifier.height(2.dp))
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
                                        val effortOptions = remember(selectedPair?.second?.capabilities?.reasoningEfforts) {
                                            val supported = selectedPair?.second?.capabilities?.reasoningEfforts.orEmpty()
                                            val all = listOf(
                                                ReasoningEffort.AUTO to "自动（默认）",
                                                ReasoningEffort.NONE to "关闭",
                                                ReasoningEffort.LOW to "低",
                                                ReasoningEffort.MEDIUM to "中",
                                                ReasoningEffort.HIGH to "高",
                                                ReasoningEffort.MAX to "极高",
                                            )
                                            if (supported.isEmpty()) {
                                                all
                                            } else {
                                                all.filter { (e, _) ->
                                                    when (e) {
                                                        ReasoningEffort.AUTO -> true
                                                        ReasoningEffort.MAX -> "max" in supported || "xhigh" in supported
                                                        else -> e.apiValue in supported
                                                    }
                                                }
                                            }
                                        }
                                        val badgeLabel = when (currentEffort) {
                                            ReasoningEffort.AUTO -> null
                                            ReasoningEffort.NONE -> "关"
                                            ReasoningEffort.LOW -> "低"
                                            ReasoningEffort.MEDIUM -> "中"
                                            ReasoningEffort.HIGH -> "高"
                                            ReasoningEffort.MAX -> "极高"
                                        }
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
                                                effortOptions.forEach { (effort, label) ->
                                                    DropdownMenuItem(
                                                        text = {
                                                            Text(
                                                                if (effort == currentEffort) "✓ $label" else label,
                                                                color = if (effort == currentEffort) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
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

                                val canSend = inputText.isNotBlank() || selectedAttachments.isNotEmpty()
                                FilledIconButton(
                                    onClick = {
                                        if (isStreaming) {
                                            onStopStreaming()
                                        } else {
                                            val text = inputText
                                            val atts = selectedAttachments.toList()
                                            inputText = ""
                                            selectedAttachments.clear()
                                            showAttachmentPanel = false
                                            keyboard?.hide()
                                            onSendMessage(text, atts)
                                        }
                                    },
                                    enabled = isStreaming || canSend,
                                    colors = IconButtonDefaults.filledIconButtonColors(
                                        containerColor = MaterialTheme.colorScheme.primary,
                                        contentColor = MaterialTheme.colorScheme.onPrimary,
                                    ),
                                    modifier = Modifier.size(38.dp),
                                ) {
                                    Icon(
                                        imageVector = if (isStreaming) Icons.Outlined.Stop else Icons.AutoMirrored.Outlined.Send,
                                        contentDescription = if (isStreaming) "停止" else "发送",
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
private fun UserBubbleItem(message: ChatMessage) {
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
            color = MaterialTheme.colorScheme.primaryContainer,
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomStart = 20.dp, bottomEnd = 6.dp),
            modifier = Modifier.widthIn(max = 310.dp),
        ) {
            Text(
                text = message.plainText,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            )
        }
    }
}

@Composable
private fun AssistantReplyItem(
    message: ChatMessage,
    providerName: String?,
    isStreaming: Boolean,
    onRegenerate: () -> Unit,
    onPreviewHtml: (html: String, title: String) -> Unit,
    onDownloadCode: (code: String, language: String, onDone: ((Boolean) -> Unit)?) -> Unit,
) {
    val clipboard = LocalClipboardManager.current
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

        // Ordered blocks without bubble: collapsible activity groups + streamed Markdown/LaTeX.
        for (segment in segments) {
            when (segment) {
                is MessageSegment.ActivityGroup -> ActivityGroupCard(group = segment)
                is MessageSegment.Text -> MarkdownText(
                    markdown = segment.block.text,
                    onPreviewHtml = onPreviewHtml,
                    onDownloadCode = onDownloadCode,
                )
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

        // Footer (left -> right): token usage, copy icon, regenerate icon.
        if (!isStreaming) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                val usageText = buildUsageLabel(message)
                if (usageText.isNotEmpty()) {
                    Text(
                        text = usageText,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                        modifier = Modifier.padding(end = 6.dp),
                    )
                }
                IconButton(
                    onClick = { clipboard.setText(AnnotatedString(message.plainText)) },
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
            }
        }
    }
}

private fun buildUsageLabel(message: ChatMessage): String {
    val parts = ArrayList<String>()
    message.usage?.let { u ->
        if (u.inputTokens != null || u.outputTokens != null) {
            parts.add("↑${u.inputTokens ?: 0} ↓${u.outputTokens ?: 0}")
        } else if (u.totalTokens != null) {
            parts.add("${u.totalTokens} tok")
        }
    }
    message.durationMs?.takeIf { it > 0 }?.let { ms ->
        parts.add("${"%.1f".format(ms / 1000.0)}s")
    }
    return parts.joinToString(" · ")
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

private fun createTempImageUri(context: Context): Uri {
    val dir = File(context.cacheDir, "camera").apply { mkdirs() }
    val file = File(dir, "rho_${System.currentTimeMillis()}.jpg")
    return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
}
