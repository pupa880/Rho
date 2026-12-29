package app.rho.ui.screens.storage

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.rho.core.data.ConversationStorageItem
import app.rho.core.data.OrphanPruneResult
import app.rho.core.data.StorageUsageSnapshot
import app.rho.core.protocol.WorkspaceFs
import app.rho.ui.components.LoadingFeedback
import app.rho.ui.components.RefreshProgress
import app.rho.ui.components.RetryFeedback
import app.rho.ui.motion.RhoCollapsibleSection
import app.rho.ui.motion.RhoMotion
import app.rho.ui.motion.RhoReveal
import app.rho.ui.motion.rememberOverlayTransitionSettled
import app.rho.ui.motion.rhoListItemModifier
import kotlin.math.roundToInt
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
    val contentAlpha by animateFloatAsState(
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
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(
                        enabled = !refreshing && !busyCleaning,
                        onClick = { attempt++ },
                    ) {
                        Icon(Icons.Outlined.Refresh, contentDescription = "重新统计")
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
                                text = { Text("清理应用缓存") },
                                enabled = !busyCleaning && (currentSnapshot?.cacheBytes ?: 0L) > 0L,
                                leadingIcon = { Icon(Icons.Outlined.CleaningServices, contentDescription = null) },
                                onClick = {
                                    showOverflowMenu = false
                                    showClearCacheDialog = true
                                },
                            )
                            if ((currentSnapshot?.orphanBytes ?: 0L) > 0L) {
                                DropdownMenuItem(
                                    text = { Text("清理残留文件") },
                                    enabled = !busyCleaning,
                                    leadingIcon = { Icon(Icons.Outlined.DeleteSweep, contentDescription = null) },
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
                    Box(modifier = Modifier.graphicsLayer { alpha = contentAlpha }) {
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
                                    imageVector = Icons.Outlined.FolderOpen,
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

@Composable
private fun StorageOverviewCard(
    snapshot: StorageUsageSnapshot,
    busyCleaning: Boolean,
    onRequestClearCaches: () -> Unit,
    onRequestPruneOrphans: () -> Unit,
) {
    var cacheExpanded by remember { mutableStateOf(false) }

    val filesBytes = snapshot.conversationsWorkspaceBytes + snapshot.conversationsAttachmentsAndImagesBytes
    val messagesBytes = snapshot.conversationsMessagesBytes
    val cacheBytes = snapshot.cacheBytes
    val otherBytes = snapshot.otherDataBytes

    val colorFiles = MaterialTheme.colorScheme.primary
    val colorMessages = MaterialTheme.colorScheme.tertiary
    val colorCache = MaterialTheme.colorScheme.secondary
    val colorOther = MaterialTheme.colorScheme.outlineVariant

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "应用总占用",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = WorkspaceFs.formatHumanSize(snapshot.totalAppBytes),
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "共 ${snapshot.conversations.size} 个会话 · ${snapshot.conversationsWorkspaceFileCount} 个工作区文件",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            StorageStackedBar(
                segments = listOf(
                    filesBytes to colorFiles,
                    messagesBytes to colorMessages,
                    cacheBytes to colorCache,
                    otherBytes to colorOther,
                ),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                StorageLegendDot(label = "工作区与附件", color = colorFiles)
                StorageLegendDot(label = "对话记录", color = colorMessages)
                StorageLegendDot(label = "缓存", color = colorCache)
                StorageLegendDot(label = "其他", color = colorOther)
            }

            HorizontalDivider()

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                StorageMetricCell(
                    label = "会话总计",
                    value = WorkspaceFs.formatHumanSize(snapshot.conversationsTotalBytes),
                    sub = "工作区 ${WorkspaceFs.formatHumanSize(snapshot.conversationsWorkspaceBytes)}",
                    modifier = Modifier.weight(1f),
                )
                StorageMetricCell(
                    label = "应用缓存",
                    value = WorkspaceFs.formatHumanSize(cacheBytes),
                    sub = "图片·快照·连接器",
                    modifier = Modifier.weight(1f),
                )
                StorageMetricCell(
                    label = "配置与其他",
                    value = WorkspaceFs.formatHumanSize(otherBytes),
                    sub = if (snapshot.orphanBytes > 0L) {
                        "含残留 ${WorkspaceFs.formatHumanSize(snapshot.orphanBytes)}"
                    } else {
                        "配置与用量等"
                    },
                    modifier = Modifier.weight(1f),
                )
            }

            RhoReveal(
                visible = cacheBytes > 0L || snapshot.orphanBytes > 0L,
                label = "storage_cleanup_actions",
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (cacheBytes > 0L) {
                            OutlinedButton(
                                enabled = !busyCleaning,
                                onClick = onRequestClearCaches,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                if (busyCleaning) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                } else {
                                    Icon(Icons.Outlined.CleaningServices, contentDescription = null, modifier = Modifier.size(16.dp))
                                }
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("清理缓存")
                            }
                        }
                        if (snapshot.orphanBytes > 0L) {
                            OutlinedButton(
                                enabled = !busyCleaning,
                                onClick = onRequestPruneOrphans,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Icon(Icons.Outlined.DeleteSweep, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("清理残留 (${WorkspaceFs.formatHumanSize(snapshot.orphanBytes)})")
                            }
                        }
                    }

                    if (cacheBytes > 0L) {
                        RhoCollapsibleSection(
                            title = "缓存明细",
                            expanded = cacheExpanded,
                            onToggle = { cacheExpanded = !cacheExpanded },
                            titleColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        ) {
                            Column(
                                modifier = Modifier.padding(top = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                CacheDetailLine("图片磁盘缓存", snapshot.imageCacheBytes)
                                CacheDetailLine("交互组件快照缓存", snapshot.widgetSnapshotCacheBytes)
                                CacheDetailLine("连接器命令缓存", snapshot.connectorCacheBytes)
                                if (snapshot.otherCacheBytes > 0L) {
                                    CacheDetailLine("其他临时缓存", snapshot.otherCacheBytes)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CacheDetailLine(label: String, bytes: Long) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = WorkspaceFs.formatHumanSize(bytes),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun StorageStackedBar(
    segments: List<Pair<Long, Color>>,
    modifier: Modifier = Modifier,
) {
    val total = segments.sumOf { it.first.coerceAtLeast(0L) }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(8.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
    ) {
        if (total > 0L) {
            Row(modifier = Modifier.fillMaxSize()) {
                for ((bytes, color) in segments) {
                    if (bytes <= 0L) continue
                    val weight = (bytes.toFloat() / total.toFloat()).coerceAtLeast(0.015f)
                    Box(
                        modifier = Modifier
                            .weight(weight)
                            .fillMaxHeight()
                            .background(color),
                    )
                }
            }
        }
    }
}

@Composable
private fun StorageLegendDot(label: String, color: Color) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(color),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

@Composable
private fun StorageMetricCell(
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
private fun ConversationStorageRow(
    item: ConversationStorageItem,
    totalConversationsBytes: Long,
    maxConversationBytes: Long,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shareText = remember(item.totalBytes, totalConversationsBytes) {
        if (totalConversationsBytes <= 0L || item.totalBytes <= 0L) {
            "0%"
        } else {
            val pct = (item.totalBytes.toDouble() / totalConversationsBytes.toDouble()) * 100.0
            if (pct < 1.0) "<1%" else "${pct.roundToInt()}%"
        }
    }
    val relativeFraction = remember(item.totalBytes, maxConversationBytes) {
        if (item.totalBytes <= 0L || maxConversationBytes <= 0L) 0f
        else (item.totalBytes.toFloat() / maxConversationBytes.toFloat()).coerceIn(0.02f, 1f)
    }
    val subtitle = remember(item) {
        buildList {
            if (item.messagesBytes > 0L) {
                add("对话 ${WorkspaceFs.formatHumanSize(item.messagesBytes)}")
            }
            if (item.workspaceFileCount > 0 || item.workspaceBytes > 0L) {
                add("工作区 ${WorkspaceFs.formatHumanSize(item.workspaceBytes)} (${item.workspaceFileCount})")
            } else {
                add("无工作区文件")
            }
            val extraFilesBytes = item.legacyAttachmentsBytes + item.toolImagesBytes
            if (extraFilesBytes > 0L) {
                add("附件/图片 ${WorkspaceFs.formatHumanSize(extraFilesBytes)}")
            }
        }.joinToString(" · ")
    }

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = item.title,
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (item.isRhoAgent) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = MaterialTheme.colorScheme.primaryContainer,
                            ) {
                                Text(
                                    text = "Agent",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                )
                            }
                        }
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = WorkspaceFs.formatHumanSize(item.totalBytes),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                    Text(
                        text = shareText,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Icon(
                    imageVector = Icons.Outlined.ChevronRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            ) {
                if (relativeFraction > 0f) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(relativeFraction)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(999.dp))
                            .background(MaterialTheme.colorScheme.primary),
                    )
                }
            }
        }
    }
}
