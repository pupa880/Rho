package app.rho.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.rho.BuildConfig
import app.rho.core.data.InjectedSystemPromptSection
import app.rho.core.model.ConnectorId
import app.rho.core.model.ToolCategory
import app.rho.ui.RhoScreen
import app.rho.ui.RhoViewModel
import app.rho.ui.motion.rememberOverlayTransitionSettled
import app.rho.ui.screens.AboutActions
import app.rho.ui.screens.AboutScreen
import app.rho.ui.screens.AboutUiState
import app.rho.ui.screens.CurlSettingsScreen
import app.rho.ui.screens.PermissionsSettingsActions
import app.rho.ui.screens.PermissionsSettingsScreen
import app.rho.ui.screens.PermissionsSettingsUiState
import app.rho.ui.screens.QuickJsSettingsScreen
import app.rho.ui.screens.RemindersSettingsScreen
import app.rho.ui.screens.SettingsActions
import app.rho.ui.screens.SettingsScreen
import app.rho.ui.screens.SettingsUiState
import app.rho.ui.screens.SystemPromptSettingsScreen
import app.rho.ui.screens.ToolsSettingsScreen
import app.rho.ui.screens.ToolsSettingsUiState
import app.rho.ui.screens.WorkspaceSettingsScreen
import app.rho.ui.screens.storage.ConversationStorageActions
import app.rho.ui.screens.storage.ConversationStorageScreen
import app.rho.ui.screens.storage.ConversationStorageUiState
import app.rho.ui.screens.storage.StorageUsageActions
import app.rho.ui.screens.storage.StorageUsageScreen
import app.rho.ui.screens.storage.StorageUsageUiState
import app.rho.ui.screens.usage.UsageStatsActions
import app.rho.ui.screens.usage.UsageStatsScreen
import app.rho.ui.screens.usage.UsageStatsUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun UsageStatsRoute(viewModel: RhoViewModel) {
    val events by viewModel.usageEvents.collectAsState()
    val conversations by viewModel.conversations.collectAsState()
    val providers by viewModel.providers.collectAsState()
    val webProviders by viewModel.webProviders.collectAsState()
    val settings by viewModel.settings.collectAsState()
    val scope = rememberCoroutineScope()
    val usageActions = remember(viewModel, scope) {
        UsageStatsActions(
            resolveModelPricing = viewModel::resolveModelPricing,
            resolveWebPricing = viewModel::resolveWebProviderPricing,
            onSaveModelPricing = viewModel::updateModelPricing,
            onSaveWebPricing = viewModel::updateWebProviderPricing,
            onUpdateDisplaySettings = viewModel::updateUsageDisplaySettings,
            onClearHistory = viewModel::clearUsageLedger,
            onOpenConversation = { id ->
                scope.launch {
                    viewModel.openConversation(id)
                    // Let underlying ChatScreen lay out the newly selected conversation while
                    // still covered so the slide-out transition stays smooth without dropped frames.
                    withFrameNanos {}
                    withFrameNanos {}
                    if (viewModel.currentScreen() == RhoScreen.UsageStats) {
                        viewModel.navigateBack()
                    }
                }
            },
            onOpenProviders = { viewModel.navigateTo(RhoScreen.Providers) },
            onOpenWebToolsSettings = { viewModel.navigateTo(RhoScreen.WebToolsSettings) },
            onBack = { viewModel.navigateBack() },
        )
    }
    UsageStatsScreen(
        state = UsageStatsUiState(
            events = events,
            conversations = conversations,
            providers = providers,
            webProviders = webProviders,
            convertToCny = settings.usageConvertToCny,
            usdToCnyRate = settings.usageUsdToCnyRate,
        ),
        actions = usageActions,
    )
}

