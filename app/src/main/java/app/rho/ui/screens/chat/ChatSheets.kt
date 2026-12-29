package app.rho.ui.screens.chat

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.ImageSearch
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.rho.core.model.BuiltInToolId
import app.rho.core.model.ConnectorConfig
import app.rho.core.model.ConnectorId
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProviderConfig
import app.rho.core.model.ToolCategory
import app.rho.core.model.WebProviderConfig
import app.rho.core.model.formatConnectorCategorySummary
import app.rho.core.model.formatToolCategorySummary
import app.rho.ui.BrandIcon
import app.rho.ui.components.ConnectorIcon
import app.rho.ui.components.WebProviderIcon
import app.rho.ui.motion.RhoMotion
import app.rho.ui.motion.RhoReveal
import app.rho.ui.motion.RhoStateContent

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
                                shape = RoundedCornerShape(12.dp),
                                color = if (isSelected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    BrandIcon(modelId = model.id, providerName = provider.name, size = 20.dp)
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
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                    if (isSelected) {
                                        Box(
                                            modifier = Modifier
                                                .size(8.dp)
                                                .clip(CircleShape)
                                                .background(MaterialTheme.colorScheme.primary)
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
private fun ToolsCategoryListContent(
    state: ToolsSheetState,
    onSelectCategory: (ToolCategory) -> Unit,
    onToggleWorkspace: () -> Unit,
    onOpenWorkspaceFiles: () -> Unit,
    onToggleQuickJs: () -> Unit,
    onManageQuickJs: () -> Unit,
    onToggleCurl: () -> Unit,
    onManageCurl: () -> Unit,
    onToggleReadImage: () -> Unit,
) {
    val enabledTools = state.enabledTools
    val configuredProviders = state.configuredProviders
    val activeProvider = state.activeProvider
    val enabledConnectors = state.enabledConnectors
    val connectorConfigs = state.connectorConfigs
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("工具", style = MaterialTheme.typography.titleMedium)

        if (!state.supportsTools) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.7f))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Info,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "当前模型不支持工具调用",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        for (category in ToolCategory.entries) {
            if (category == ToolCategory.WORKSPACE) {
                StandaloneToolToggleCard(
                    icon = Icons.Outlined.Folder,
                    label = BuiltInToolId.WORKSPACE.label,
                    summary = if (state.isRhoAgent) {
                        "rho agent 长期记忆载体（保持开启）"
                    } else {
                        formatToolCategorySummary(
                            category = category,
                            enabledTools = enabledTools,
                            activeProvider = activeProvider,
                            hasAnyConfiguredProvider = configuredProviders.isNotEmpty(),
                        )
                    },
                    isEnabled = BuiltInToolId.WORKSPACE in enabledTools || state.isRhoAgent,
                    toggleEnabled = !state.isRhoAgent,
                    actionIcon = Icons.Outlined.FolderOpen,
                    settingsContentDescription = "浏览工作区文件",
                    onToggle = onToggleWorkspace,
                    onOpenSettings = onOpenWorkspaceFiles,
                )
                continue
            }
            if (category == ToolCategory.NETWORK) {
                StandaloneToolToggleCard(
                    icon = Icons.Outlined.Terminal,
                    label = BuiltInToolId.CURL.label,
                    summary = formatToolCategorySummary(
                        category = category,
                        enabledTools = enabledTools,
                        activeProvider = activeProvider,
                        hasAnyConfiguredProvider = configuredProviders.isNotEmpty(),
                    ),
                    isEnabled = BuiltInToolId.CURL in enabledTools,
                    settingsContentDescription = "配置网络请求限制",
                    onToggle = onToggleCurl,
                    onOpenSettings = onManageCurl,
                )
                continue
            }
            if (category == ToolCategory.SCRIPTING) {
                StandaloneToolToggleCard(
                    icon = Icons.Outlined.Code,
                    label = BuiltInToolId.RUN_JS.label,
                    summary = formatToolCategorySummary(
                        category = category,
                        enabledTools = enabledTools,
                        activeProvider = activeProvider,
                        hasAnyConfiguredProvider = configuredProviders.isNotEmpty(),
                    ),
                    isEnabled = BuiltInToolId.RUN_JS in enabledTools,
                    settingsContentDescription = "配置脚本限制",
                    onToggle = onToggleQuickJs,
                    onOpenSettings = onManageQuickJs,
                )
                continue
            }

            if (category == ToolCategory.VISION) {
                val isEnabled = BuiltInToolId.READ_IMAGE in enabledTools
                val summary = formatToolCategorySummary(
                    category = category,
                    enabledTools = enabledTools,
                    activeProvider = activeProvider,
                    hasAnyConfiguredProvider = configuredProviders.isNotEmpty(),
                )
                Surface(
                    onClick = onToggleReadImage,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Image,
                            contentDescription = null,
                            tint = if (isEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(22.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(BuiltInToolId.READ_IMAGE.label, style = MaterialTheme.typography.bodyLarge)
                            Text(
                                summary,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Switch(checked = isEnabled, onCheckedChange = { onToggleReadImage() })
                    }
                }
                continue
            }

            val summary = when (category) {
                ToolCategory.INTERNET -> formatToolCategorySummary(
                    category = category,
                    enabledTools = enabledTools,
                    activeProvider = activeProvider,
                    hasAnyConfiguredProvider = configuredProviders.isNotEmpty(),
                )
                ToolCategory.CONNECTORS -> formatConnectorCategorySummary(
                    enabledConnectors = enabledConnectors,
                    connectorConfigs = connectorConfigs,
                )
                ToolCategory.WORKSPACE, ToolCategory.NETWORK, ToolCategory.VISION, ToolCategory.SCRIPTING -> ""
            }
            val isHighlighted = summary.startsWith("已启用")
            Surface(
                onClick = { onSelectCategory(category) },
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(
                        imageVector = when (category) {
                            ToolCategory.WORKSPACE -> Icons.Outlined.Folder
                            ToolCategory.INTERNET -> Icons.Outlined.Language
                            ToolCategory.NETWORK -> Icons.Outlined.Terminal
                            ToolCategory.CONNECTORS -> Icons.Outlined.Extension
                            ToolCategory.VISION -> Icons.Outlined.Image
                            ToolCategory.SCRIPTING -> Icons.Outlined.Code
                        },
                        contentDescription = null,
                        modifier = Modifier.size(22.dp),
                        tint = if (isHighlighted) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(category.label, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            text = summary,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (isHighlighted) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Icon(
                        imageVector = Icons.Outlined.ChevronRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(14.dp))
    }
}

@Composable
private fun StandaloneToolToggleCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    summary: String,
    isEnabled: Boolean,
    settingsContentDescription: String,
    onToggle: () -> Unit,
    onOpenSettings: () -> Unit,
    toggleEnabled: Boolean = true,
    actionIcon: androidx.compose.ui.graphics.vector.ImageVector = Icons.Outlined.Settings,
) {
    Surface(
        onClick = { if (toggleEnabled) onToggle() else onOpenSettings() },
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(14.dp),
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
                modifier = Modifier.size(22.dp),
                tint = if (isEnabled) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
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
                        MaterialTheme.colorScheme.onSurfaceVariant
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
                    modifier = Modifier.size(19.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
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
private fun InternetToolsDetailContent(
    state: ToolsSheetState,
    actions: ToolsSheetActions,
    onBack: () -> Unit,
) {
    val enabledTools = state.enabledTools
    val configuredProviders = state.configuredProviders
    val activeProvider = state.activeProvider
    val onToggleTool = actions.onToggleTool
    val onSelectProvider = actions.onSelectProvider
    val onManageProviders = actions.onManageProviders
    val fetchSupported = activeProvider?.supportsFetch != false
    val imageSearchSupported = activeProvider?.supportsImageSearch == true
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.size(36.dp),
            ) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回工具列表")
            }
            Text(ToolCategory.INTERNET.label, style = MaterialTheme.typography.titleMedium)
        }

        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onToggleTool(BuiltInToolId.WEB_SEARCH) }
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Outlined.Search, contentDescription = null, modifier = Modifier.size(20.dp))
                        Column {
                            Text(BuiltInToolId.WEB_SEARCH.label, style = MaterialTheme.typography.bodyLarge)
                            Text(
                                BuiltInToolId.WEB_SEARCH.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Switch(
                        checked = BuiltInToolId.WEB_SEARCH in enabledTools,
                        onCheckedChange = { onToggleTool(BuiltInToolId.WEB_SEARCH) },
                    )
                }

                RhoReveal(visible = imageSearchSupported) {
                    Column {
                        HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onToggleTool(BuiltInToolId.WEB_IMAGE_SEARCH) }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Outlined.ImageSearch, contentDescription = null, modifier = Modifier.size(20.dp))
                                Column {
                                    Text(BuiltInToolId.WEB_IMAGE_SEARCH.label, style = MaterialTheme.typography.bodyLarge)
                                    Text(
                                        BuiltInToolId.WEB_IMAGE_SEARCH.description,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            Switch(
                                checked = BuiltInToolId.WEB_IMAGE_SEARCH in enabledTools,
                                onCheckedChange = { onToggleTool(BuiltInToolId.WEB_IMAGE_SEARCH) },
                            )
                        }
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))

                RhoStateContent(
                    targetState = fetchSupported,
                    label = "internet_fetch_supported",
                ) { supported ->
                    if (supported) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onToggleTool(BuiltInToolId.WEB_FETCH) }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Outlined.Language, contentDescription = null, modifier = Modifier.size(20.dp))
                                Column {
                                    Text(BuiltInToolId.WEB_FETCH.label, style = MaterialTheme.typography.bodyLarge)
                                    Text(
                                        BuiltInToolId.WEB_FETCH.description,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            Switch(
                                checked = BuiltInToolId.WEB_FETCH in enabledTools,
                                onCheckedChange = { onToggleTool(BuiltInToolId.WEB_FETCH) },
                            )
                        }
                    } else {
                        Text(
                            text = "当前提供商（${activeProvider?.name.orEmpty()}）不支持网页抓取",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 8.dp),
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "共用提供商（单选）",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (configuredProviders.isEmpty()) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "尚未配置任何互联网工具提供商 API Key",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FilledTonalButton(onClick = onManageProviders) {
                        Icon(Icons.Outlined.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("去配置提供商")
                    }
                }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (provider in configuredProviders) {
                    val isSelected = provider.id == activeProvider?.id
                    Surface(
                        onClick = { onSelectProvider(provider.id) },
                        shape = RoundedCornerShape(12.dp),
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.secondaryContainer
                        } else {
                            MaterialTheme.colorScheme.surface
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            WebProviderIcon(kind = provider.kind, size = 22.dp)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(provider.name, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    text = buildList {
                                        if (provider.supportsSearch) add("搜索")
                                        if (provider.supportsImageSearch) add("搜图")
                                        if (provider.supportsFetch) add("抓取")
                                    }.let { caps -> if (caps.size == 1) "仅${caps.first()}" else caps.joinToString(" · ") },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            RadioButton(
                                selected = isSelected,
                                onClick = { onSelectProvider(provider.id) },
                            )
                        }
                    }
                }
            }
            TextButton(
                onClick = onManageProviders,
                modifier = Modifier.align(Alignment.End),
            ) {
                Icon(Icons.Outlined.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("管理互联网工具提供商")
            }
        }
        Spacer(modifier = Modifier.height(12.dp))
    }
}

@Composable
private fun ConnectorsToolsDetailContent(
    state: ToolsSheetState,
    actions: ToolsSheetActions,
    onBack: () -> Unit,
) {
    val enabledConnectors = state.enabledConnectors
    val connectorConfigs = state.connectorConfigs
    val onToggleConnector = actions.onToggleConnector
    val onManageConnectors = actions.onManageConnectors
    val onOpenConnectorDetail = actions.onOpenConnectorDetail
    val screenHeightDp = LocalConfiguration.current.screenHeightDp
    val maxListHeight = remember(screenHeightDp) {
        (screenHeightDp * 0.52f).dp.coerceIn(280.dp, 440.dp)
    }
    // Snapshot initial sort order when entering the sheet so enabled connectors appear first
    // without jumping under the user's finger while toggling switches.
    val orderedConnectors = remember {
        ConnectorId.entries.sortedWith(
            compareBy<ConnectorId> { it !in enabledConnectors }.thenBy { it.ordinal }
        )
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.size(36.dp),
            ) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回工具列表")
            }
            Text(ToolCategory.CONNECTORS.label, style = MaterialTheme.typography.titleMedium)
        }

        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = maxListHeight),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp, vertical = 6.dp),
            ) {
                itemsIndexed(orderedConnectors, key = { _, id -> id.name }) { idx, id ->
                    val cfg = connectorConfigs[id]
                    val isEnabled = id in enabledConnectors
                    val statusNote = when {
                        id == ConnectorId.MCP -> "自定义远程服务 · 命令：${id.commandName}"
                        id == ConnectorId.DEVICE -> "本机系统能力 · 命令：${id.commandName}"
                        !id.supportsAccountLogin -> "无需登录 · 命令：${id.commandName}"
                        cfg?.isLoggedIn == true -> "已登录${cfg.accountLabel?.let { "（$it）" }.orEmpty()} · 命令：${id.commandName}"
                        else -> "未登录 · 命令：${id.commandName}"
                    }
                    if (idx > 0) {
                        HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onToggleConnector(id) }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        ConnectorIcon(connectorId = id, size = 22.dp, enabled = isEnabled)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = id.label,
                                style = MaterialTheme.typography.bodyLarge,
                                color = if (isEnabled) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                                },
                            )
                            Text(
                                text = statusNote,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (onOpenConnectorDetail != null) {
                            IconButton(
                                onClick = { onOpenConnectorDetail(id) },
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Settings,
                                    contentDescription = "配置${id.label}",
                                    modifier = Modifier.size(19.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Switch(
                            checked = isEnabled,
                            onCheckedChange = { onToggleConnector(id) },
                        )
                    }
                }
            }
        }

        TextButton(
            onClick = onManageConnectors,
            modifier = Modifier.align(Alignment.End),
        ) {
            Icon(Icons.Outlined.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text("管理连接器与权限")
        }
        Spacer(modifier = Modifier.height(12.dp))
    }
}
