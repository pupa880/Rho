package app.rho.ui.screens.storage

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.ImageNotSupported
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.rho.core.data.ConversationStorageItem
import app.rho.core.data.WorkspaceBrowserEntry
import app.rho.core.data.WorkspaceBrowserSort
import app.rho.core.data.WorkspaceBrowserSupport
import app.rho.core.model.WorkspaceConfig
import app.rho.core.protocol.WorkspaceFileInfo
import app.rho.core.protocol.WorkspaceFs
import app.rho.core.protocol.WorkspaceUsageStats
import app.rho.ui.components.ImageViewerDialog
import app.rho.ui.components.ImageViewerItem
import app.rho.ui.components.ImageViewerRequest
import app.rho.ui.components.LoadingFeedback
import app.rho.ui.components.RefreshProgress
import app.rho.ui.components.RetryFeedback
import app.rho.ui.components.VideoPlayerDialog
import app.rho.ui.components.WORKSPACE_MAX_PREVIEW_TEXT_BYTES
import app.rho.ui.components.WorkspaceBreadcrumbBar
import app.rho.ui.components.WorkspaceDirectoryRow
import app.rho.ui.components.WorkspaceFileRow
import app.rho.ui.components.WorkspaceUsageHintBanner
import app.rho.ui.components.isPreviewableWorkspaceText
import app.rho.ui.components.resolveWorkspaceLocalFile
import app.rho.ui.components.shareWorkspaceFile
import app.rho.ui.data.AttachmentImportResult
import app.rho.ui.motion.RhoReveal
import app.rho.ui.motion.rememberOverlayTransitionSettled
import app.rho.ui.motion.rhoListItemModifier
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Immutable
data class ConversationStorageUiState(
    val conversationId: String,
    val workspaceRoot: File,
    val workspaceConfig: WorkspaceConfig,
    val storageRevision: Long,
)