@Composable
internal fun SettingsRoute(viewModel: RhoViewModel) {
    val settings by viewModel.settings.collectAsState()
    val providers by viewModel.providers.collectAsState()
    val conversationCount by viewModel.conversationCount.collectAsState()
    val transitionSettled = rememberOverlayTransitionSettled()
    var pendingReminderCount by remember { mutableStateOf(0) }
    var reminderRefreshTick by remember { mutableStateOf(0) }
    var loadedReminderCountOnce by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { reminderRefreshTick++ }
    LaunchedEffect(transitionSettled, reminderRefreshTick) {
        if (!transitionSettled && !loadedReminderCountOnce) return@LaunchedEffect
        pendingReminderCount = viewModel.loadDeviceReminders().size
        loadedReminderCountOnce = true
    }
    val availableUpdateVersion = remember(settings.cachedLatestRelease) {
        settings.cachedLatestRelease
            ?.takeIf { it.isNewerThan(BuildConfig.VERSION_NAME) }
            ?.versionName
    }
    val settingsActions = remember(viewModel) {
        SettingsActions(
            onThemeModeChange = viewModel::setThemeMode,
            onWidgetVisualizationChange = viewModel::setWidgetVisualizationEnabled,
            onExportBackup = viewModel::exportBackupToUri,
            onParseBackup = viewModel::parseBackupFromUri,
            onApplyBackup = viewModel::applyImportedBackup,
            onDiscardBackup = viewModel::discardPendingBackup,
            onOpenProviders = { viewModel.navigateTo(RhoScreen.Providers) },
            onOpenTools = { viewModel.navigateTo(RhoScreen.ToolsSettings) },
            onOpenPermissions = { viewModel.navigateTo(RhoScreen.PermissionsSettings) },
            onOpenReminders = { viewModel.navigateTo(RhoScreen.RemindersSettings) },
            onOpenSystemPrompt = { viewModel.navigateTo(RhoScreen.SystemPromptSettings) },
            onOpenStorageUsage = { viewModel.navigateTo(RhoScreen.StorageUsage) },
            onOpenAbout = { viewModel.navigateTo(RhoScreen.About) },
            onBack = { viewModel.navigateBack() },
        )
    }
    SettingsScreen(
        state = SettingsUiState(
            providerCount = providers.size,
            conversationCount = conversationCount,
            themeMode = settings.themeMode,
            systemPrompt = settings.systemPrompt,
            widgetVisualizationEnabled = settings.widgetVisualizationEnabled,
            autoApprovedDeviceScopeCount = settings.autoApprovedDeviceScopes.size,
            pendingReminderCount = pendingReminderCount,
            availableUpdateVersion = availableUpdateVersion,
        ),
        actions = settingsActions,
    )
}

@Composable
internal fun PermissionsSettingsRoute(viewModel: RhoViewModel) {
    val settings by viewModel.settings.collectAsState()
    val enabledConnectors by viewModel.activeEnabledConnectors.collectAsState()
    val permissionsActions = remember(viewModel) {
        PermissionsSettingsActions(
            onWebPreviewNetworkPolicyChange = viewModel::setWebPreviewNetworkPolicy,
            onToggleDeviceScope = viewModel::setDeviceApprovalScopeAllowed,
            onResetAllDeviceScopes = viewModel::clearAutoApprovedDeviceScopes,
            onOpenDeviceConnector = { viewModel.navigateTo(RhoScreen.ConnectorDetail(ConnectorId.DEVICE)) },
            onBack = { viewModel.navigateBack() },
        )
    }
    PermissionsSettingsScreen(
        state = PermissionsSettingsUiState(
            webPreviewNetworkPolicy = settings.webPreviewNetworkPolicy,
            autoApprovedDeviceScopes = settings.autoApprovedDeviceScopes,
            isDeviceConnectorEnabled = ConnectorId.DEVICE in enabledConnectors ||
                ConnectorId.DEVICE in settings.defaultEnabledConnectors,
        ),
        actions = permissionsActions,
    )
}

@Composable
internal fun RemindersSettingsRoute(viewModel: RhoViewModel) {
    val settings by viewModel.settings.collectAsState()
    val enabledConnectors by viewModel.activeEnabledConnectors.collectAsState()
    RemindersSettingsScreen(
        isDeviceConnectorEnabled = ConnectorId.DEVICE in enabledConnectors ||
            ConnectorId.DEVICE in settings.defaultEnabledConnectors,
        onLoadReminders = viewModel::loadDeviceReminders,
        onCancelReminder = viewModel::cancelDeviceReminder,
        onOpenDeviceConnector = { viewModel.navigateTo(RhoScreen.ConnectorDetail(ConnectorId.DEVICE)) },
        onBack = { viewModel.navigateBack() },
    )
}

