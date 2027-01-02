package app.rho.ui.screens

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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.rho.core.model.ConnectorConfig
import app.rho.core.model.ConnectorId
import app.rho.core.model.ConnectorPermission
import app.rho.core.model.ConnectorPermissionGroup
import app.rho.core.model.groupConnectorPermissions
import app.rho.ui.components.ConnectorIcon
import app.rho.ui.components.RhoStatusPill
import app.rho.ui.icons.RhoIcons
import app.rho.ui.motion.RhoExpandChevron
import app.rho.ui.motion.RhoReveal
import app.rho.ui.theme.RhoIconSize
import app.rho.ui.theme.RhoThemeTokens
import app.rho.ui.theme.RhoTone

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectorDetailScreen(
    state: ConnectorDetailUiState,
    actions: ConnectorDetailActions,
) {
    val connectorId = state.connectorId
    val config = state.config
    val permissions = state.permissions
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
                    IconButton(onClick = actions.onBack) {
                        Icon(RhoIcons.Back, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(onClick = { showHelpDialog = true }) {
                        Icon(RhoIcons.Help, contentDescription = "运行原理")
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
                    enabled = state.isEnabled,
                    onToggle = actions.onToggleEnabled,
                )
            }

            item {
                when {
                    connectorId == ConnectorId.DEVICE && actions.devicePermissionsActions != null -> {
                        DevicePermissionsAccessCard(actions = actions.devicePermissionsActions)
                    }
                    !connectorId.supportsAccountLogin -> PublicConnectorAccessCard()
                    else -> ConnectorAccountAccessCard(
                        connectorId = connectorId,
                        config = config,
                        autoRefreshEnabled = state.autoRefreshEnabled,
                        onLogin = actions.onLogin,
                        onLogout = actions.onLogout,
                    )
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
                val isExpanded = group.id in expandedGroupIds
                PermissionGroupRow(
                    group = group,
                    effectivePermissions = effectivePermissions,
                    isExpanded = isExpanded,
                    onToggleExpand = {
                        expandedGroupIds = if (isExpanded) {
                            expandedGroupIds - group.id
                        } else {
                            expandedGroupIds + group.id
                        }
                    },
                    onSetPermissions = actions.onSetPermissions,
                    onTogglePermission = actions.onTogglePermission,
                )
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
                    text = state.howItWorksText,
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
private fun ConnectorAccountAccessCard(
    connectorId: ConnectorId,
    config: ConnectorConfig,
    autoRefreshEnabled: Boolean,
    onLogin: () -> Unit,
    onLogout: () -> Unit,
) {
    Surface(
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
                    imageVector = if (config.isLoggedIn) RhoIcons.Success else RhoIcons.Lock,
                    contentDescription = null,
                    tint = if (config.isLoggedIn) {
                        RhoThemeTokens.colors.success
                    } else {
                        RhoThemeTokens.colors.mutedContent
                    },
                    modifier = Modifier.size(RhoIconSize.lg),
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
                Text(
                    text = connectorLoginHint(connectorId),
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
                    Icon(RhoIcons.Login, contentDescription = null, modifier = Modifier.size(RhoIconSize.md))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        when {
                            connectorId == ConnectorId.COOLAPK -> "账号与访问验证"
                            config.isLoggedIn -> "重新登录"
                            else -> "登录${connectorId.label}"
                        },
                    )
                }
                if (config.isLoggedIn) {
                    OutlinedButton(onClick = onLogout) {
                        Icon(RhoIcons.Logout, contentDescription = null, modifier = Modifier.size(RhoIconSize.md))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("退出登录")
                    }
                }
            }
        }
    }
}

private fun connectorLoginHint(connectorId: ConnectorId): String = when (connectorId) {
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

@Composable
private fun PermissionGroupRow(
    group: ConnectorPermissionGroup,
    effectivePermissions: Set<String>,
    isExpanded: Boolean,
    onToggleExpand: () -> Unit,
    onSetPermissions: (Collection<String>, Boolean) -> Unit,
    onTogglePermission: (String) -> Unit,
) {
    val groupPermIds = group.permissions.map { it.id }
    val enabledCount = groupPermIds.count { it in effectivePermissions }
    val anyEnabled = enabledCount > 0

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
                    .clickable(onClick = onToggleExpand)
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
                RhoExpandChevron(
                    expanded = isExpanded,
                    contentDescription = if (isExpanded) "收起" else "展开",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
                Switch(
                    checked = anyEnabled,
                    onCheckedChange = { checked -> onSetPermissions(groupPermIds, checked) },
                )
            }

            // Expandable child permissions area with subtle indent, vertical guide bar, and Checkboxes.
            RhoReveal(visible = isExpanded) {
                PermissionGroupChildrenList(
                    permissions = group.permissions,
                    effectivePermissions = effectivePermissions,
                    anyEnabled = anyEnabled,
                    onTogglePermission = onTogglePermission,
                )
            }
        }
    }
}

@Composable
private fun PermissionGroupChildrenList(
    permissions: List<ConnectorPermission>,
    effectivePermissions: Set<String>,
    anyEnabled: Boolean,
    onTogglePermission: (String) -> Unit,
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
                permissions.forEachIndexed { idx, perm ->
                    if (idx > 0) {
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                        )
                    }
                    PermissionCheckItem(
                        permission = perm,
                        checked = perm.id in effectivePermissions,
                        onToggle = { onTogglePermission(perm.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun PermissionCheckItem(
    permission: ConnectorPermission,
    checked: Boolean,
    onToggle: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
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
                    text = permission.label,
                    style = MaterialTheme.typography.bodyLarge,
                )
                if (permission.requiresAuth) {
                    RhoStatusPill(text = "需登录", tone = RhoTone.INFO)
                }
            }
            Text(
                text = permission.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Checkbox(
            checked = checked,
            onCheckedChange = { onToggle() },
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
                Icon(RhoIcons.Success, contentDescription = null, tint = RhoThemeTokens.colors.success, modifier = Modifier.size(RhoIconSize.lg))
                Text("公开数据 · 无需登录", style = MaterialTheme.typography.titleSmall)
            }
            Text(
                "数据来源：同花顺。支持个股行情、近期 K 线、行业与概念板块及指数日线。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "行情可能延迟，请以返回的数据时间为准。当前仅支持公开查询，暂不提供问财选股、账号自选与交易功能。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