@Immutable
data class ConversationStorageActions(
    val onLoadDetail: suspend (String) -> Triple<ConversationStorageItem, List<WorkspaceFileInfo>, WorkspaceUsageStats>,
    val onImportFile: suspend (String, Uri) -> AttachmentImportResult,
    val onDeleteFile: suspend (String, String) -> Boolean,
    val onClearWorkspace: suspend (String) -> Int,
    val onClearToolImages: suspend (String) -> Unit,
    val onDeleteConversation: (String) -> Unit,
    val onOpenConversation: (String) -> Unit,
    val onOpenCodeViewer: (code: String, language: String) -> Unit,
    val onOpenWorkspaceSettings: () -> Unit,
    val onBack: () -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConversationStorageScreen(
    state: ConversationStorageUiState,
    actions: ConversationStorageActions,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val transitionSettled = rememberOverlayTransitionSettled()

    var detail by remember(state.conversationId) { mutableStateOf<ConversationStorageItem?>(null) }
    var files by remember(state.conversationId) { mutableStateOf<List<WorkspaceFileInfo>>(emptyList()) }
    var usage by remember(state.conversationId) { mutableStateOf(WorkspaceUsageStats(0, 0L)) }
    var loading by remember(state.conversationId) { mutableStateOf(true) }
    var failed by remember(state.conversationId) { mutableStateOf(false) }
    var attempt by remember(state.conversationId) { mutableIntStateOf(0) }
    var busyAction by remember { mutableStateOf(false) }
    var sortOrder by remember { mutableStateOf(WorkspaceBrowserSort.SIZE_DESC) }
    var currentDir by remember(state.conversationId) { mutableStateOf("") }

    var showOverflowMenu by remember { mutableStateOf(false) }
    var deleteEntryTarget by remember { mutableStateOf<WorkspaceBrowserEntry?>(null) }
    var showClearWorkspaceDialog by remember { mutableStateOf(false) }
    var showClearToolImagesDialog by remember { mutableStateOf(false) }
    var showDeleteConversationDialog by remember { mutableStateOf(false) }
    var unsupportedDialog by remember { mutableStateOf<AttachmentImportResult.Unsupported?>(null) }
    var imageViewer by remember { mutableStateOf<ImageViewerRequest?>(null) }
    var videoPlayerTarget by remember { mutableStateOf<Pair<File, String>?>(null) }

    LaunchedEffect(state.conversationId, state.storageRevision, attempt, transitionSettled) {
        if (!transitionSettled && detail == null) return@LaunchedEffect
        loading = true
        failed = false
        try {
            val (item, nextFiles, nextUsage) = actions.onLoadDetail(state.conversationId)
            detail = item
            files = nextFiles
            usage = nextUsage
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
        loading = false
    }

    val dirView = remember(files, currentDir, sortOrder) {
        WorkspaceBrowserSupport.buildDirectoryView(
            allFiles = files,
            requestedDir = currentDir,
            sort = sortOrder,
        )
    }

    LaunchedEffect(dirView.currentDir) {
        if (currentDir != dirView.currentDir) {
            currentDir = dirView.currentDir
        }
    }

    val navigateUpOrBack: () -> Unit = {
        if (dirView.currentDir.isNotEmpty()) {
            currentDir = WorkspaceBrowserSupport.parentDirOf(dirView.currentDir)
        } else {
            actions.onBack()
        }
    }

    BackHandler(enabled = dirView.currentDir.isNotEmpty()) {
        currentDir = WorkspaceBrowserSupport.parentDirOf(dirView.currentDir)
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            busyAction = true
            try {
                when (val result = actions.onImportFile(state.conversationId, uri)) {
                    is AttachmentImportResult.Success -> {
                        attempt++
                        snackbarHostState.showSnackbar("已导入「${result.attachment.displayName}」")
                    }
                    is AttachmentImportResult.Unsupported -> unsupportedDialog = result
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                snackbarHostState.showSnackbar("导入文件失败，请重试")
            } finally {
                busyAction = false
            }
        }
    }

    fun openFile(info: WorkspaceFileInfo) {
        val file = resolveWorkspaceLocalFile(state.workspaceRoot, info.relativePath) ?: return
        val mime = info.mimeType.lowercase()
        when {
            mime.startsWith("image/") -> {
                imageViewer = ImageViewerRequest(
                    items = listOf(ImageViewerItem(uri = file.absolutePath, title = info.relativePath)),
                    initialIndex = 0,
                )
            }
            mime.startsWith("video/") -> {
                videoPlayerTarget = file to info.relativePath
            }
            isPreviewableWorkspaceText(mime, file.extension) &&
                file.length() <= WORKSPACE_MAX_PREVIEW_TEXT_BYTES -> {
                scope.launch {
                    val text = withContext(Dispatchers.IO) {
                        runCatching { WorkspaceFs.decodeUtf8OrThrow(file.readBytes(), info.name) }.getOrNull()
                    }
                    if (text != null) {
                        actions.onOpenCodeViewer(text, file.extension.ifBlank { "text" })
                    } else {
                        shareWorkspaceFile(context, file, info.mimeType)
                    }
                }
            }
            else -> shareWorkspaceFile(context, file, info.mimeType)
        }
    }

    val currentDetail = detail

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = currentDetail?.title ?: "会话工作区",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (currentDetail != null) {
                            Text(
                                text = "共占用 ${WorkspaceFs.formatHumanSize(currentDetail.totalBytes)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = navigateUpOrBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if (currentDetail?.existsInList == true) {
                        IconButton(onClick = { actions.onOpenConversation(state.conversationId) }) {
                            Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = "打开会话")
                        }
                    }
                    Box {
                        IconButton(onClick = { showOverflowMenu = true }) {
                            Icon(Icons.Outlined.MoreVert, contentDescription = "更多")
                        }
                        DropdownMenu(
                            expanded = showOverflowMenu,
                            onDismissRequest = { showOverflowMenu = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text("工作区配额设置") },
                                leadingIcon = { Icon(Icons.Outlined.Tune, contentDescription = null) },
                                onClick = {
                                    showOverflowMenu = false
                                    actions.onOpenWorkspaceSettings()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("清空工作区文件") },
                                enabled = !busyAction && files.isNotEmpty(),
                                leadingIcon = { Icon(Icons.Outlined.DeleteSweep, contentDescription = null) },
                                onClick = {
                                    showOverflowMenu = false
                                    showClearWorkspaceDialog = true
                                },
                            )
                            if ((currentDetail?.toolImagesBytes ?: 0L) > 0L) {
                                DropdownMenuItem(
                                    text = { Text("清理工具读取图片") },
                                    enabled = !busyAction,
                                    leadingIcon = { Icon(Icons.Outlined.ImageNotSupported, contentDescription = null) },
                                    onClick = {
                                        showOverflowMenu = false
                                        showClearToolImagesDialog = true
                                    },
                                )
                            }
                            if (currentDetail != null && !currentDetail.isRhoAgent && currentDetail.existsInList) {
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = "删除此会话",
                                            color = MaterialTheme.colorScheme.error,
                                        )
                                    },
                                    enabled = !busyAction,
                                    leadingIcon = {
                                        Icon(
                                            Icons.Outlined.DeleteOutline,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.error,
                                        )
                                    },
                                    onClick = {
                                        showOverflowMenu = false
                                        showDeleteConversationDialog = true
                                    },
                                )
                            }
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (failed) {
                    item(key = "detail_retry") {
                        RetryFeedback("加载会话存储失败", onRetry = { attempt++ })
                    }
                }

                if (currentDetail == null) {
                    if (!failed) {
                        item(key = "detail_loading") {
                            Box(
                                modifier = Modifier
                                    .fillParentMaxWidth()
                                    .padding(vertical = 48.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                LoadingFeedback("正在加载会话文件…")
                            }
                        }
                    }
                    return@LazyColumn
                }

                item(key = "session_summary") {
                    SessionStorageSummaryCard(
                        item = currentDetail,
                        workspaceUsage = usage,
                        workspaceConfig = state.workspaceConfig,
                    )
                }

                item(key = "files_header") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "工作区文件（${usage.fileCount}）",
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Text(
                                    text = if (usage.fileCount == 0) {
                                        "当前占用 0 B"
                                    } else {
                                        "当前占用 ${WorkspaceFs.formatHumanSize(usage.totalBytes)}"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            FilledTonalButton(
                                enabled = !busyAction,
                                onClick = { importLauncher.launch(arrayOf("*/*")) },
                            ) {
                                Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.size(4.dp))
                                Text(if (busyAction) "处理中…" else "导入文件")
                            }
                        }

                        RhoReveal(visible = dirView.currentDir.isNotEmpty(), label = "detail_breadcrumbs") {
                            WorkspaceBreadcrumbBar(
                                currentDir = dirView.currentDir,
                                dirFileCount = dirView.totalFileCount,
                                dirBytes = dirView.totalBytes,
                                onNavigateDir = { currentDir = it },
                            )
                        }

                        RhoReveal(visible = dirView.entries.size > 1, label = "workspace_files_sort") {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                WorkspaceBrowserSort.entries.forEach { order ->
                                    FilterChip(
                                        selected = sortOrder == order,
                                        onClick = { sortOrder = order },
                                        label = { Text(order.label) },
                                    )
                                }
                            }
                        }
                    }
                }

                if (dirView.entries.isEmpty()) {
                    item(key = "empty_workspace") {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp, vertical = 28.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.FolderOpen,
                                    contentDescription = null,
                                    modifier = Modifier.size(32.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text("工作区暂无文件", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = if (currentDetail.isRhoAgent) {
                                        "rho agent 的记忆文件（memory/）、上传附件及工具生成的文件会保存在这里。"
                                    } else {
                                        "该会话上传的图片、文档或模型生成的文件会保存在此工作区中。"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                } else {
                    items(
                        items = dirView.entries,
                        key = { entry ->
                            when (entry) {
                                is WorkspaceBrowserEntry.Directory -> "d_${entry.relativePath}"
                                is WorkspaceBrowserEntry.FileItem -> "f_${entry.relativePath}"
                            }
                        },
                        contentType = { entry ->
                            if (entry is WorkspaceBrowserEntry.Directory) "dir" else "file"
                        },
                    ) { entry ->
                        when (entry) {
                            is WorkspaceBrowserEntry.Directory -> {
                                WorkspaceDirectoryRow(
                                    dir = entry,
                                    onClick = { currentDir = entry.relativePath },
                                    onDelete = { deleteEntryTarget = entry },
                                    modifier = rhoListItemModifier(),
                                )
                            }

                            is WorkspaceBrowserEntry.FileItem -> {
                                val info = entry.info
                                WorkspaceFileRow(
                                    info = info,
                                    localFile = remember(info.relativePath, state.workspaceRoot) {
                                        resolveWorkspaceLocalFile(state.workspaceRoot, info.relativePath)
                                    },
                                    onClick = { openFile(info) },
                                    onShare = {
                                        resolveWorkspaceLocalFile(state.workspaceRoot, info.relativePath)
                                            ?.let { shareWorkspaceFile(context, it, info.mimeType) }
                                    },
                                    onDelete = { deleteEntryTarget = entry },
                                    modifier = rhoListItemModifier(),
                                )
                            }
                        }
                    }
                }

                item(key = "bottom_spacer") {
                    Spacer(modifier = Modifier.height(12.dp))
                }
            }

            RefreshProgress(
                loading = (loading && currentDetail != null) || busyAction,
                modifier = Modifier.align(Alignment.TopCenter),
            )
        }
    }

    deleteEntryTarget?.let { target ->
        val isDir = target is WorkspaceBrowserEntry.Directory
        val message = when (target) {
            is WorkspaceBrowserEntry.Directory ->
                "确定要删除目录「${target.relativePath}」及其中的 ${target.fileCount} 个文件（共 ${WorkspaceFs.formatHumanSize(target.sizeBytes)}）吗？此操作不可撤销。"
            is WorkspaceBrowserEntry.FileItem ->
                "确定要从工作区删除「${target.relativePath}」（${WorkspaceFs.formatHumanSize(target.sizeBytes)}）吗？此操作不可撤销。"
        }
        AlertDialog(
            onDismissRequest = { deleteEntryTarget = null },
            title = { Text(if (isDir) "删除目录" else "删除文件") },
            text = { Text(message) },
            dismissButton = {
                TextButton(onClick = { deleteEntryTarget = null }) { Text("取消") }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val rel = target.relativePath
                        deleteEntryTarget = null
                        scope.launch {
                            busyAction = true
                            val ok = try {
                                actions.onDeleteFile(state.conversationId, rel)
                            } finally {
                                busyAction = false
                            }
                            attempt++
                            snackbarHostState.showSnackbar(
                                if (ok) "已删除「$rel」" else "删除失败，请重试"
                            )
                        }
                    },
                ) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
        )
    }

    if (showClearWorkspaceDialog && currentDetail != null) {
        AlertDialog(
            onDismissRequest = { if (!busyAction) showClearWorkspaceDialog = false },
            title = { Text("清空工作区文件") },
            text = {
                val base = "将删除该会话工作区内的全部 ${usage.fileCount} 个文件（共 ${WorkspaceFs.formatHumanSize(usage.totalBytes)}），对话文字记录会保留，但已删除的文件不可恢复。"
                val msg = if (currentDetail.isRhoAgent) {
                    "$base\n\n注意：rho agent 的工作区包含记忆文件（memory/），清空后记忆文件也会一并删除。"
                } else {
                    base
                }
                Text(msg)
            },
            dismissButton = {
                TextButton(enabled = !busyAction, onClick = { showClearWorkspaceDialog = false }) {
                    Text("取消")
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !busyAction,
                    onClick = {
                        showClearWorkspaceDialog = false
                        val freedBytes = usage.totalBytes
                        scope.launch {
                            busyAction = true
                            val count = try {
                                actions.onClearWorkspace(state.conversationId)
                            } finally {
                                busyAction = false
                            }
                            currentDir = ""
                            attempt++
                            snackbarHostState.showSnackbar(
                                "已清空 $count 个工作区文件（释放 ${WorkspaceFs.formatHumanSize(freedBytes)}）"
                            )
                        }
                    },
                ) {
                    Text("清空", color = MaterialTheme.colorScheme.error)
                }
            },
        )
    }

    if (showClearToolImagesDialog && currentDetail != null) {
        AlertDialog(
            onDismissRequest = { if (!busyAction) showClearToolImagesDialog = false },
            title = { Text("清理工具读取图片") },
            text = {
                Text(
                    "将删除该会话由工具（如 read_image）保存的 ${currentDetail.toolImagesFileCount} 张本地图片（共 ${WorkspaceFs.formatHumanSize(currentDetail.toolImagesBytes)}），不影响对话文本和工作区文件。",
                )
            },
            dismissButton = {
                TextButton(enabled = !busyAction, onClick = { showClearToolImagesDialog = false }) {
                    Text("取消")
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !busyAction,
                    onClick = {
                        showClearToolImagesDialog = false
                        val freed = currentDetail.toolImagesBytes
                        scope.launch {
                            busyAction = true
                            try {
                                actions.onClearToolImages(state.conversationId)
                            } finally {
                                busyAction = false
                            }
                            attempt++
                            snackbarHostState.showSnackbar("已清理工具读取图片（释放 ${WorkspaceFs.formatHumanSize(freed)}）")
                        }
                    },
                ) {
                    Text("清理", color = MaterialTheme.colorScheme.error)
                }
            },
        )
    }

    if (showDeleteConversationDialog && currentDetail != null) {
        AlertDialog(
            onDismissRequest = { showDeleteConversationDialog = false },
            title = { Text("删除此会话") },
            text = {
                Text(
                    "将永久删除「${currentDetail.title}」的全部对话记录、工作区文件和附件（共释放 ${WorkspaceFs.formatHumanSize(currentDetail.totalBytes)}），此操作不可恢复。",
                )
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConversationDialog = false }) { Text("取消") }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteConversationDialog = false
                        actions.onDeleteConversation(state.conversationId)
                        actions.onBack()
                    },
                ) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
        )
    }

    unsupportedDialog?.let { info ->
        AlertDialog(
            onDismissRequest = { unsupportedDialog = null },
            title = { Text(info.title) },
            text = { Text(info.message) },
            confirmButton = {
                TextButton(onClick = { unsupportedDialog = null }) { Text("知道了") }
            },
        )
    }

    imageViewer?.let { req ->
        ImageViewerDialog(
            request = req,
            onDismiss = { imageViewer = null },
        )
    }

    videoPlayerTarget?.let { (file, title) ->
        VideoPlayerDialog(
            file = file,
            title = title,
            onDismiss = { videoPlayerTarget = null },
        )
    }
}

