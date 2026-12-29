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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Settings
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
import app.rho.core.model.ProviderConfig
import app.rho.core.model.ReasoningEffort
import app.rho.ui.BrandIcon
import app.rho.ui.components.menuLabel

data class RhoAgentSetupResult(
    val providerId: String?,
    val modelId: String?,
    val reasoningEffort: ReasoningEffort,
    val enabledTools: Set<BuiltInToolId>,
    val enabledConnectors: Set<ConnectorId>,
    val checkInEnabled: Boolean,
)

/**
 * Full-screen first-run setup dialog for `rho agent`.
 * Pre-fills values from the current agent conversation (initially inherited from global defaults),
 * then persists them independently so subsequent changes stay isolated from global settings.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun RhoAgentSetupDialog(
    conversation: Conversation,
    agentSettings: AgentSettings,
    providers: List<ProviderConfig>,
    isFirstRun: Boolean,
    onConfirm: (RhoAgentSetupResult) -> Unit,
    onDismiss: () -> Unit,
    onOpenProviders: () -> Unit = {},
    onOpenToolsSettings: () -> Unit = {},
    onOpenConnectorsSettings: () -> Unit = {},
) {
    var selectedProviderId by remember(conversation.id) { mutableStateOf(conversation.selectedProviderId) }
    var selectedModelId by remember(conversation.id) { mutableStateOf(conversation.selectedModelId) }
    var reasoningEffort by remember(conversation.id) { mutableStateOf(conversation.reasoningEffort) }
    var enabledTools by remember(conversation.id) {
        mutableStateOf(conversation.enabledTools + BuiltInToolId.WORKSPACE)
    }
    var enabledConnectors by remember(conversation.id) { mutableStateOf(conversation.enabledConnectors) }
    var checkInEnabled by remember(agentSettings.checkInEnabled) { mutableStateOf(agentSettings.checkInEnabled) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(if (isFirstRun) "配置 rho agent" else "rho agent 专属配置") },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Outlined.Close, contentDescription = "关闭")
                        }
                    },
                )
            },
            bottomBar = {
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
                        Button(
                            onClick = {
                                onConfirm(
                                    RhoAgentSetupResult(
                                        providerId = selectedProviderId,
                                        modelId = selectedModelId,
                                        reasoningEffort = reasoningEffort,
                                        enabledTools = enabledTools + BuiltInToolId.WORKSPACE,
                                        enabledConnectors = enabledConnectors,
                                        checkInEnabled = checkInEnabled,
                                    )
                                )
                            },
                        ) {
                            Text("保存并独立生效")
                        }
                    }
                }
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

                // Model selection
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
                        val enabledProviders = remember(providers) {
                            providers.filter { it.enabled && it.models.isNotEmpty() }
                        }
                        if (enabledProviders.isEmpty()) {
                            Text(
                                "尚未添加可用的模型提供商，可现在前往配置，或稍后在「rho agent 管理 → 运行设置」中设置。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            FilledTonalButton(onClick = onOpenProviders) {
                                Icon(Icons.Outlined.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("去配置提供商")
                            }
                        } else {
                            enabledProviders.forEach { provider ->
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
                                        val selected = selectedProviderId == provider.id && selectedModelId == model.id
                                        FilterChip(
                                            selected = selected,
                                            onClick = {
                                                selectedProviderId = provider.id
                                                selectedModelId = model.id
                                            },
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
                        }
                    }
                }

                // Reasoning effort (aligned with selected model capabilities from models.dev)
                val selectedModelObj = remember(selectedProviderId, selectedModelId, providers) {
                    providers.firstOrNull { it.id == selectedProviderId }
                        ?.models
                        ?.firstOrNull { it.id == selectedModelId }
                }
                val selectedCaps = selectedModelObj?.capabilities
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
                                        onClick = { reasoningEffort = effort },
                                        label = { Text(effort.menuLabel()) },
                                    )
                                }
                            }
                        } else {
                            Text(
                                text = if (selectedModelObj == null) "请先选择主模型" else "当前主模型不支持思考深度调节",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                // Built-in tools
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
                                    onClick = {
                                        if (!isWorkspace) {
                                            enabledTools = if (tool in enabledTools) {
                                                enabledTools - tool
                                            } else {
                                                enabledTools + tool
                                            }
                                        }
                                    },
                                    label = { Text(if (isWorkspace) "${tool.label}（必选）" else tool.label) },
                                )
                            }
                        }
                    }
                }

                // Connectors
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
                                    onClick = {
                                        enabledConnectors = if (conn in enabledConnectors) {
                                            enabledConnectors - conn
                                        } else {
                                            enabledConnectors + conn
                                        }
                                    },
                                    label = { Text(conn.label) },
                                )
                            }
                        }
                    }
                }

                // Proactive check-in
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
                            Switch(checked = checkInEnabled, onCheckedChange = { checkInEnabled = it })
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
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
            Icon(Icons.Outlined.Settings, contentDescription = null, modifier = Modifier.size(15.dp))
            Spacer(modifier = Modifier.width(4.dp))
            Text(actionLabel, style = MaterialTheme.typography.labelMedium)
        }
    }
}
