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
                            val isSelected = selectedPair?.first?.id == provider.id && selectedPair.second.id == model.id
                            Surface(
                                onClick = { onSelect(provider, model) },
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
                                        val tags = buildList {
                                            if (model.capabilities.supportsVision) add("视觉")
                                            if (model.capabilities.supportsReasoning) add("思考")
                                            if (effectiveSupportsTools(provider, model)) add("工具")
                                            model.capabilities.contextWindow?.let { add("${it / 1000}K") }
                                        }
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
                    }
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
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
                null, ToolCategory.WORKSPACE, ToolCategory.SCRIPTING, ToolCategory.NETWORK, ToolCategory.VISION -> ToolsCategoryListContent(
                    state = state,
                    onSelectCategory = { selectedCategory = it },
                    onToggleWorkspace = { actions.onToggleTool(BuiltInToolId.WORKSPACE) },
                    onOpenWorkspaceFiles = actions.onOpenWorkspaceFiles,
                    onToggleQuickJs = { actions.onToggleTool(BuiltInToolId.RUN_JS) },
                    onManageQuickJs = actions.onManageQuickJs,
                    onToggleCurl = { actions.onToggleTool(BuiltInToolId.CURL) },
                    onManageCurl = actions.onManageCurl,
                    onToggleReadImage = { actions.onToggleTool(BuiltInToolId.READ_IMAGE) },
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
    icon: ImageVector,
    label: String,
    summary: String,
    isEnabled: Boolean,
    settingsContentDescription: String,
    onToggle: () -> Unit,
    onOpenSettings: () -> Unit,
    toggleEnabled: Boolean = true,
    actionIcon: ImageVector = RhoIcons.Settings,
) {
    Surface(
        onClick = { if (toggleEnabled) onToggle() else onOpenSettings() },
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
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(RhoIconSize.lg),
                tint = if (isEnabled) {
                    MaterialTheme.colorScheme.primary
                } else {
                    RhoThemeTokens.colors.mutedContent
                },
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(label, style = MaterialTheme.typography.bodyLarge)
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isEnabled) {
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
                    imageVector = actionIcon,
                    contentDescription = settingsContentDescription,
                    modifier = Modifier.size(RhoIconSize.md),
                    tint = RhoThemeTokens.colors.mutedContent,
                )
            }
            Switch(
                checked = isEnabled,
                enabled = toggleEnabled,
                onCheckedChange = { if (toggleEnabled) onToggle() },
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