@Composable
internal fun ToolsSettingsRoute(viewModel: RhoViewModel) {
    val settings by viewModel.settings.collectAsState()
    val webProviders by viewModel.webProviders.collectAsState()
    val mcpServers by viewModel.mcpServers.collectAsState()
    val configuredCount = webProviders.count { it.isConfigured }
    val activeWebName = webProviders
        .firstOrNull { it.id == settings.activeWebProviderId && it.isConfigured }
        ?.name
    ToolsSettingsScreen(
        state = ToolsSettingsUiState(
            activeWebProviderName = activeWebName,
            configuredWebProviderCount = configuredCount,
            enabledConnectorCount = settings.defaultEnabledConnectors.size,
            totalConnectorCount = ConnectorId.entries.size,
            mcpServerCount = mcpServers.size,
            enabledMcpServerCount = mcpServers.count { it.enabled },
            defaultEnabledTools = settings.defaultEnabledTools,
            quickJsConfig = settings.quickJsConfig,
            curlConfig = settings.curlConfig,
            workspaceConfig = settings.workspaceConfig,
        ),
        onOpenCategory = { category ->
            when (category) {
                ToolCategory.WORKSPACE -> viewModel.navigateTo(RhoScreen.WorkspaceSettings)
                ToolCategory.INTERNET -> viewModel.navigateTo(RhoScreen.WebToolsSettings)
                ToolCategory.NETWORK -> viewModel.navigateTo(RhoScreen.CurlSettings)
                ToolCategory.CONNECTORS -> viewModel.navigateTo(RhoScreen.ConnectorsSettings)
                ToolCategory.VISION -> Unit
                ToolCategory.SCRIPTING -> viewModel.navigateTo(RhoScreen.QuickJsSettings)
            }
        },
        onOpenMcp = { viewModel.navigateTo(RhoScreen.McpSettings) },
        onBack = { viewModel.navigateBack() },
    )
}

@Composable
internal fun QuickJsSettingsRoute(viewModel: RhoViewModel) {
    val settings by viewModel.settings.collectAsState()
    QuickJsSettingsScreen(
        config = settings.quickJsConfig,
        onSave = viewModel::updateQuickJsConfig,
        onBack = { viewModel.navigateBack() },
    )
}

@Composable
internal fun CurlSettingsRoute(viewModel: RhoViewModel) {
    val settings by viewModel.settings.collectAsState()
    CurlSettingsScreen(
        config = settings.curlConfig,
        onSave = viewModel::updateCurlConfig,
        onBack = { viewModel.navigateBack() },
    )
}

@Composable
internal fun WorkspaceSettingsRoute(viewModel: RhoViewModel) {
    val settings by viewModel.settings.collectAsState()
    WorkspaceSettingsScreen(
        config = settings.workspaceConfig,
        onSave = viewModel::updateWorkspaceConfig,
        onBack = { viewModel.navigateBack() },
    )
}

@Composable
internal fun SystemPromptSettingsRoute(viewModel: RhoViewModel) {
    val settings by viewModel.settings.collectAsState()
    val connectorConfigs by viewModel.connectorConfigs.collectAsState()
    val previewKey = remember(
        settings.widgetVisualizationEnabled,
        settings.defaultEnabledTools,
        settings.defaultEnabledConnectors,
        settings.quickJsConfig,
        settings.curlConfig,
        settings.activeWebProviderId,
        connectorConfigs,
    ) {
        listOf(
            settings.widgetVisualizationEnabled,
            settings.defaultEnabledTools,
            settings.defaultEnabledConnectors,
            settings.quickJsConfig,
            settings.curlConfig,
            settings.activeWebProviderId,
            connectorConfigs,
        )
    }
    val transitionSettled = rememberOverlayTransitionSettled()
    val injectedSections by produceState<List<InjectedSystemPromptSection>?>(
        initialValue = null,
        key1 = previewKey,
        key2 = transitionSettled,
    ) {
        if (!transitionSettled && value == null) return@produceState
        value = withContext(Dispatchers.Default) {
            viewModel.systemPromptPreviewSections()
        }
    }
    SystemPromptSettingsScreen(
        systemPrompt = settings.systemPrompt,
        injectedSections = injectedSections,
        onSave = viewModel::setSystemPrompt,
        onBack = { viewModel.navigateBack() },
    )
}

