package app.rho.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.rho.core.model.WebPreviewNetworkPolicy
import app.rho.core.protocol.DeviceApprovalCategory
import app.rho.core.protocol.DeviceApprovalScopeDef
import app.rho.core.protocol.DeviceApprovalScopes
import app.rho.ui.components.SettingsSectionHeader
import app.rho.ui.motion.RhoToolbarActionReveal
import kotlinx.coroutines.launch

@Immutable
data class PermissionsSettingsUiState(
    val webPreviewNetworkPolicy: WebPreviewNetworkPolicy,
    val autoApprovedDeviceScopes: Set<String>,
)

@Immutable
data class PermissionsSettingsActions(
    val onWebPreviewNetworkPolicyChange: (WebPreviewNetworkPolicy) -> Unit,
    val onToggleDeviceScope: (scope: String, allowed: Boolean) -> Unit,
    val onResetAllDeviceScopes: () -> Unit,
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
    var showNetworkPolicyDialog by remember { mutableStateOf(false) }
    var pendingHighRiskScope by remember { mutableStateOf<DeviceApprovalScopeDef?>(null) }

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

    fun handleToggle(def: DeviceApprovalScopeDef, nextAllowed: Boolean) {
        if (nextAllowed && def.isHighRisk) {
            pendingHighRiskScope = def
        } else {
            actions.onToggleDeviceScope(def.id, nextAllowed)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("权限与弹窗") },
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
                                scope.launch { snackbarHostState.showSnackbar("已全部重置为每次询问") }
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
            SettingsSectionHeader(title = "组件与预览", modifier = Modifier.padding(top = 4.dp))
            ListItem(
                supportingContent = { Text("$networkPolicyLabel · 控制交互组件与 HTML 预览联网") },
                leadingContent = { Icon(Icons.Outlined.Language, contentDescription = null) },
                trailingContent = { Icon(Icons.Outlined.ChevronRight, contentDescription = null) },
                modifier = Modifier.clickable { showNetworkPolicyDialog = true },
            ) { Text("组件网络权限") }

            SettingsSectionHeader(title = "本机能力操作确认")
            Text(
                text = "主聊天与 rho agent 共用以下设置。关闭时每次执行都会弹窗确认；开启后前台将自动放行对应操作（后台无人值守任务仍受独立授权限制）。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )

            groupedScopes.forEach { (category, scopes) ->
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = category.label,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (category == DeviceApprovalCategory.DESTRUCTIVE) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
                Text(
                    text = category.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
                Spacer(modifier = Modifier.height(4.dp))
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                ) {
                    Column {
                        scopes.forEachIndexed { idx, def ->
                            if (idx > 0) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                                )
                            }
                            val allowed = def.id in state.autoApprovedDeviceScopes
                            ApprovalScopeRow(
                                def = def,
                                allowed = allowed,
                                onToggle = { next -> handleToggle(def, next) },
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }

    if (showNetworkPolicyDialog) {
        WebNetworkPolicyDialog(
            currentPolicy = state.webPreviewNetworkPolicy,
            onSelect = {
                actions.onWebPreviewNetworkPolicyChange(it)
                showNetworkPolicyDialog = false
            },
            onDismiss = { showNetworkPolicyDialog = false },
        )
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
            title = { Text("谨慎开启默认允许") },
            text = {
                Text(
                    "「${target.label}」属于高危操作：${target.description}。\n\n" +
                        "开启默认允许后，模型调用此操作时将不再弹窗确认，请确认你信任此行为。",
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
                    Text("仍要开启")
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
private fun ApprovalScopeRow(
    def: DeviceApprovalScopeDef,
    allowed: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onToggle(!allowed) }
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
            }
            Text(
                text = if (def.isHighRisk) "${def.description}（请谨慎开启）" else def.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = allowed,
            onCheckedChange = onToggle,
        )
    }
}

@Composable
private fun WebNetworkPolicyDialog(
    currentPolicy: WebPreviewNetworkPolicy,
    onSelect: (WebPreviewNetworkPolicy) -> Unit,
    onDismiss: () -> Unit,
) {
    val options = listOf(
        Triple(
            WebPreviewNetworkPolicy.ASK,
            "每次询问",
            "组件尝试访问外部网络时弹出提示框，由你决定是否本次放行",
        ),
        Triple(
            WebPreviewNetworkPolicy.ALLOW,
            "始终允许",
            "允许组件直接加载外部网络资源（图片、音视频、脚本等）",
        ),
        Triple(
            WebPreviewNetworkPolicy.BLOCK,
            "始终禁止",
            "保持离线沙箱，拦截外部网络请求（当前会话工作区文件仍可正常加载）",
        ),
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("组件网络权限") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                options.forEach { (policy, label, desc) ->
                    Row(
                        verticalAlignment = Alignment.Top,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(policy) }
                            .padding(vertical = 8.dp),
                    ) {
                        RadioButton(
                            selected = policy == currentPolicy,
                            onClick = { onSelect(policy) },
                        )
                        Column(
                            modifier = Modifier
                                .padding(start = 8.dp, top = 2.dp)
                                .weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(label, style = MaterialTheme.typography.bodyLarge)
                            Text(
                                desc,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}
