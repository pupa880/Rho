package app.rho.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.automirrored.outlined.Login
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.rho.core.model.ConnectorCacheStats
import app.rho.core.model.ConnectorConfig
import app.rho.core.model.ConnectorId
import app.rho.core.model.ConnectorPermission
import app.rho.core.model.formatCacheBytes
import app.rho.core.model.groupConnectorPermissions
import app.rho.ui.components.ConnectorIcon
import app.rho.ui.components.LoadingFeedback
import app.rho.ui.components.RetryFeedback
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class CacheRead { LOADING, READY, FAILED }

data class ConnectorCacheUiState(
    val enabled: Boolean,
    val stats: ConnectorCacheStats,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectorsSettingsScreen(
    connectorConfigs: Map<ConnectorId, ConnectorConfig>,
    enabledConnectors: Set<ConnectorId>,
    permissionsFor: (ConnectorId) -> List<ConnectorPermission>,
    cacheState: ConnectorCacheUiState,
    onToggleCacheEnabled: (Boolean) -> Unit,
    onRefreshCacheStats: suspend () -> Unit,
    onClearCache: suspend () -> Unit,
    onOpenConnector: (ConnectorId) -> Unit,
    onBack: () -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var showClearDialog by remember { mutableStateOf(false) }
    var isClearingCache by remember { mutableStateOf(false) }

    var cacheRead by remember { mutableStateOf(CacheRead.LOADING) }
    var initialDelayApplied by remember { mutableStateOf(false) }
    LaunchedEffect(cacheRead) {
        if (cacheRead != CacheRead.LOADING) return@LaunchedEffect
        if (!initialDelayApplied) {
            initialDelayApplied = true
            // Wait for page slide-in animation to finish before triggering cache state swap.
            delay(310L)
        }
        cacheRead = try {
            onRefreshCacheStats()
            CacheRead.READY
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            CacheRead.FAILED
        }
    }

    val sortedConnectors = remember(enabledConnectors) {
        ConnectorId.entries.sortedBy { if (it in enabledConnectors) 0 else 1 }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("连接器") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            items(sortedConnectors, key = { it.name }) { id ->
                val config = connectorConfigs[id] ?: ConnectorConfig(id = id)
                val isEnabled = id in enabledConnectors
                val perms = remember(id, permissionsFor) { permissionsFor(id) }
                val grantedCount = config.effectivePermissions(perms).size
                val baseStatus = when {
                    id == ConnectorId.MCP -> "自定义远程服务器 · $grantedCount/${perms.size} 权限"
                    id == ConnectorId.DEVICE -> "本机系统能力 · $grantedCount/${perms.size} 权限"
                    !id.supportsAccountLogin -> "无需登录 · $grantedCount/${perms.size} 权限"
                    else -> buildString {
                        if (config.isLoggedIn) {
                            append("已登录")
                            config.accountLabel?.takeIf { it.isNotBlank() }?.let { append("（$it）") }
                        } else {
                            append("未登录")
                        }
                        append(" · $grantedCount/${perms.size} 权限")
                    }
                }
                val statusText = if (isEnabled) baseStatus else "未启用 · $baseStatus"
                val titleColor = if (isEnabled) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.48f)
                }
                val subtitleColor = if (isEnabled) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.58f)
                }
                ListItem(
                    leadingContent = {
                        ConnectorIcon(connectorId = id, size = 24.dp, enabled = isEnabled)
                    },
                    supportingContent = { Text(statusText, color = subtitleColor) },
                    trailingContent = {
                        Icon(
                            Icons.Outlined.ChevronRight,
                            contentDescription = null,
                            tint = subtitleColor,
                        )
                    },
                    modifier = Modifier.clickable { onOpenConnector(id) },
                ) { Text(id.label, color = titleColor) }
                HorizontalDivider()
            }

            item(key = "connector_cache_section") {
                ConnectorCacheSettingsSection(
                    cacheEnabled = cacheState.enabled,
                    cacheStats = cacheState.stats,
                    cacheRead = cacheRead,
                    onRetry = { cacheRead = CacheRead.LOADING },
                    isClearing = isClearingCache,
                    onToggleCacheEnabled = onToggleCacheEnabled,
                    onRequestClear = { showClearDialog = true },
                )
            }
        }
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { if (!isClearingCache) showClearDialog = false },
            title = { Text("清空连接器缓存") },
            text = {
                Text(
                    text = "将删除当前保存的 ${cacheState.stats.entryCount} 条连接器命令缓存（约 ${formatCacheBytes(cacheState.stats.totalBytes)}），不影响登录态与权限配置。",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !isClearingCache,
                    onClick = {
                        showClearDialog = false
                        isClearingCache = true
                        scope.launch {
                            val message = try {
                                onClearCache()
                                "已清空连接器缓存"
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                "缓存清空失败，请重试"
                            } finally {
                                isClearingCache = false
                            }
                            snackbarHostState.showSnackbar(message)
                        }
                    },
                ) {
                    Text("清空")
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isClearingCache,
                    onClick = { showClearDialog = false },
                ) {
                    Text("取消")
                }
            },
        )
    }
}

