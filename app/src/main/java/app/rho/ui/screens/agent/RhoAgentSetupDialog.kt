package app.rho.ui.screens.agent

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.rho.core.model.AgentSettings
import app.rho.core.model.BuiltInToolId
import app.rho.core.model.ConnectorId
import app.rho.core.model.Conversation
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProviderConfig
import app.rho.core.model.ReasoningEffort
import app.rho.ui.BrandIcon
import app.rho.ui.components.menuLabel
import app.rho.ui.icons.RhoIcons
import app.rho.ui.theme.RhoIconSize

data class RhoAgentSetupResult(
    val providerId: String?,
    val modelId: String?,
    val reasoningEffort: ReasoningEffort,
    val enabledTools: Set<BuiltInToolId>,
    val enabledConnectors: Set<ConnectorId>,
    val checkInEnabled: Boolean,
)

@Immutable
data class RhoAgentSetupUiState(
    val conversation: Conversation,
    val agentSettings: AgentSettings,
    val providers: List<ProviderConfig>,
    val isFirstRun: Boolean,
)

@Immutable
data class RhoAgentSetupActions(
    val onConfirm: (RhoAgentSetupResult) -> Unit,
    val onDismiss: () -> Unit,
    val onOpenProviders: () -> Unit = {},
    val onOpenToolsSettings: () -> Unit = {},
    val onOpenConnectorsSettings: () -> Unit = {},
)

