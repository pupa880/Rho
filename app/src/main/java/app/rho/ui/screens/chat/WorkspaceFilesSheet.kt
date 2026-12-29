package app.rho.ui.screens.chat

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.rho.core.data.WorkspaceBrowserEntry
import app.rho.core.data.WorkspaceBrowserSort
import app.rho.core.data.WorkspaceBrowserSupport
import app.rho.core.protocol.WorkspaceFileInfo
import app.rho.core.protocol.WorkspaceFs
import app.rho.core.protocol.WorkspaceUsageStats
import app.rho.ui.components.ImageViewerDialog
import app.rho.ui.components.ImageViewerItem
import app.rho.ui.components.ImageViewerRequest
import app.rho.ui.components.LoadingFeedback
import app.rho.ui.components.VideoPlayerDialog
import app.rho.ui.components.WORKSPACE_MAX_PREVIEW_TEXT_BYTES
import app.rho.ui.components.WorkspaceBreadcrumbBar
import app.rho.ui.components.WorkspaceDirectoryRow
import app.rho.ui.components.WorkspaceFileRow
import app.rho.ui.components.isPreviewableWorkspaceText
import app.rho.ui.components.resolveWorkspaceLocalFile
import app.rho.ui.components.shareWorkspaceFile
import app.rho.ui.data.AttachmentImportResult
import app.rho.ui.motion.RhoReveal
import app.rho.ui.motion.RhoStateContent
import app.rho.ui.motion.rhoListItemModifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WorkspaceFilesSheet(
    workspaceRoot: File?,
    onListFiles: suspend () -> Pair<List<WorkspaceFileInfo>, WorkspaceUsageStats>,
    onImportFile: suspend (Uri) -> AttachmentImportResult,
    onDeleteFile: suspend (String) -> Boolean,
    onOpenCodeViewer: ((code: String, language: String) -> Unit)?,
    onImportError: (AttachmentImportResult.Unsupported) -> Unit,
    onOpenWorkspaceSettings: (() -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var loading by remember { mutableStateOf(true) }
    var busyImporting by remember { mutableStateOf(false) }
    var files by remember { mutableStateOf<List<WorkspaceFileInfo>>(emptyList()) }
    var usage by remember { mutableStateOf(WorkspaceUsageStats(0, 0L)) }
    var currentDir by remember(workspaceRoot?.absolutePath) { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<WorkspaceBrowserEntry?>(null) }
    var imageViewer by remember { mutableStateOf<ImageViewerRequest?>(null) }
    var videoPlayerTarget by remember { mutableStateOf<Pair<File, String>?>(null) }

    val dirView = remember(files, currentDir) {
        WorkspaceBrowserSupport.buildDirectoryView(
            allFiles = files,
            requestedDir = currentDir,
            sort = WorkspaceBrowserSort.NAME_ASC,
        )
    }

    LaunchedEffect(dirView.currentDir) {
        if (currentDir != dirView.currentDir) {
            currentDir = dirView.currentDir
        }
    }

    suspend fun reload() {
        loading = true
        val (nextFiles, nextUsage) = onListFiles()
        files = nextFiles
        usage = nextUsage
        loading = false
    }

    LaunchedEffect(workspaceRoot?.absolutePath) {
        reload()
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            busyImporting = true
            try {
                when (val result = onImportFile(uri)) {
                    is AttachmentImportResult.Success -> reload()
                    is AttachmentImportResult.Unsupported -> onImportError(result)
                }
            } finally {
                busyImporting = false
            }
        }
    }

    fun openFile(info: WorkspaceFileInfo) {
        val file = resolveWorkspaceLocalFile(workspaceRoot, info.relativePath) ?: return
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
                file.length() <= WORKSPACE_MAX_PREVIEW_TEXT_BYTES &&
                onOpenCodeViewer != null -> {
                scope.launch {
                    val text = withContext(Dispatchers.IO) {
                        runCatching { WorkspaceFs.decodeUtf8OrThrow(file.readBytes(), info.name) }.getOrNull()
                    }
                    if (text != null) {
                        onDismiss()
                        onOpenCodeViewer(text, file.extension.ifBlank { "text" })
                    } else {
                        shareWorkspaceFile(context, file, info.mimeType)
                    }
                }
            }
            else -> shareWorkspaceFile(context, file, info.mimeType)
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        BackHandler(enabled = dirView.currentDir.isNotEmpty()) {
            currentDir = WorkspaceBrowserSupport.parentDirOf(dirView.currentDir)
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("会话工作区", style = MaterialTheme.typography.titleMedium)
                    val summary = if (usage.fileCount == 0) {
                        "暂无文件"
                    } else {
                        "${usage.fileCount} 个文件 · ${WorkspaceFs.formatHumanSize(usage.totalBytes)}"
                    }
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (onOpenWorkspaceSettings != null) {
                        IconButton(
                            onClick = {
                                onDismiss()
                                onOpenWorkspaceSettings()
                            },
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Settings,
                                contentDescription = "工作区设置",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    FilledTonalButton(
                        enabled = !busyImporting,
                        onClick = { importLauncher.launch(arrayOf("*/*")) },
                    ) {
                        Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.size(4.dp))
                        Text(if (busyImporting) "导入中…" else "导入文件")
                    }
                }
            }

            RhoReveal(visible = !loading && dirView.currentDir.isNotEmpty(), label = "sheet_breadcrumbs") {
                WorkspaceBreadcrumbBar(
                    currentDir = dirView.currentDir,
                    dirFileCount = dirView.totalFileCount,
                    dirBytes = dirView.totalBytes,
                    onNavigateDir = { currentDir = it },
                )
            }

            val sheetBodyState = when {
                loading -> 0
                files.isEmpty() -> 1
                else -> 2
            }
            RhoStateContent(
                targetState = sheetBodyState,
                label = "workspace_files_body",
            ) { bodyState ->
                when (bodyState) {
                    0 -> Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 28.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        LoadingFeedback("正在加载工作区文件…", immediate = true)
                    }

                    1 -> Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 18.dp, vertical = 24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.FolderOpen,
                                contentDescription = null,
                                modifier = Modifier.size(32.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = "工作区为空",
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Text(
                                text = "你上传的图片、文档或模型生成的文件都会保存在当前会话的工作目录中。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    else -> LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 420.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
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
                                        onDelete = { deleteTarget = entry },
                                        modifier = rhoListItemModifier(),
                                    )
                                }

                                is WorkspaceBrowserEntry.FileItem -> {
                                    val info = entry.info
                                    WorkspaceFileRow(
                                        info = info,
                                        localFile = remember(info.relativePath, workspaceRoot) {
                                            resolveWorkspaceLocalFile(workspaceRoot, info.relativePath)
                                        },
                                        onClick = { openFile(info) },
                                        onShare = {
                                            resolveWorkspaceLocalFile(workspaceRoot, info.relativePath)
                                                ?.let { shareWorkspaceFile(context, it, info.mimeType) }
                                        },
                                        onDelete = { deleteTarget = entry },
                                        modifier = rhoListItemModifier(),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }

    deleteTarget?.let { target ->
        val isDir = target is WorkspaceBrowserEntry.Directory
        val message = when (target) {
            is WorkspaceBrowserEntry.Directory ->
                "确定要删除目录「${target.relativePath}」及其中的 ${target.fileCount} 个文件（共 ${WorkspaceFs.formatHumanSize(target.sizeBytes)}）吗？"
            is WorkspaceBrowserEntry.FileItem ->
                "确定要从当前会话工作区删除「${target.relativePath}」吗？"
        }
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text(if (isDir) "删除目录" else "删除文件") },
            text = { Text(message) },
            confirmButton = {
                TextButton(
                    onClick = {
                        val rel = target.relativePath
                        deleteTarget = null
                        scope.launch {
                            onDeleteFile(rel)
                            reload()
                        }
                    },
                ) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) {
                    Text("取消")
                }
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