@Composable
private fun ConnectorCacheSettingsSection(
    cacheEnabled: Boolean,
    cacheStats: ConnectorCacheStats,
    cacheRead: CacheRead,
    onRetry: () -> Unit,
    isClearing: Boolean,
    onToggleCacheEnabled: (Boolean) -> Unit,
    onRequestClear: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "缓存",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onToggleCacheEnabled(!cacheEnabled) }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = "命令结果缓存",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            text = "缓存同一只读命令的返回结果，重启后仍可复用（上限 ${formatCacheBytes(cacheStats.maxBytes)}，超限时优先清理旧缓存）",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = cacheEnabled,
                        onCheckedChange = onToggleCacheEnabled,
                    )
                }

                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                    modifier = Modifier.padding(horizontal = 16.dp),
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        AnimatedContent(
                            targetState = cacheRead,
                            transitionSpec = { fadeIn(tween(140)) togetherWith fadeOut(tween(100)) },
                            label = "cache_read",
                        ) { read ->
                            when (read) {
                                CacheRead.LOADING -> LoadingFeedback("正在读取缓存…", Modifier.height(22.dp))
                                CacheRead.FAILED -> RetryFeedback("读取失败", onRetry)
                                CacheRead.READY -> Text(
                                    text = if (cacheStats.entryCount > 0) {
                                        "已使用 ${formatCacheBytes(cacheStats.totalBytes)} / ${formatCacheBytes(cacheStats.maxBytes)} · ${cacheStats.entryCount} 条"
                                    } else {
                                        "暂无缓存 · 上限 ${formatCacheBytes(cacheStats.maxBytes)}"
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                        }
                        AnimatedContent(
                            targetState = cacheEnabled,
                            transitionSpec = { fadeIn(tween(160)) togetherWith fadeOut(tween(120)) },
                            label = "connector_cache_note",
                        ) { enabled ->
                            val note = if (enabled) {
                                "仅缓存只读查询，MCP 工具调用与推荐流不缓存"
                            } else {
                                "当前已关闭缓存，已有缓存不会生效"
                            }
                            Text(
                                text = note,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = onRequestClear,
                        enabled = cacheRead == CacheRead.READY && !isClearing && (cacheStats.entryCount > 0 || cacheStats.totalBytes > 0L),
                    ) {
                        if (isClearing) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("清空中")
                        } else {
                            Icon(
                                imageVector = Icons.Outlined.DeleteOutline,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("清空缓存")
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectorDetailScreen(
    connectorId: ConnectorId,
    config: ConnectorConfig,
    isEnabled: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    permissions: List<ConnectorPermission>,
    howItWorksText: String,
    autoRefreshEnabled: Boolean = false,
    devicePermissionsActions: DeviceOsPermissionsActions? = null,
    onTogglePermission: (String) -> Unit,
    onSetPermissions: (Collection<String>, Boolean) -> Unit,
    onLogin: () -> Unit,
    onLogout: () -> Unit,
    onBack: () -> Unit,
) {
    val effectivePermissions = remember(config, permissions) { config.effectivePermissions(permissions) }
    val groups = remember(permissions) { groupConnectorPermissions(permissions) }
    var expandedGroupIds by remember(connectorId) { mutableStateOf(emptySet<String>()) }
    var showHelpDialog by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ConnectorIcon(connectorId = connectorId, size = 22.dp)
                        Text(connectorId.label)
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(onClick = { showHelpDialog = true }) {
                        Icon(Icons.AutoMirrored.Outlined.HelpOutline, contentDescription = "运行原理")
                    }
                },
            )
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Spacer(modifier = Modifier.height(2.dp))
                ConnectorEnableCard(
                    connectorId = connectorId,
                    enabled = isEnabled,
                    onToggle = onToggleEnabled,
                )
            }

            item {
                if (connectorId == ConnectorId.DEVICE && devicePermissionsActions != null) {
                    DevicePermissionsAccessCard(actions = devicePermissionsActions)
                } else if (!connectorId.supportsAccountLogin) PublicConnectorAccessCard() else Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = if (config.isLoggedIn) Icons.Outlined.CheckCircle else Icons.Outlined.Lock,
                                contentDescription = null,
                                tint = if (config.isLoggedIn) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = if (config.isLoggedIn) {
                                    "已登录${config.accountLabel?.let { "：$it" }.orEmpty()}"
                                } else {
                                    "尚未登录"
                                },
                                style = MaterialTheme.typography.titleSmall,
                            )
                        }
                        if (!config.isLoggedIn) {
                            val hint = when (connectorId) {
                                ConnectorId.BILIBILI -> "登录后可获取完整字幕、个性化推荐、观看历史与收藏夹等内容。"
                                ConnectorId.DOUBAN -> "公开搜索、榜单、评分、短评与长评无需登录；登录后支持综合搜索与查看个人标记。"
                                ConnectorId.HUPU -> "热榜、首页推荐、专区、搜索、帖子与评论无需登录；登录后可查看个人账号资料。"
                                ConnectorId.WEIBO -> "微博热搜、单条微博正文与评论无需登录；登录后可搜索微博/用户、浏览热门流、查看用户主页与关注时间线。"
                                ConnectorId.ZHIHU -> "登录后可搜索问题、回答与文章，查看问题回答列表、回答全文及评论。"
                                ConnectorId.TIEBA -> "搜索、吧内帖子与楼层回复可免登录查询；登录后可访问账号资料及需要登录的内容。"
                                ConnectorId.COOLAPK -> "可搜索与读取动态、评论、用户和应用资料；部分内容需要登录或完成网站验证。"
                                ConnectorId.TONGHUASHUN -> "通过公开接口查询行情与板块，无需登录。"
                                ConnectorId.MCP -> "在 MCP 服务器管理页添加远程 HTTP MCP 地址与鉴权头。"
                                ConnectorId.DEVICE -> "使用本机 Android 系统能力，无需登录。"
                            }
                            Text(
                                text = hint,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else if (connectorId == ConnectorId.BILIBILI) {
                            Text(
                                text = if (autoRefreshEnabled) {
                                    "已开启 Cookie 自动续期，启动应用或调用命令时按需静默刷新"
                                } else {
                                    "已加密保存 B 站登录凭证，若遇风控失效可随时重新登录"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (connectorId == ConnectorId.COOLAPK) {
                            Text(
                                "酷安可能频繁要求人机验证，登录后也可能出现。调用受限时会询问是否前往验证，也可从下方入口手动验证。",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = onLogin) {
                                Icon(Icons.AutoMirrored.Outlined.Login, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(if (connectorId == ConnectorId.COOLAPK) "账号与访问验证" else if (config.isLoggedIn) "重新登录" else "登录${connectorId.label}")
                            }
                            if (config.isLoggedIn) {
                                OutlinedButton(onClick = onLogout) {
                                    Icon(Icons.AutoMirrored.Outlined.Logout, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("退出登录")
                                }
                            }
                        }
                    }
                }
            }

            item {
                Text(
                    text = "权限设置",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp, bottom = 2.dp),
                )
            }

            items(groups, key = { it.id }) { group ->
                val groupPermIds = group.permissions.map { it.id }
                val enabledCount = groupPermIds.count { it in effectivePermissions }
                val anyEnabled = enabledCount > 0
                val isExpanded = group.id in expandedGroupIds
                val chevronRotation = animateFloatAsState(
                    targetValue = if (isExpanded) 180f else 0f,
                    animationSpec = tween(200),
                    label = "group_chevron_${group.id}",
                )

                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp)),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        // Parent category header: tap row to expand/collapse, use Switch for group toggle.
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    expandedGroupIds = if (isExpanded) {
                                        expandedGroupIds - group.id
                                    } else {
                                        expandedGroupIds + group.id
                                    }
                                }
                                .padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = group.label,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                            Text(
                                text = "$enabledCount/${groupPermIds.size}",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (anyEnabled) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                            Icon(
                                imageVector = Icons.Outlined.ExpandMore,
                                contentDescription = if (isExpanded) "收起" else "展开",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .size(20.dp)
                                    .graphicsLayer { rotationZ = chevronRotation.value },
                            )
                            Switch(
                                checked = anyEnabled,
                                onCheckedChange = { checked -> onSetPermissions(groupPermIds, checked) },
                            )
                        }

                        // Expandable child permissions area with subtle indent, vertical guide bar, and Checkboxes.
                        AnimatedVisibility(
                            visible = isExpanded,
                            enter = expandVertically(tween(220)) + fadeIn(tween(180)),
                            exit = shrinkVertically(tween(180)) + fadeOut(tween(140)),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.65f)),
                            ) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(IntrinsicSize.Min)
                                        .padding(start = 18.dp, end = 8.dp, top = 4.dp, bottom = 6.dp),
                                ) {
                                    // Vertical guide line visually tying child permissions to their parent category.
                                    Box(
                                        modifier = Modifier
                                            .width(2.dp)
                                            .fillMaxHeight()
                                            .padding(vertical = 8.dp)
                                            .background(
                                                color = if (anyEnabled) {
                                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
                                                } else {
                                                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
                                                },
                                                shape = RoundedCornerShape(1.dp),
                                            ),
                                    )
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(start = 12.dp),
                                    ) {
                                        group.permissions.forEachIndexed { idx, perm ->
                                            if (idx > 0) {
                                                HorizontalDivider(
                                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                                                )
                                            }
                                            val checked = perm.id in effectivePermissions
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clickable { onTogglePermission(perm.id) }
                                                    .padding(vertical = 8.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                Column(
                                                    modifier = Modifier.weight(1f),
                                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                                ) {
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                    ) {
                                                        Text(
                                                            text = perm.label,
                                                            style = MaterialTheme.typography.bodyLarge,
                                                        )
                                                        if (perm.requiresAuth) {
                                                            Surface(
                                                                color = MaterialTheme.colorScheme.secondaryContainer,
                                                                shape = RoundedCornerShape(6.dp),
                                                            ) {
                                                                Text(
                                                                    text = "需登录",
                                                                    style = MaterialTheme.typography.labelSmall,
                                                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                                                )
                                                            }
                                                        }
                                                    }
                                                    Text(
                                                        text = perm.description,
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                }
                                                Checkbox(
                                                    checked = checked,
                                                    onCheckedChange = { onTogglePermission(perm.id) },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item {
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }

    if (showHelpDialog) {
        AlertDialog(
            onDismissRequest = { showHelpDialog = false },
            title = { Text("${connectorId.label} · 运行原理") },
            text = {
                Text(
                    text = howItWorksText,
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                TextButton(onClick = { showHelpDialog = false }) {
                    Text("知道了")
                }
            },
        )
    }
}

@Composable
internal fun ConnectorEnableCard(
    connectorId: ConnectorId,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(16.dp),
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onToggle(!enabled) }
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "在对话中启用${connectorId.label}",
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = if (enabled) {
                        "已启用 · 可通过 ${connectorId.commandName} 调用"
                    } else {
                        "未启用 · ${connectorId.commandName}"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = enabled,
                onCheckedChange = onToggle,
            )
        }
    }
}

@Composable
private fun PublicConnectorAccessCard() {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Outlined.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                Text("公开数据 · 无需登录", style = MaterialTheme.typography.titleSmall)
            }
            Text("数据来源：同花顺。支持个股行情、近期 K 线、行业与概念板块及指数日线。",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("行情可能延迟，请以返回的数据时间为准。当前仅支持公开查询，暂不提供问财选股、账号自选与交易功能。",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
