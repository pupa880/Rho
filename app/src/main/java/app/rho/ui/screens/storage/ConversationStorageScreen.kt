package app.rho.ui.screens.storage

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.unit.dp
import app.rho.core.model.AttachmentImportResult
import app.rho.core.model.ConversationStorageItem
import app.rho.core.model.WorkspaceBrowserEntry
import app.rho.core.model.WorkspaceBrowserSort
import app.rho.core.model.WorkspaceBrowserSupport
import app.rho.core.model.WorkspaceConfig
import app.rho.core.model.WorkspaceFileInfo
import app.rho.core.model.WorkspaceUsageStats
import app.rho.core.model.decodeStrictUtf8OrNull
import app.rho.core.model.formatHumanSize
import app.rho.ui.components.ImageViewerDialog
import app.rho.ui.components.ImageViewerItem
import app.rho.ui.components.ImageViewerRequest
import app.rho.ui.components.LoadingFeedback
import app.rho.ui.components.RefreshProgress
import app.rho.ui.components.RetryFeedback
import app.rho.ui.components.VideoPlayerDialog
import app.rho.ui.components.WORKSPACE_MAX_PREVIEW_TEXT_BYTES
import app.rho.ui.components.WorkspaceDirectoryRow
import app.rho.ui.components.WorkspaceFileRow
import app.rho.ui.components.isPreviewableWorkspaceText
import app.rho.ui.components.resolveWorkspaceLocalFile
import app.rho.ui.components.shareWorkspaceFile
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
                        runCatching { decodeStrictUtf8OrNull(file.readBytes()) }.getOrNull()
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
            ConversationStorageTopBar(
                detail = currentDetail,
                busyAction = busyAction,
                hasFiles = files.isNotEmpty(),
                onBack = navigateUpOrBack,
                onOpenConversation = { actions.onOpenConversation(state.conversationId) },
                overflowActions = ConversationStorageOverflowActions(
                    onOpenWorkspaceSettings = actions.onOpenWorkspaceSettings,
                    onRequestClearWorkspace = { showClearWorkspaceDialog = true },
                    onRequestClearToolImages = { showClearToolImagesDialog = true },
                    onRequestDeleteConversation = { showDeleteConversationDialog = true },
                ),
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
                    ConversationStorageFilesHeader(
                        usage = usage,
                        dirView = dirView,
                        sortOrder = sortOrder,
                        busyAction = busyAction,
                        onImportClick = { importLauncher.launch(arrayOf("*/*")) },
                        onNavigateDir = { currentDir = it },
                        onSortOrderChange = { sortOrder = it },
                    )
                }

                if (dirView.entries.isEmpty()) {
                    item(key = "empty_workspace") {
                        EmptyWorkspaceCard(isRhoAgent = currentDetail.isRhoAgent)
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
        DeleteWorkspaceEntryDialog(
            target = target,
            onConfirm = {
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
                    snackbarHostState.showSnackbar(if (ok) "已删除「$rel」" else "删除失败，请重试")
                }
            },
            onDismiss = { deleteEntryTarget = null },
        )
    }

    if (showClearWorkspaceDialog && currentDetail != null) {
        ClearWorkspaceDialog(
            usage = usage,
            isRhoAgent = currentDetail.isRhoAgent,
            busyAction = busyAction,
            onConfirm = {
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
                        "已清空 $count 个工作区文件（释放 ${formatHumanSize(freedBytes)}）",
                    )
                }
            },
            onDismiss = { showClearWorkspaceDialog = false },
        )
    }

    if (showClearToolImagesDialog && currentDetail != null) {
        ClearToolImagesDialog(
            fileCount = currentDetail.toolImagesFileCount,
            bytes = currentDetail.toolImagesBytes,
            busyAction = busyAction,
            onConfirm = {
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
                    snackbarHostState.showSnackbar("已清理工具读取图片（释放 ${formatHumanSize(freed)}）")
                }
            },
            onDismiss = { showClearToolImagesDialog = false },
        )
    }

    if (showDeleteConversationDialog && currentDetail != null) {
        DeleteConversationDialog(
            title = currentDetail.title,
            totalBytes = currentDetail.totalBytes,
            onConfirm = {
                showDeleteConversationDialog = false
                actions.onDeleteConversation(state.conversationId)
                actions.onBack()
            },
            onDismiss = { showDeleteConversationDialog = false },
        )
    }

    unsupportedDialog?.let { info ->
        UnsupportedImportDialog(
            info = info,
            onDismiss = { unsupportedDialog = null },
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