@Composable
private fun SessionStorageSummaryCard(
    item: ConversationStorageItem,
    workspaceUsage: WorkspaceUsageStats,
    workspaceConfig: WorkspaceConfig,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SessionMetricCell(
                    label = "对话记录",
                    value = WorkspaceFs.formatHumanSize(item.messagesBytes),
                    sub = "${item.messageCount} 条消息",
                    modifier = Modifier.weight(1f),
                )
                SessionMetricCell(
                    label = "工作区文件",
                    value = WorkspaceFs.formatHumanSize(workspaceUsage.totalBytes),
                    sub = "${workspaceUsage.fileCount} 个文件",
                    modifier = Modifier.weight(1f),
                )
                val extraBytes = item.legacyAttachmentsBytes + item.toolImagesBytes
                val extraCount = item.legacyAttachmentsFileCount + item.toolImagesFileCount
                SessionMetricCell(
                    label = "附件与图片",
                    value = WorkspaceFs.formatHumanSize(extraBytes),
                    sub = if (extraCount > 0) "$extraCount 个文件" else "无额外文件",
                    modifier = Modifier.weight(1f),
                )
            }

            HorizontalDivider()

            WorkspaceUsageHintBanner(
                usedBytes = workspaceUsage.totalBytes,
                fileCount = workspaceUsage.fileCount,
                config = workspaceConfig,
            )
        }
    }
}

@Composable
private fun SessionMetricCell(
    label: String,
    value: String,
    sub: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
        Text(
            text = sub,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
