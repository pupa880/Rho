package app.rho.ui.screens.storage

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.rho.core.model.AttachmentImportResult
import app.rho.core.model.ConversationStorageItem
import app.rho.core.model.WorkspaceDirectoryView
import app.rho.core.model.WorkspaceBrowserEntry
import app.rho.core.model.WorkspaceBrowserSort
import app.rho.core.model.WorkspaceConfig
import app.rho.core.model.WorkspaceUsageStats
import app.rho.core.model.formatHumanSize
import app.rho.ui.components.RhoDangerMenuItem
import app.rho.ui.components.RhoMenuIcon
import app.rho.ui.components.WorkspaceBreadcrumbBar
import app.rho.ui.components.WorkspaceUsageHintBanner
import app.rho.ui.icons.RhoIcons
import app.rho.ui.motion.RhoReveal
import app.rho.ui.theme.RhoIconSize

internal data class ConversationStorageOverflowActions(
    val onOpenWorkspaceSettings: () -> Unit,
    val onRequestClearWorkspace: () -> Unit,
    val onRequestClearToolImages: () -> Unit,
    val onRequestDeleteConversation: () -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ConversationStorageTopBar(
    detail: ConversationStorageItem?,
    busyAction: Boolean,
    hasFiles: Boolean,
    onBack: () -> Unit,
    onOpenConversation: () -> Unit,
    overflowActions: ConversationStorageOverflowActions,
) {
    var showOverflowMenu by remember { mutableStateOf(false) }

    TopAppBar(
        title = {
            Column {
                Text(
                    text = detail?.title ?: "会话工作区",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (detail != null) {
                    Text(
                        text = "共占用 ${formatHumanSize(detail.totalBytes)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
        },
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(RhoIcons.Back, contentDescription = "返回")
            }
        },
        actions = {
            if (detail?.existsInList == true) {
                IconButton(onClick = onOpenConversation) {
                    Icon(RhoIcons.OpenInNew, contentDescription = "打开会话")
                }
            }
            Box {
                IconButton(onClick = { showOverflowMenu = true }) {
                    Icon(RhoIcons.MoreVert, contentDescription = "更多")
                }
                DropdownMenu(
                    expanded = showOverflowMenu,
                    onDismissRequest = { showOverflowMenu = false },
                ) {
                    DropdownMenuItem(
                        text = { Text("工作区配额设置") },
                        leadingIcon = { RhoMenuIcon(RhoIcons.Tune) },
                        onClick = {
                            showOverflowMenu = false
                            overflowActions.onOpenWorkspaceSettings()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("清空工作区文件") },
                        enabled = !busyAction && hasFiles,
                        leadingIcon = { RhoMenuIcon(RhoIcons.CleanSweep) },
                        onClick = {
                            showOverflowMenu = false
                            overflowActions.onRequestClearWorkspace()
                        },
                    )
                    if ((detail?.toolImagesBytes ?: 0L) > 0L) {
                        DropdownMenuItem(
                            text = { Text("清理工具读取图片") },
                            enabled = !busyAction,
                            leadingIcon = { RhoMenuIcon(RhoIcons.BrokenImage) },
                            onClick = {
                                showOverflowMenu = false
                                overflowActions.onRequestClearToolImages()
                            },
                        )
                    }
                    if (detail != null && !detail.isRhoAgent && detail.existsInList) {
                        RhoDangerMenuItem(
                            text = "删除此会话",
                            enabled = !busyAction,
                            onClick = {
                                showOverflowMenu = false
                                overflowActions.onRequestDeleteConversation()
                            },
                        )
                    }
                }
            }
        },
    )
}

@Composable
internal fun ConversationStorageFilesHeader(
    usage: WorkspaceUsageStats,
    dirView: WorkspaceDirectoryView,
    sortOrder: WorkspaceBrowserSort,
    busyAction: Boolean,
    onImportClick: () -> Unit,
    onNavigateDir: (String) -> Unit,
    onSortOrderChange: (WorkspaceBrowserSort) -> Unit,
) {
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
                        "当前占用 ${formatHumanSize(usage.totalBytes)}"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            FilledTonalButton(
                enabled = !busyAction,
                onClick = onImportClick,
            ) {
                Icon(RhoIcons.Add, contentDescription = null, modifier = Modifier.size(RhoIconSize.md))
                Spacer(modifier = Modifier.size(4.dp))
                Text(if (busyAction) "处理中…" else "导入文件")
            }
        }

        RhoReveal(visible = dirView.currentDir.isNotEmpty(), label = "detail_breadcrumbs") {
            WorkspaceBreadcrumbBar(
                currentDir = dirView.currentDir,
                dirFileCount = dirView.totalFileCount,
                dirBytes = dirView.totalBytes,
                onNavigateDir = onNavigateDir,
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
                        onClick = { onSortOrderChange(order) },
                        label = { Text(order.label) },
                    )
                }
            }
        }
    }
}

