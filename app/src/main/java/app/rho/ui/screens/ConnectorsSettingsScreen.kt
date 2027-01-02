package app.rho.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.rho.core.model.ConnectorCacheStats
import app.rho.core.model.ConnectorConfig
import app.rho.core.model.ConnectorId
import app.rho.core.model.ConnectorPermission
import app.rho.core.model.formatCacheBytes
import app.rho.ui.components.ConnectorIcon
import app.rho.ui.components.LoadingFeedback
import app.rho.ui.components.RetryFeedback
import app.rho.ui.components.RhoGroupDivider
import app.rho.ui.components.RhoSettingsGroup
import app.rho.ui.components.RhoSettingsRow
import app.rho.ui.components.RhoSettingsRowSlots
import app.rho.ui.components.RhoSettingsRowStyle
import app.rho.ui.components.RhoStatusPill
import app.rho.ui.icons.RhoIcons
import app.rho.ui.motion.rememberOverlayTransitionSettled
import app.rho.ui.theme.RhoIconSize
import app.rho.ui.theme.RhoRadius
import app.rho.ui.theme.RhoSpacing
import app.rho.ui.theme.RhoThemeTokens
import app.rho.ui.theme.RhoTone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private enum class CacheRead { LOADING, READY, FAILED }

data class ConnectorCacheUiState(
    val enabled: Boolean,
    val stats: ConnectorCacheStats,
)

@Immutable
data class ConnectorsSettingsUiState(
    val connectorConfigs: Map<ConnectorId, ConnectorConfig>,
    val enabledConnectors: Set<ConnectorId>,
    val permissionsFor: (ConnectorId) -> List<ConnectorPermission>,
    val cacheState: ConnectorCacheUiState,
)

@Immutable
data class ConnectorsSettingsActions(
    val onToggleCacheEnabled: (Boolean) -> Unit,
    val onRefreshCacheStats: suspend () -> Unit,
    val onClearCache: suspend () -> Unit,
    val onOpenConnector: (ConnectorId) -> Unit,
    val onBack: () -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectorsSettingsScreen(
    state: ConnectorsSettingsUiState,
    actions: ConnectorsSettingsActions,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var showClearDialog by remember { mutableStateOf(false) }
    var isClearingCache by remember { mutableStateOf(false) }

    val transitionSettled = rememberOverlayTransitionSettled()
    var cacheRead by remember { mutableStateOf(CacheRead.LOADING) }
    LaunchedEffect(cacheRead, transitionSettled) {
        if (cacheRead != CacheRead.LOADING || !transitionSettled) return@LaunchedEffect
        cacheRead = try {
            actions.onRefreshCacheStats()
            CacheRead.READY
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            CacheRead.FAILED
        }
    }

    val sortedConnectors = remember(state.enabledConnectors) {
        ConnectorId.entries.sortedBy { if (it in state.enabledConnectors) 0 else 1 }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("连接器") },
                navigationIcon = {
                    IconButton(onClick = actions.onBack) {
                        Icon(RhoIcons.Back, contentDescription = "返回")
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
            contentPadding = PaddingValues(
                horizontal = RhoSpacing.lg,
                vertical = RhoSpacing.md,
            ),
            verticalArrangement = Arrangement.Top,
        ) {
            item(key = "connectors_header", contentType = "section_header") {
                Text(
                    text = "已内置连接器",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 8.dp),
                )
            }

            itemsIndexed(
                items = sortedConnectors,
                key = { _, id -> "conn_${id.name}" },
                contentType = { _, _ -> "connector_row" },
            ) { idx, id ->
                ConnectorListItemCard(
                    id = id,
                    config = state.connectorConfigs[id] ?: ConnectorConfig(id = id),
                    isEnabled = id in state.enabledConnectors,
                    permissionsFor = state.permissionsFor,
                    isFirst = idx == 0,
                    isLast = idx == sortedConnectors.lastIndex,
                    onClick = { actions.onOpenConnector(id) },
                )
            }

            item(key = "connector_cache_section", contentType = "cache_section") {
                Spacer(modifier = Modifier.height(RhoSpacing.lg))
                ConnectorCacheSettingsSection(
                    cacheEnabled = state.cacheState.enabled,
                    cacheStats = state.cacheState.stats,
                    cacheRead = cacheRead,
                    onRetry = { cacheRead = CacheRead.LOADING },
                    isClearing = isClearingCache,
                    onToggleCacheEnabled = actions.onToggleCacheEnabled,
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
                    text = "将删除当前保存的 ${state.cacheState.stats.entryCount} 条连接器命令缓存（约 ${formatCacheBytes(state.cacheState.stats.totalBytes)}），不影响登录态与权限配置。",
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
                                actions.onClearCache()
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
private fun ConnectorListItemCard(
    id: ConnectorId,
    config: ConnectorConfig,
    isEnabled: Boolean,
    permissionsFor: (ConnectorId) -> List<ConnectorPermission>,
    isFirst: Boolean,
    isLast: Boolean,
    onClick: () -> Unit,
) {
    val rowShape = remember(isFirst, isLast) {
        RoundedCornerShape(
            topStart = if (isFirst) RhoRadius.lg else 0.dp,
            topEnd = if (isFirst) RhoRadius.lg else 0.dp,
            bottomStart = if (isLast) RhoRadius.lg else 0.dp,
            bottomEnd = if (isLast) RhoRadius.lg else 0.dp,
        )
    }
    val perms = remember(id, permissionsFor) { permissionsFor(id) }
    val statusText = remember(id, config, perms, isEnabled) {
        val grantedCount = config.effectivePermissions(perms).size
        when {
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
    }
    Surface(
        color = RhoThemeTokens.colors.cardContainer,
        shape = rowShape,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            RhoSettingsRow(
                title = id.label,
                subtitle = statusText,
                slots = RhoSettingsRowSlots(
                    leading = {
                        ConnectorIcon(connectorId = id, size = RhoIconSize.lg, enabled = isEnabled)
                    },
                    badge = if (isEnabled) {
                        { RhoStatusPill("已启用", tone = RhoTone.SUCCESS) }
                    } else {
                        null
                    },
                ),
                style = RhoSettingsRowStyle(showChevron = true),
                onClick = onClick,
            )
            if (!isLast) {
                RhoGroupDivider()
            }
        }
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
    RhoSettingsGroup(title = "缓存") {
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
                    color = RhoThemeTokens.colors.mutedContent,
                )
            }
            Switch(
                checked = cacheEnabled,
                onCheckedChange = onToggleCacheEnabled,
            )
        }

        RhoGroupDivider(insetStart = 16.dp)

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
                        color = RhoThemeTokens.colors.mutedContent,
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
                        modifier = Modifier.size(RhoIconSize.sm),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("清空中")
                } else {
                    Text("清空缓存")
                }
            }
        }
    }
}