@Composable
internal fun StorageUsageRoute(viewModel: RhoViewModel) {
    val storageRevision by viewModel.storageRevision.collectAsState()
    val conversationCount by viewModel.conversationCount.collectAsState()
    val storageActions = remember(viewModel) {
        StorageUsageActions(
            onScanStorage = viewModel::scanStorageUsage,
            onClearCaches = viewModel::clearAppCaches,
            onPruneOrphans = viewModel::pruneOrphanStorage,
            onOpenConversationStorage = { convId ->
                viewModel.navigateTo(RhoScreen.ConversationStorage(convId))
            },
            onOpenWorkspaceSettings = { viewModel.navigateTo(RhoScreen.WorkspaceSettings) },
            onBack = { viewModel.navigateBack() },
        )
    }
    StorageUsageScreen(
        state = StorageUsageUiState(
            storageRevision = storageRevision,
            conversationCount = conversationCount,
        ),
        actions = storageActions,
    )
}

@Composable
internal fun ConversationStorageRoute(
    screen: RhoScreen.ConversationStorage,
    viewModel: RhoViewModel,
) {
    val settings by viewModel.settings.collectAsState()
    val storageRevision by viewModel.storageRevision.collectAsState()
    val scope = rememberCoroutineScope()
    val workspaceRoot = remember(screen.conversationId) {
        viewModel.workspaceDirFor(screen.conversationId)
    }
    val convStorageActions = remember(viewModel, scope) {
        ConversationStorageActions(
            onLoadDetail = viewModel::loadConversationStorageDetail,
            onImportFile = viewModel::importFileToWorkspace,
            onDeleteFile = viewModel::deleteWorkspaceFile,
            onClearWorkspace = viewModel::clearConversationWorkspace,
            onClearToolImages = viewModel::clearConversationToolImages,
            onDeleteConversation = viewModel::deleteConversation,
            onOpenConversation = { convId ->
                scope.launch {
                    viewModel.openConversation(convId)
                    withFrameNanos {}
                    withFrameNanos {}
                    viewModel.navigateToChat()
                }
            },
            onOpenCodeViewer = { code, language ->
                viewModel.navigateTo(RhoScreen.CodeViewer(code = code, language = language))
            },
            onOpenWorkspaceSettings = { viewModel.navigateTo(RhoScreen.WorkspaceSettings) },
            onBack = { viewModel.navigateBack() },
        )
    }
    ConversationStorageScreen(
        state = ConversationStorageUiState(
            conversationId = screen.conversationId,
            workspaceRoot = workspaceRoot,
            workspaceConfig = settings.workspaceConfig,
            storageRevision = storageRevision,
        ),
        actions = convStorageActions,
    )
}

@Composable
internal fun AboutRoute(viewModel: RhoViewModel) {
    val settings by viewModel.settings.collectAsState()
    val registryRefreshing by viewModel.registryRefreshing.collectAsState()
    val updateChecking by viewModel.updateChecking.collectAsState()
    val updateCheckError by viewModel.updateCheckError.collectAsState()
    val statusBanner by viewModel.statusBanner.collectAsState()
    LaunchedEffect(settings.cachedLatestRelease?.versionName) {
        settings.cachedLatestRelease?.takeIf { it.isNewerThan(BuildConfig.VERSION_NAME) }
            ?.let { viewModel.markUpdatePromptShown(it.versionName) }
    }
    val aboutActions = remember(viewModel) {
        AboutActions(
            onCheckUpdate = { viewModel.checkAppUpdate(silent = false) },
            onToggleAutoCheckUpdates = viewModel::setAutoCheckUpdatesEnabled,
            onDismissUpdateError = viewModel::clearUpdateCheckError,
            onDismissBanner = viewModel::clearStatusBanner,
            onRefreshRegistry = viewModel::refreshModelRegistry,
            onBack = { viewModel.navigateBack() },
        )
    }
    AboutScreen(
        state = AboutUiState(
            currentVersion = BuildConfig.VERSION_NAME,
            autoCheckUpdatesEnabled = settings.autoCheckUpdatesEnabled,
            lastUpdateCheckAt = settings.lastUpdateCheckAt,
            cachedLatestRelease = settings.cachedLatestRelease,
            updateChecking = updateChecking,
            updateCheckError = updateCheckError,
            registryUpdatedAt = settings.registryUpdatedAt,
            registryRefreshing = registryRefreshing,
            statusBanner = statusBanner,
        ),
        actions = aboutActions,
    )
}