@Composable
internal fun EmptyWorkspaceCard(isRhoAgent: Boolean) {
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
                imageVector = RhoIcons.FolderOpen,
                contentDescription = null,
                modifier = Modifier.size(32.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text("工作区暂无文件", style = MaterialTheme.typography.titleSmall)
            Text(
                text = if (isRhoAgent) {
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

@Composable
internal fun SessionStorageSummaryCard(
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
                    value = formatHumanSize(item.messagesBytes),
                    sub = "${item.messageCount} 条消息",
                    modifier = Modifier.weight(1f),
                )
                SessionMetricCell(
                    label = "工作区文件",
                    value = formatHumanSize(workspaceUsage.totalBytes),
                    sub = "${workspaceUsage.fileCount} 个文件",
                    modifier = Modifier.weight(1f),
                )
                val extraBytes = item.legacyAttachmentsBytes + item.toolImagesBytes
                val extraCount = item.legacyAttachmentsFileCount + item.toolImagesFileCount
                SessionMetricCell(
                    label = "附件与图片",
                    value = formatHumanSize(extraBytes),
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

@Composable
internal fun DeleteWorkspaceEntryDialog(
    target: WorkspaceBrowserEntry,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val isDir = target is WorkspaceBrowserEntry.Directory
    val message = when (target) {
        is WorkspaceBrowserEntry.Directory ->
            "确定要删除目录「${target.relativePath}」及其中的 ${target.fileCount} 个文件（共 ${formatHumanSize(target.sizeBytes)}）吗？此操作不可撤销。"
        is WorkspaceBrowserEntry.FileItem ->
            "确定要从工作区删除「${target.relativePath}」（${formatHumanSize(target.sizeBytes)}）吗？此操作不可撤销。"
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isDir) "删除目录" else "删除文件") },
        text = { Text(message) },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text("删除", color = MaterialTheme.colorScheme.error)
            }
        },
    )
}

@Composable
internal fun ClearWorkspaceDialog(
    usage: WorkspaceUsageStats,
    isRhoAgent: Boolean,
    busyAction: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!busyAction) onDismiss() },
        title = { Text("清空工作区文件") },
        text = {
            val base = "将删除该会话工作区内的全部 ${usage.fileCount} 个文件（共 ${formatHumanSize(usage.totalBytes)}），对话文字记录会保留，但已删除的文件不可恢复。"
            val msg = if (isRhoAgent) {
                "$base\n\n注意：rho agent 的工作区包含记忆文件（memory/），清空后记忆文件也会一并删除。"
            } else {
                base
            }
            Text(msg)
        },
        dismissButton = {
            TextButton(enabled = !busyAction, onClick = onDismiss) {
                Text("取消")
            }
        },
        confirmButton = {
            TextButton(enabled = !busyAction, onClick = onConfirm) {
                Text("清空", color = MaterialTheme.colorScheme.error)
            }
        },
    )
}

@Composable
internal fun ClearToolImagesDialog(
    fileCount: Int,
    bytes: Long,
    busyAction: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!busyAction) onDismiss() },
        title = { Text("清理工具读取图片") },
        text = {
            Text(
                "将删除该会话由工具（如 read_image）保存的 $fileCount 张本地图片（共 ${formatHumanSize(bytes)}），不影响对话文本和工作区文件。",
            )
        },
        dismissButton = {
            TextButton(enabled = !busyAction, onClick = onDismiss) {
                Text("取消")
            }
        },
        confirmButton = {
            TextButton(enabled = !busyAction, onClick = onConfirm) {
                Text("清理", color = MaterialTheme.colorScheme.error)
            }
        },
    )
}

@Composable
internal fun DeleteConversationDialog(
    title: String,
    totalBytes: Long,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("删除此会话") },
        text = {
            Text(
                "将永久删除「$title」的全部对话记录、工作区文件和附件（共释放 ${formatHumanSize(totalBytes)}），此操作不可恢复。",
            )
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text("删除", color = MaterialTheme.colorScheme.error)
            }
        },
    )
}

@Composable
internal fun UnsupportedImportDialog(
    info: AttachmentImportResult.Unsupported,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(info.title) },
        text = { Text(info.message) },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("知道了") }
        },
    )
}
