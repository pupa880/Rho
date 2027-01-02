package app.rho.ui.screens.storage

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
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
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import app.rho.core.data.ConversationStorageItem
import app.rho.core.data.OrphanPruneResult
import app.rho.core.data.StorageUsageSnapshot
import app.rho.core.protocol.workspace.WorkspaceFs
import app.rho.ui.components.LoadingFeedback
import app.rho.ui.components.RefreshProgress
import app.rho.ui.components.RetryFeedback
import app.rho.ui.components.RhoMenuIcon
import app.rho.ui.icons.RhoIcons
import app.rho.ui.motion.RhoMotion
import app.rho.ui.motion.rememberOverlayTransitionSettled
import app.rho.ui.motion.rhoListItemModifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private enum class StorageSortOrder(val label: String) {
    TOTAL_DESC("按总占用"),
    WORKSPACE_DESC("按工作区"),
    RECENT_DESC("按最近活跃"),
}

@Immutable
data class StorageUsageUiState(
    val storageRevision: Long,
    val conversationCount: Int,
)

@Immutable
data class StorageUsageActions(
    val onScanStorage: suspend () -> StorageUsageSnapshot,
    val onClearCaches: suspend () -> Long,
    val onPruneOrphans: suspend () -> OrphanPruneResult,
    val onOpenConversationStorage: (String) -> Unit,
    val onOpenWorkspaceSettings: () -> Unit,
    val onBack: () -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StorageUsageScreen(
    state: StorageUsageUiState,
    actions: StorageUsageActions,
) {
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val transitionSettled = rememberOverlayTransitionSettled()

    var snapshot by remember { mutableStateOf<StorageUsageSnapshot?>(null, referentialEqualityPolicy()) }
    var refreshing by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    var sortOrder by remember { mutableStateOf(StorageSortOrder.TOTAL_DESC) }
    var showOverflowMenu by remember { mutableStateOf(false) }
    var showClearCacheDialog by remember { mutableStateOf(false) }
    var showPruneOrphansDialog by remember { mutableStateOf(false) }
    var busyCleaning by remember { mutableStateOf(false) }

    LaunchedEffect(state.storageRevision, state.conversationCount, attempt, transitionSettled) {
        if (!transitionSettled && snapshot == null) return@LaunchedEffect
        refreshing = true
        failed = false
        try {
            snapshot = actions.onScanStorage()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
        refreshing = false
    }

    val currentSnapshot = snapshot
    val contentAlpha = animateFloatAsState(
        targetValue = if (currentSnapshot == null) 0f else if (refreshing || failed) 0.72f else 1f,
        animationSpec = tween(durationMillis = RhoMotion.SHORT_MS, easing = RhoMotion.StandardEasing),
        label = "storage_refresh_alpha",
    )

    val sortedConversations = remember(currentSnapshot, sortOrder) {
        val list = currentSnapshot?.conversations.orEmpty()
        when (sortOrder) {
            StorageSortOrder.TOTAL_DESC -> list.sortedWith(
                compareByDescending<ConversationStorageItem> { it.totalBytes }
                    .thenByDescending { it.updatedAt }
            )
            StorageSortOrder.WORKSPACE_DESC -> list.sortedWith(
                compareByDescending<ConversationStorageItem> { it.workspaceBytes }
                    .thenByDescending { it.totalBytes }
                    .thenByDescending { it.updatedAt }
            )
            StorageSortOrder.RECENT_DESC -> list.sortedWith(
                compareByDescending<ConversationStorageItem> { it.updatedAt }
                    .thenByDescending { it.totalBytes }
            )
        }
    }

    val maxConversationBytes = remember(sortedConversations) {
        sortedConversations.maxOfOrNull { it.totalBytes }?.coerceAtLeast(1L) ?: 1L
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("会话文件管理") },
                navigationIcon = {
                    IconButton(onClick = actions.onBack) {
                        Icon(RhoIcons.Back, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(
                        enabled = !refreshing && !busyCleaning,
                        onClick = { attempt++ },
                    ) {
                        Icon(RhoIcons.Refresh, contentDescription = "重新统计")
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
                                    actions.onOpenWorkspaceSettings()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("清理应用缓存") },
                                enabled = !busyCleaning && (currentSnapshot?.cacheBytes ?: 0L) > 0L,
                                leadingIcon = { RhoMenuIcon(RhoIcons.CleanSweep) },
                                onClick = {
                                    showOverflowMenu = false
                                    showClearCacheDialog = true
                                },
                            )
                            if ((currentSnapshot?.orphanBytes ?: 0L) > 0L) {
                                DropdownMenuItem(
                                    text = { Text("清理残留文件") },
                                    enabled = !busyCleaning,
                                    leadingIcon = { RhoMenuIcon(RhoIcons.CleanSweep) },
                                    onClick = {
                                        showOverflowMenu = false
                                        showPruneOrphansDialog = true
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
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (failed) {
                    item(key = "storage_retry") {
                        RetryFeedback("存储统计失败", onRetry = { attempt++ })
                    }
                }

                if (currentSnapshot == null) {
                    if (!failed) {
                        item(key = "storage_loading") {
                            Box(
                                modifier = Modifier
                                    .fillParentMaxWidth()
                                    .padding(vertical = 48.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                LoadingFeedback("正在统计存储占用…")
                            }
                        }
                    }
                    return@LazyColumn
                }

                item(key = "overview_card") {
                    Box(modifier = Modifier.graphicsLayer { alpha = contentAlpha.value }) {
                        StorageOverviewCard(
                            snapshot = currentSnapshot,
                            busyCleaning = busyCleaning,
                            onRequestClearCaches = { showClearCacheDialog = true },
                            onRequestPruneOrphans = { showPruneOrphansDialog = true },
                        )
                    }
                }

                item(key = "sessions_header") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "各会话占用（${sortedConversations.size}）",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "点击管理工作区文件",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            StorageSortOrder.entries.forEach { order ->
                                FilterChip(
                                    selected = sortOrder == order,
                                    onClick = { sortOrder = order },
                                    label = { Text(order.label) },
                                )
                            }
                        }
                    }
                }

                if (sortedConversations.isEmpty()) {
                    item(key = "empty_sessions") {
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
                                Text("暂无会话记录", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = "开始对话或上传文件后，这里会展示每个会话占用的存储空间。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                } else {
                    items(
                        items = sortedConversations,
                        key = { "conv_${it.conversationId}" },
                        contentType = { "conversation_storage_row" },
                    ) { item ->
                        ConversationStorageRow(
                            item = item,
                            totalConversationsBytes = currentSnapshot.conversationsTotalBytes,
                            maxConversationBytes = maxConversationBytes,
                            onClick = { actions.onOpenConversationStorage(item.conversationId) },
                            modifier = rhoListItemModifier(),
                        )
                    }
                }

                item(key = "bottom_spacer") {
                    Spacer(modifier = Modifier.height(12.dp))
                }
            }

            RefreshProgress(
                loading = (refreshing && currentSnapshot != null) || busyCleaning,
                modifier = Modifier.align(Alignment.TopCenter),
            )
        }
    }

    if (showClearCacheDialog && currentSnapshot != null) {
        val breakdown = buildList {
            if (currentSnapshot.imageCacheBytes > 0L) add("图片缓存 ${WorkspaceFs.formatHumanSize(currentSnapshot.imageCacheBytes)}")
            if (currentSnapshot.widgetSnapshotCacheBytes > 0L) add("组件快照 ${WorkspaceFs.formatHumanSize(currentSnapshot.widgetSnapshotCacheBytes)}")
            if (currentSnapshot.connectorCacheBytes > 0L) add("连接器缓存 ${WorkspaceFs.formatHumanSize(currentSnapshot.connectorCacheBytes)}")
            if (currentSnapshot.otherCacheBytes > 0L) add("其他临时缓存 ${WorkspaceFs.formatHumanSize(currentSnapshot.otherCacheBytes)}")
        }.joinToString(" · ")
        AlertDialog(
            onDismissRequest = { if (!busyCleaning) showClearCacheDialog = false },
            title = { Text("清理应用缓存") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "将清理共约 ${WorkspaceFs.formatHumanSize(currentSnapshot.cacheBytes)} 的可重建缓存，不会删除任何会话记录、工作区文件或登录态。",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (breakdown.isNotEmpty()) {
                        Text(
                            text = breakdown,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            dismissButton = {
                TextButton(enabled = !busyCleaning, onClick = { showClearCacheDialog = false }) {
                    Text("取消")
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !busyCleaning,
                    onClick = {
                        showClearCacheDialog = false
                        busyCleaning = true
                        scope.launch {
                            val message = try {
                                val freed = actions.onClearCaches()
                                if (freed > 0L) "已清理缓存，释放约 ${WorkspaceFs.formatHumanSize(freed)}"
                                else "缓存已清空"
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                "清理缓存失败，请重试"
                            } finally {
                                busyCleaning = false
                            }
                            attempt++
                            snackbarHostState.showSnackbar(message)
                        }
                    },
                ) {
                    Text("清理")
                }
            },
        )
    }

    if (showPruneOrphansDialog && currentSnapshot != null) {
        AlertDialog(
            onDismissRequest = { if (!busyCleaning) showPruneOrphansDialog = false },
            title = { Text("清理残留文件") },
            text = {
                Text(
                    text = "检测到 ${currentSnapshot.orphanFileCount} 个未关联到现有会话的残留文件（共 ${WorkspaceFs.formatHumanSize(currentSnapshot.orphanBytes)}），清理后可立即释放空间，不影响当前所有会话。",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            dismissButton = {
                TextButton(enabled = !busyCleaning, onClick = { showPruneOrphansDialog = false }) {
                    Text("取消")
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !busyCleaning,
                    onClick = {
                        showPruneOrphansDialog = false
                        busyCleaning = true
                        scope.launch {
                            val message = try {
                                val res = actions.onPruneOrphans()
                                if (res.freedBytes > 0L || res.deletedDirCount > 0) {
                                    "已清理 ${res.deletedFileCount} 个残留文件，释放 ${WorkspaceFs.formatHumanSize(res.freedBytes)}"
                                } else {
                                    "没有需要清理的残留文件"
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                "清理残留失败，请重试"
                            } finally {
                                busyCleaning = false
                            }
                            attempt++
                            snackbarHostState.showSnackbar(message)
                        }
                    },
                ) {
                    Text("清理")
                }
            },
        )
    }
}
