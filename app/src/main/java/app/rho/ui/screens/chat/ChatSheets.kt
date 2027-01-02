package app.rho.ui.screens.chat

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.rho.core.model.BuiltInToolId
import app.rho.core.model.ConnectorConfig
import app.rho.core.model.ConnectorId
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProviderConfig
import app.rho.core.model.ToolCategory
import app.rho.core.model.WebProviderConfig
import app.rho.ui.BrandIcon
import app.rho.ui.icons.RhoIcons
import app.rho.ui.theme.RhoIconSize
import app.rho.ui.theme.RhoRadius
import app.rho.ui.theme.RhoThemeTokens

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ModelSwitchBottomSheet(
    providers: List<ProviderConfig>,
    selectedPair: Pair<ProviderConfig, ModelConfig>?,
    effectiveSupportsTools: (ProviderConfig, ModelConfig) -> Boolean,
    onDismiss: () -> Unit,
    onSelect: (ProviderConfig, ModelConfig) -> Unit,
    onOpenProviders: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("切换模型", style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = onOpenProviders) { Text("管理提供商") }
            }
            if (providers.isEmpty()) {
                Text(
                    "暂无可用模型，请先添加提供商并勾选模型。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 20.dp),
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    providers.forEach { provider ->
                        item(key = "hdr_${provider.id}") {
                            Text(
                                text = provider.name,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 6.dp, bottom = 2.dp),
                            )
                        }
                        items(provider.models, key = { "${provider.id}_${it.id}" }) { model ->
                            val isSelected = selectedPair?.first?.id == provider.id &&
                                selectedPair.second.id == model.id
                            ModelSwitchRow(
                                provider = provider,
                                model = model,
                                isSelected = isSelected,
                                supportsTools = effectiveSupportsTools(provider, model),
                                onSelect = { onSelect(provider, model) },
                            )
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun ModelSwitchRow(
    provider: ProviderConfig,
    model: ModelConfig,
    isSelected: Boolean,
    supportsTools: Boolean,
    onSelect: () -> Unit,
) {
    val tags = remember(model, supportsTools) {
        buildList {
            if (model.capabilities.supportsVision) add("视觉")
            if (model.capabilities.supportsReasoning) add("思考")
            if (supportsTools) add("工具")
            model.capabilities.contextWindow?.let { add("${it / 1000}K") }
        }
    }
    Surface(
        onClick = onSelect,
        shape = RoundedCornerShape(RhoRadius.md),
        color = if (isSelected) RhoThemeTokens.colors.selectedContainer else MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            BrandIcon(modelId = model.id, providerName = provider.name, size = RhoIconSize.lg)
            Column(modifier = Modifier.weight(1f)) {
                Text(model.effectiveName, style = MaterialTheme.typography.bodyMedium)
                if (tags.isNotEmpty()) {
                    Text(
                        tags.joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall,
                        color = RhoThemeTokens.colors.mutedContent,
                    )
                }
            }
            if (isSelected) {
                Icon(
                    imageVector = RhoIcons.Check,
                    contentDescription = "已选中",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(RhoIconSize.md),
                )
            }
        }
    }
}

@Immutable
internal data class ToolsSheetState(
    val enabledTools: Set<BuiltInToolId>,
    val configuredProviders: List<WebProviderConfig>,
    val activeProvider: WebProviderConfig?,
    val enabledConnectors: Set<ConnectorId> = emptySet(),
    val connectorConfigs: Map<ConnectorId, ConnectorConfig> = emptyMap(),
    val supportsTools: Boolean = true,
    val isRhoAgent: Boolean = false,
)

@Immutable
internal data class ToolsSheetActions(
    val onToggleTool: (BuiltInToolId) -> Unit,
    val onSelectProvider: (String?) -> Unit,
    val onManageProviders: () -> Unit,
    val onToggleConnector: (ConnectorId) -> Unit = {},
    val onManageConnectors: () -> Unit = {},
    val onOpenConnectorDetail: ((ConnectorId) -> Unit)? = null,
    val onManageQuickJs: () -> Unit = {},
    val onManageCurl: () -> Unit = {},
    val onOpenWorkspaceFiles: () -> Unit = {},
    val onDismiss: () -> Unit,
)

@Immutable
internal data class StandaloneToolCardConfig(
    val icon: ImageVector,
    val label: String,
    val summary: String,
    val isEnabled: Boolean,
    val settingsContentDescription: String,
    val toggleEnabled: Boolean = true,
    val actionIcon: ImageVector = RhoIcons.Settings,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ToolsQuickSheet(
    state: ToolsSheetState,
    actions: ToolsSheetActions,
) {
    var selectedCategory by remember { mutableStateOf<ToolCategory?>(null) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(onDismissRequest = actions.onDismiss, sheetState = sheetState) {
        BackHandler(enabled = selectedCategory != null) {
            selectedCategory = null
        }
        AnimatedContent(
            targetState = selectedCategory,
            transitionSpec = {
                val transform = if (targetState != null) {
                    (slideInHorizontally(tween(220, easing = FastOutSlowInEasing)) { it / 3 } +
                        fadeIn(tween(180, easing = FastOutSlowInEasing))) togetherWith
                        (slideOutHorizontally(tween(220, easing = FastOutSlowInEasing)) { -it / 4 } +
                            fadeOut(tween(150, easing = FastOutSlowInEasing)))
                } else {
                    (slideInHorizontally(tween(220, easing = FastOutSlowInEasing)) { -it / 4 } +
                        fadeIn(tween(180, easing = FastOutSlowInEasing))) togetherWith
                        (slideOutHorizontally(tween(220, easing = FastOutSlowInEasing)) { it / 3 } +
                            fadeOut(tween(150, easing = FastOutSlowInEasing)))
                }
                transform.using(
                    SizeTransform(clip = true) { _, _ ->
                        tween(durationMillis = 220, easing = FastOutSlowInEasing)
                    },
                )
            },
            label = "tools_sheet_level",
        ) { category ->
            when (category) {
                null, ToolCategory.WORKSPACE, ToolCategory.SCRIPTING, ToolCategory.NETWORK, ToolCategory.VISION ->
                    ToolsCategoryListContent(
                        state = state,
                        actions = actions,
                        onSelectCategory = { selectedCategory = it },
                    )

                ToolCategory.INTERNET -> InternetToolsDetailContent(
                    state = state,
                    actions = actions,
                    onBack = { selectedCategory = null },
                )

                ToolCategory.CONNECTORS -> ConnectorsToolsDetailContent(
                    state = state,
                    actions = actions,
                    onBack = { selectedCategory = null },
                )
            }
        }
    }
}

@Composable
internal fun StandaloneToolToggleCard(
    config: StandaloneToolCardConfig,
    onToggle: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Surface(
        onClick = { if (config.toggleEnabled) onToggle() else onOpenSettings() },
        color = RhoThemeTokens.colors.cardContainer,
        shape = RoundedCornerShape(RhoRadius.lg),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = config.icon,
                contentDescription = null,
                modifier = Modifier.size(RhoIconSize.lg),
                tint = if (config.isEnabled) {
                    MaterialTheme.colorScheme.primary
                } else {
                    RhoThemeTokens.colors.mutedContent
                },
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(config.label, style = MaterialTheme.typography.bodyLarge)
                Text(
                    text = config.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (config.isEnabled) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        RhoThemeTokens.colors.mutedContent
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(
                onClick = onOpenSettings,
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    imageVector = config.actionIcon,
                    contentDescription = config.settingsContentDescription,
                    modifier = Modifier.size(RhoIconSize.md),
                    tint = RhoThemeTokens.colors.mutedContent,
                )
            }
            Switch(
                checked = config.isEnabled,
                enabled = config.toggleEnabled,
                onCheckedChange = { if (config.toggleEnabled) onToggle() },
            )
        }
    }
}

@Composable
internal fun ToolsDetailHeader(
    title: String,
    onBack: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        IconButton(
            onClick = onBack,
            modifier = Modifier.size(36.dp),
        ) {
            Icon(RhoIcons.Back, contentDescription = "返回工具列表")
        }
        Text(title, style = MaterialTheme.typography.titleMedium)
    }
}
