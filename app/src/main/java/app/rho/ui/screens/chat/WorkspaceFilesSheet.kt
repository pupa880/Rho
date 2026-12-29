package app.rho.ui.screens.chat

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Videocam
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import app.rho.core.protocol.WorkspaceFileInfo
import app.rho.core.protocol.WorkspaceFs
import app.rho.core.protocol.WorkspaceUsageStats
import app.rho.ui.components.ImageViewerDialog
import app.rho.ui.components.ImageViewerItem
import app.rho.ui.components.ImageViewerRequest
import app.rho.ui.components.LoadingFeedback
import app.rho.ui.components.VideoPlayerDialog
import app.rho.ui.data.AttachmentImportResult
import app.rho.ui.motion.RhoStateContent
import app.rho.ui.motion.rhoListItemModifier
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val MAX_PREVIEW_TEXT_BYTES = 512L * 1024L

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
    var deleteTarget by remember { mutableStateOf<WorkspaceFileInfo?>(null) }
    var imageViewer by remember { mutableStateOf<ImageViewerRequest?>(null) }
    var videoPlayerTarget by remember { mutableStateOf<Pair<File, String>?>(null) }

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

    fun resolveLocalFile(info: WorkspaceFileInfo): File? {
        val root = workspaceRoot ?: return null
        return runCatching { WorkspaceFs(root).resolve(info.relativePath) }
            .getOrNull()
            ?.takeIf { it.isFile }
    }

    fun shareFile(file: File, mimeType: String) {
        runCatching {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mimeType.ifBlank { "*/*" }
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, "分享工作区文件"))
        }
    }

    fun openFile(info: WorkspaceFileInfo) {
        val file = resolveLocalFile(info) ?: return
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
            isPreviewableText(mime, file.extension) && file.length() <= MAX_PREVIEW_TEXT_BYTES && onOpenCodeViewer != null -> {
                scope.launch {
                    val text = withContext(Dispatchers.IO) {
                        runCatching { WorkspaceFs.decodeUtf8OrThrow(file.readBytes(), info.name) }.getOrNull()
                    }
                    if (text != null) {
                        onDismiss()
                        onOpenCodeViewer(text, file.extension.ifBlank { "text" })
                    } else {
                        shareFile(file, info.mimeType)
                    }
                }
            }
            else -> shareFile(file, info.mimeType)
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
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
                        items(files, key = { it.relativePath }) { info ->
                            WorkspaceFileRow(
                                info = info,
                                localFile = remember(info.relativePath, workspaceRoot) { resolveLocalFile(info) },
                                onClick = { openFile(info) },
                                onShare = {
                                    resolveLocalFile(info)?.let { shareFile(it, info.mimeType) }
                                },
                                onDelete = { deleteTarget = info },
                                modifier = rhoListItemModifier(),
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("删除文件") },
            text = { Text("确定要从当前会话工作区删除「${target.relativePath}」吗？") },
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

@Composable
private fun WorkspaceFileRow(
    info: WorkspaceFileInfo,
    localFile: File?,
    onClick: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val mime = info.mimeType.lowercase()
    val dateText = remember(info.lastModifiedMs) {
        SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(info.lastModifiedMs))
    }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (mime.startsWith("image/") && localFile != null) {
                AsyncImage(
                    model = remember(context, localFile.absolutePath, info.lastModifiedMs) {
                        ImageRequest.Builder(context).data(localFile).size(120, 120).build()
                    },
                    contentDescription = info.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = when {
                            mime.startsWith("image/") -> Icons.Outlined.Image
                            mime.startsWith("video/") -> Icons.Outlined.Videocam
                            mime.startsWith("audio/") -> Icons.Outlined.AudioFile
                            mime == "application/pdf" -> Icons.Outlined.PictureAsPdf
                            mime.contains("zip") || mime.contains("gzip") -> Icons.Outlined.Archive
                            mime.startsWith("text/") || mime.contains("json") || mime.contains("xml") -> Icons.Outlined.Description
                            else -> Icons.Outlined.InsertDriveFile
                        },
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = info.relativePath,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${WorkspaceFs.formatHumanSize(info.sizeBytes)} · $dateText",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }

            IconButton(onClick = onShare) {
                Icon(
                    imageVector = Icons.Outlined.Share,
                    contentDescription = "分享",
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = onDelete) {
                Icon(
                    imageVector = Icons.Outlined.Delete,
                    contentDescription = "删除",
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun isPreviewableText(mime: String, ext: String): Boolean {
    if (mime.startsWith("text/")) return true
    if (mime in setOf("application/json", "application/xml", "application/yaml", "application/javascript", "application/typescript")) {
        return true
    }
    return ext.lowercase() in setOf(
        "txt", "md", "json", "jsonl", "csv", "tsv", "xml", "html", "css", "js", "ts",
        "kt", "java", "py", "sh", "sql", "yaml", "yml", "toml", "ini", "log", "svg",
    )
}
