package app.rho.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.rho.core.model.WebPreviewNetworkPolicy
import app.rho.core.protocol.DeviceApprovalCategory
import app.rho.core.protocol.DeviceApprovalScopeDef
import app.rho.core.protocol.DeviceApprovalScopes
import app.rho.ui.components.SettingsSectionHeader
import app.rho.ui.motion.RhoExpandChevron
import app.rho.ui.motion.RhoReveal
import app.rho.ui.motion.RhoToolbarActionReveal
import kotlinx.coroutines.launch

@Immutable
data class PermissionsSettingsUiState(
    val webPreviewNetworkPolicy: WebPreviewNetworkPolicy,
    val autoApprovedDeviceScopes: Set<String>,
    val isDeviceConnectorEnabled: Boolean = true,
)

@Immutable
data class PermissionsSettingsActions(
    val onWebPreviewNetworkPolicyChange: (WebPreviewNetworkPolicy) -> Unit,
    val onToggleDeviceScope: (scope: String, allowed: Boolean) -> Unit,
    val onResetAllDeviceScopes: () -> Unit,
    val onOpenDeviceConnector: () -> Unit = {},
    val onBack: () -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PermissionsSettingsScreen(
    state: PermissionsSettingsUiState,
    actions: PermissionsSettingsActions,
) {
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    var showNetworkMenu by remember { mutableStateOf(false) }
    var pendingHighRiskScope by remember { mutableStateOf<DeviceApprovalScopeDef?>(null) }
    var expandedCategories by remember { mutableStateOf(emptySet<DeviceApprovalCategory>()) }

    val networkPolicyLabel = when (state.webPreviewNetworkPolicy) {
        WebPreviewNetworkPolicy.ALLOW -> "始终允许"
        WebPreviewNetworkPolicy.ASK -> "每次询问"
        WebPreviewNetworkPolicy.BLOCK -> "始终禁止"
    }

    val groupedScopes = remember {
        DeviceApprovalCategory.entries.map { category ->
            category to DeviceApprovalScopes.ALL.filter { it.category == category }
        }
    }
    val hasAnyAllowed = state.autoApprovedDeviceScopes.isNotEmpty()

    fun handleSelectPolicy(def: DeviceApprovalScopeDef, nextAllowed: Boolean) {
        val currentAllowed = def.id in state.autoApprovedDeviceScopes
        if (nextAllowed == currentAllowed) return
        if (nextAllowed && def.isHighRisk) {
            pendingHighRiskScope = def
        } else {
            actions.onToggleDeviceScope(def.id, nextAllowed)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("执行确认与弹窗") },
                navigationIcon = {
                    IconButton(onClick = actions.onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    RhoToolbarActionReveal(
                        visible = hasAnyAllowed,
                        label = "permissions_reset_all_action",
                    ) {
                        TextButton(
                            onClick = {
                                actions.onResetAllDeviceScopes()
                                scope.launch { snackbarHostState.showSnackbar("已全部恢复为每次询问") }
                            },
                        ) {
                            Icon(
                                Icons.Outlined.RestartAlt,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.size(4.dp))
                            Text("全部重置")
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState()),
        ) {
            SettingsSectionHeader(title = "预览与组件", modifier = Modifier.padding(top = 4.dp))
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .clickable { showNetworkMenu = true },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Language,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp),
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text("组件网络权限", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            text = "交互组件与 HTML 预览访问外部网络时的处理方式",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Box {
                        PolicyDropdownTrigger(
                            text = networkPolicyLabel,
                            containerColor = when (state.webPreviewNetworkPolicy) {
                                WebPreviewNetworkPolicy.ALLOW -> MaterialTheme.colorScheme.primaryContainer
                                WebPreviewNetworkPolicy.BLOCK -> MaterialTheme.colorScheme.errorContainer
                                WebPreviewNetworkPolicy.ASK -> MaterialTheme.colorScheme.surfaceContainerHighest
                            },
                            contentColor = when (state.webPreviewNetworkPolicy) {
                                WebPreviewNetworkPolicy.ALLOW -> MaterialTheme.colorScheme.onPrimaryContainer
                                WebPreviewNetworkPolicy.BLOCK -> MaterialTheme.colorScheme.onErrorContainer
                                WebPreviewNetworkPolicy.ASK -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            onClick = { showNetworkMenu = true },
                        )
                        DropdownMenu(
                            expanded = showNetworkMenu,
                            onDismissRequest = { showNetworkMenu = false },
                        ) {
                            WebNetworkPolicyOption(
                                label = "每次询问",
                                description = "访问外部网络前弹窗确认",
                                selected = state.webPreviewNetworkPolicy == WebPreviewNetworkPolicy.ASK,
                                onClick = {
                                    showNetworkMenu = false
                                    actions.onWebPreviewNetworkPolicyChange(WebPreviewNetworkPolicy.ASK)
                                },
                            )
                            WebNetworkPolicyOption(
                                label = "始终允许",
                                description = "直接加载外部图片、脚本等资源",
                                selected = state.webPreviewNetworkPolicy == WebPreviewNetworkPolicy.ALLOW,
                                onClick = {
                                    showNetworkMenu = false
                                    actions.onWebPreviewNetworkPolicyChange(WebPreviewNetworkPolicy.ALLOW)
                                },
                            )
                            WebNetworkPolicyOption(
                                label = "始终禁止",
                                description = "保持离线沙箱，仅加载工作区文件",
                                selected = state.webPreviewNetworkPolicy == WebPreviewNetworkPolicy.BLOCK,
                                onClick = {
                                    showNetworkMenu = false
                                    actions.onWebPreviewNetworkPolicyChange(WebPreviewNetworkPolicy.BLOCK)
                                },
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "本机操作执行确认",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                TextButton(
                    onClick = actions.onOpenDeviceConnector,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    modifier = Modifier.heightIn(min = 32.dp),
                ) {
                    Icon(Icons.Outlined.Settings, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("管理本机能力", style = MaterialTheme.typography.labelMedium)
                }
            }
            Text(
                text = "仅控制模型调用本机操作前是否先弹窗征得同意，不影响功能本身开关；后台定时任务另受独立授权限制。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
            )

            RhoReveal(
                visible = !state.isDeviceConnectorEnabled,
                label = "device_connector_disabled_hint",
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.7f),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Info,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "「本机能力」当前未启用，以下规则将在启用后生效",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = actions.onOpenDeviceConnector) {
                            Text("去开启")
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            Column(
                modifier = Modifier.padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                groupedScopes.forEach { (category, scopes) ->
                    val allowedCount = scopes.count { it.id in state.autoApprovedDeviceScopes }
                    val isExpanded = category in expandedCategories
                    ApprovalCategoryCard(
                        category = category,
                        scopes = scopes,
                        allowedScopeIds = state.autoApprovedDeviceScopes,
                        allowedCount = allowedCount,
                        expanded = isExpanded,
                        onToggleExpand = {
                            expandedCategories = if (isExpanded) {
                                expandedCategories - category
                            } else {
                                expandedCategories + category
                            }
                        },
                        onSelectScopePolicy = { def, nextAllowed -> handleSelectPolicy(def, nextAllowed) },
                    )
                }
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }

    pendingHighRiskScope?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingHighRiskScope = null },
            icon = {
                Icon(
                    imageVector = Icons.Outlined.WarningAmber,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                )
            },
            title = { Text("谨慎开启自动执行") },
            text = {
                Text(
                    "「${target.label}」属于高危操作：${target.description}。\n\n" +
                        "改为「自动执行」后，模型调用此操作时将不再弹窗确认，请确认你信任此行为。",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        actions.onToggleDeviceScope(target.id, true)
                        pendingHighRiskScope = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) {
                    Text("仍要自动执行")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingHighRiskScope = null }) {
                    Text("取消")
                }
            },
        )
    }
}

@Composable
private fun WebNetworkPolicyOption(
    label: String,
    description: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    DropdownMenuItem(
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(label, style = MaterialTheme.typography.bodyMedium)
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        trailingIcon = if (selected) {
            {
                Icon(
                    imageVector = Icons.Outlined.Check,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
            }
        } else {
            null
        },
        onClick = onClick,
    )
}

@Composable
private fun ApprovalCategoryCard(
    category: DeviceApprovalCategory,
    scopes: List<DeviceApprovalScopeDef>,
    allowedScopeIds: Set<String>,
    allowedCount: Int,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onSelectScopePolicy: (DeviceApprovalScopeDef, Boolean) -> Unit,
) {
    val isDestructive = category == DeviceApprovalCategory.DESTRUCTIVE
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp)),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleExpand)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = category.label,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (isDestructive) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                    )
                    Text(
                        text = category.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                val summaryText = if (allowedCount == 0) {
                    "全部每次询问"
                } else {
                    "$allowedCount/${scopes.size} 自动执行"
                }
                PolicySummaryPill(
                    text = summaryText,
                    containerColor = when {
                        allowedCount == 0 -> MaterialTheme.colorScheme.surfaceContainerHighest
                        isDestructive -> MaterialTheme.colorScheme.errorContainer
                        else -> MaterialTheme.colorScheme.primaryContainer
                    },
                    contentColor = when {
                        allowedCount == 0 -> MaterialTheme.colorScheme.onSurfaceVariant
                        isDestructive -> MaterialTheme.colorScheme.onErrorContainer
                        else -> MaterialTheme.colorScheme.onPrimaryContainer
                    },
                )
                RhoExpandChevron(
                    expanded = expanded,
                    contentDescription = if (expanded) "收起${category.label}" else "展开${category.label}",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }

            RhoReveal(
                visible = expanded,
                label = "approval_category_${category.name}",
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                    )
                    scopes.forEachIndexed { idx, def ->
                        if (idx > 0) {
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 16.dp),
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                            )
                        }
                        val allowed = def.id in allowedScopeIds
                        ApprovalScopeRow(
                            def = def,
                            allowed = allowed,
                            onSelect = { next -> onSelectScopePolicy(def, next) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ApprovalScopeRow(
    def: DeviceApprovalScopeDef,
    allowed: Boolean,
    onSelect: (Boolean) -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { menuExpanded = true }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = def.label,
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (def.isHighRisk) {
                    HighRiskBadge()
                }
            }
            Text(
                text = if (def.isHighRisk) "${def.description}（建议保持每次询问）" else def.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Box {
            PolicyDropdownTrigger(
                text = if (allowed) "自动执行" else "每次询问",
                containerColor = when {
                    !allowed -> MaterialTheme.colorScheme.surfaceContainerHighest
                    def.isHighRisk -> MaterialTheme.colorScheme.errorContainer
                    else -> MaterialTheme.colorScheme.primaryContainer
                },
                contentColor = when {
                    !allowed -> MaterialTheme.colorScheme.onSurfaceVariant
                    def.isHighRisk -> MaterialTheme.colorScheme.onErrorContainer
                    else -> MaterialTheme.colorScheme.onPrimaryContainer
                },
                onClick = { menuExpanded = true },
            )
            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
            ) {
                DropdownMenuItem(
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("每次询问", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = "执行前弹窗征得同意",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                    trailingIcon = if (!allowed) {
                        {
                            Icon(
                                imageVector = Icons.Outlined.Check,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    } else {
                        null
                    },
                    onClick = {
                        menuExpanded = false
                        onSelect(false)
                    },
                )
                DropdownMenuItem(
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "自动执行",
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (def.isHighRisk) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = if (def.isHighRisk) "不弹窗直接执行（高危）" else "前台直接执行，不弹窗",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                    trailingIcon = if (allowed) {
                        {
                            Icon(
                                imageVector = Icons.Outlined.Check,
                                contentDescription = null,
                                tint = if (def.isHighRisk) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    } else {
                        null
                    },
                    onClick = {
                        menuExpanded = false
                        onSelect(true)
                    },
                )
            }
        }
    }
}

@Composable
private fun HighRiskBadge() {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        shape = RoundedCornerShape(6.dp),
    ) {
        Text(
            text = "高危",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onErrorContainer,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun PolicySummaryPill(
    text: String,
    containerColor: Color,
    contentColor: Color,
) {
    Surface(
        color = containerColor,
        shape = RoundedCornerShape(999.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = contentColor,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun PolicyDropdownTrigger(
    text: String,
    containerColor: Color,
    contentColor: Color,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        color = containerColor,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(
            width = 1.dp,
            color = contentColor.copy(alpha = 0.16f),
        ),
    ) {
        Row(
            modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium,
                color = contentColor,
            )
            Icon(
                imageVector = Icons.Outlined.ArrowDropDown,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}