/**
 * Full-screen first-run setup dialog for `rho agent`.
 * Pre-fills values from the current agent conversation (initially inherited from global defaults),
 * then persists them independently so subsequent changes stay isolated from global settings.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RhoAgentSetupDialog(
    state: RhoAgentSetupUiState,
    actions: RhoAgentSetupActions,
) {
    val conversation = state.conversation
    var selectedProviderId by remember(conversation.id) { mutableStateOf(conversation.selectedProviderId) }
    var selectedModelId by remember(conversation.id) { mutableStateOf(conversation.selectedModelId) }
    var reasoningEffort by remember(conversation.id) { mutableStateOf(conversation.reasoningEffort) }
    var enabledTools by remember(conversation.id) {
        mutableStateOf(conversation.enabledTools + BuiltInToolId.WORKSPACE)
    }
    var enabledConnectors by remember(conversation.id) { mutableStateOf(conversation.enabledConnectors) }
    var checkInEnabled by remember(state.agentSettings.checkInEnabled) {
        mutableStateOf(state.agentSettings.checkInEnabled)
    }

    val selectedModelObj = remember(selectedProviderId, selectedModelId, state.providers) {
        state.providers.firstOrNull { it.id == selectedProviderId }
            ?.models
            ?.firstOrNull { it.id == selectedModelId }
    }

    Dialog(
        onDismissRequest = actions.onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(if (state.isFirstRun) "配置 rho agent" else "rho agent 专属配置") },
                    navigationIcon = {
                        IconButton(onClick = actions.onDismiss) {
                            Icon(RhoIcons.Close, contentDescription = "关闭")
                        }
                    },
                )
            },
            bottomBar = {
                SetupDialogBottomBar(
                    isFirstRun = state.isFirstRun,
                    onDismiss = actions.onDismiss,
                    onConfirm = {
                        actions.onConfirm(
                            RhoAgentSetupResult(
                                providerId = selectedProviderId,
                                modelId = selectedModelId,
                                reasoningEffort = reasoningEffort,
                                enabledTools = enabledTools + BuiltInToolId.WORKSPACE,
                                enabledConnectors = enabledConnectors,
                                checkInEnabled = checkInEnabled,
                            ),
                        )
                    },
                )
            },
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    text = "以下选项已为你预填当前全局默认值。保存后，rho agent 将使用自己独立的模型、思考深度、工具和连接器，不再受普通新对话的默认设置影响。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                SetupModelSelectionCard(
                    providers = state.providers,
                    selectedProviderId = selectedProviderId,
                    selectedModelId = selectedModelId,
                    onSelectModel = { providerId, modelId ->
                        selectedProviderId = providerId
                        selectedModelId = modelId
                    },
                    onOpenProviders = actions.onOpenProviders,
                )

                SetupReasoningEffortCard(
                    selectedModel = selectedModelObj,
                    reasoningEffort = reasoningEffort,
                    onSelectEffort = { reasoningEffort = it },
                )

                SetupToolsCard(
                    enabledTools = enabledTools,
                    onToggleTool = { tool ->
                        enabledTools = if (tool in enabledTools) enabledTools - tool else enabledTools + tool
                    },
                    onOpenToolsSettings = actions.onOpenToolsSettings,
                )

                SetupConnectorsCard(
                    enabledConnectors = enabledConnectors,
                    onToggleConnector = { conn ->
                        enabledConnectors = if (conn in enabledConnectors) {
                            enabledConnectors - conn
                        } else {
                            enabledConnectors + conn
                        }
                    },
                    onOpenConnectorsSettings = actions.onOpenConnectorsSettings,
                )

                SetupProactiveCheckInCard(
                    checkInEnabled = checkInEnabled,
                    onToggleCheckIn = { checkInEnabled = it },
                )

                Spacer(modifier = Modifier.height(8.dp))
            }
        }
    }
}

@Composable
private fun SetupDialogBottomBar(
    isFirstRun: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    Surface(tonalElevation = 2.dp) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onDismiss) {
                Text(if (isFirstRun) "跳过" else "取消")
            }
            Spacer(modifier = Modifier.weight(1f))
            Button(onClick = onConfirm) {
                Text("保存并独立生效")
            }
        }
    }
}

@Composable
private fun SetupModelSelectionCard(
    providers: List<ProviderConfig>,
    selectedProviderId: String?,
    selectedModelId: String?,
    onSelectModel: (providerId: String, modelId: String) -> Unit,
    onOpenProviders: () -> Unit,
) {
    val enabledProviders = remember(providers) {
        providers.filter { it.enabled && it.models.isNotEmpty() }
    }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SetupSectionHeader(
                title = "主对话模型",
                actionLabel = "提供商设置",
                onAction = onOpenProviders,
            )
            if (enabledProviders.isEmpty()) {
                Text(
                    "尚未添加可用的模型提供商，可现在前往配置，或稍后在「rho agent 管理 → 运行设置」中设置。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FilledTonalButton(onClick = onOpenProviders) {
                    Icon(RhoIcons.Settings, contentDescription = null, modifier = Modifier.size(RhoIconSize.md))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("去配置提供商")
                }
            } else {
                enabledProviders.forEach { provider ->
                    SetupProviderModelsGroup(
                        provider = provider,
                        selectedModelId = if (selectedProviderId == provider.id) selectedModelId else null,
                        onSelectModel = { modelId -> onSelectModel(provider.id, modelId) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SetupProviderModelsGroup(
    provider: ProviderConfig,
    selectedModelId: String?,
    onSelectModel: (String) -> Unit,
) {
    Text(
        provider.name,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        provider.models.forEach { model ->
            FilterChip(
                selected = selectedModelId == model.id,
                onClick = { onSelectModel(model.id) },
                leadingIcon = {
                    BrandIcon(
                        modelId = model.id,
                        providerName = provider.name,
                        size = 16.dp,
                    )
                },
                label = { Text(model.effectiveName) },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SetupReasoningEffortCard(
    selectedModel: ModelConfig?,
    reasoningEffort: ReasoningEffort,
    onSelectEffort: (ReasoningEffort) -> Unit,
) {
    val selectedCaps = selectedModel?.capabilities
    val supportsEffort = selectedCaps?.let { it.supportsReasoning || it.supportsEffortControl } == true
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("思考深度", style = MaterialTheme.typography.titleSmall)
            if (supportsEffort) {
                val effortOptions = remember(selectedCaps) { selectedCaps.effectiveEffortOptions() }
                val displayEffort = remember(selectedCaps, reasoningEffort) {
                    selectedCaps.effectiveDisplayEffort(reasoningEffort)
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    effortOptions.forEach { effort ->
                        FilterChip(
                            selected = displayEffort == effort,
                            onClick = { onSelectEffort(effort) },
                            label = { Text(effort.menuLabel()) },
                        )
                    }
                }
            } else {
                Text(
                    text = if (selectedModel == null) "请先选择主模型" else "当前主模型不支持思考深度调节",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SetupToolsCard(
    enabledTools: Set<BuiltInToolId>,
    onToggleTool: (BuiltInToolId) -> Unit,
    onOpenToolsSettings: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SetupSectionHeader(
                title = "专属工具",
                actionLabel = "工具设置",
                onAction = onOpenToolsSettings,
            )
            Text(
                "「会话工作区」用于存储长期记忆与定时任务脚本，为 rho agent 强制开启。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                BuiltInToolId.entries.forEach { tool ->
                    val isWorkspace = tool == BuiltInToolId.WORKSPACE
                    FilterChip(
                        selected = isWorkspace || tool in enabledTools,
                        enabled = !isWorkspace,
                        onClick = { if (!isWorkspace) onToggleTool(tool) },
                        label = { Text(if (isWorkspace) "${tool.label}（必选）" else tool.label) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SetupConnectorsCard(
    enabledConnectors: Set<ConnectorId>,
    onToggleConnector: (ConnectorId) -> Unit,
    onOpenConnectorsSettings: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SetupSectionHeader(
                title = "专属连接器",
                actionLabel = "连接器设置",
                onAction = onOpenConnectorsSettings,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ConnectorId.entries.forEach { conn ->
                    FilterChip(
                        selected = conn in enabledConnectors,
                        onClick = { onToggleConnector(conn) },
                        label = { Text(conn.label) },
                    )
                }
            }
        }
    }
}

@Composable
private fun SetupProactiveCheckInCard(
    checkInEnabled: Boolean,
    onToggleCheckIn: (Boolean) -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("主动巡检", style = MaterialTheme.typography.titleSmall)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("主动关怀与巡检", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "按设定时间点自动巡检记忆与待办",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = checkInEnabled, onCheckedChange = onToggleCheckIn)
            }
        }
    }
}

@Composable
private fun SetupSectionHeader(
    title: String,
    actionLabel: String,
    onAction: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        TextButton(
            onClick = onAction,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
            modifier = Modifier.heightIn(min = 32.dp),
        ) {
            Icon(RhoIcons.Settings, contentDescription = null, modifier = Modifier.size(RhoIconSize.sm))
            Spacer(modifier = Modifier.width(4.dp))
            Text(actionLabel, style = MaterialTheme.typography.labelMedium)
        }
    }
}
