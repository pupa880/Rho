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
import app.rho.core.model.ConnectorId
import app.rho.core.model.InjectedSystemPromptSection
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
    val events by viewModel.settings.usageEvents.collectAsState()
    val conversations by viewModel.chat.conversations.collectAsState()
    val providers by viewModel.settings.providers.collectAsState()
    val webProviders by viewModel.settings.webProviders.collectAsState()
    val settings by viewModel.settings.appSettings.collectAsState()
    val scope = rememberCoroutineScope()
    val usageActions = remember(viewModel, scope) {
        UsageStatsActions(
            onAggregateUsage = viewModel.settings::aggregateUsage,
            resolveModelPricing = viewModel.settings::resolveModelPricing,
            resolveWebPricing = viewModel.settings::resolveWebProviderPricing,
            onSaveModelPricing = viewModel.settings::updateModelPricing,
            onSaveWebPricing = viewModel.settings::updateWebProviderPricing,
            onUpdateDisplaySettings = viewModel.settings::updateUsageDisplaySettings,
            onClearHistory = viewModel.settings::clearUsageLedger,
            onOpenConversation = { id ->
                scope.launch {
                    viewModel.chat.openConversation(id)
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
    val settings by viewModel.settings.appSettings.collectAsState()
    val providers by viewModel.settings.providers.collectAsState()
    val conversationCount by viewModel.chat.conversationCount.collectAsState()
    val transitionSettled = rememberOverlayTransitionSettled()
    var pendingReminderCount by remember { mutableStateOf(0) }
    var reminderRefreshTick by remember { mutableStateOf(0) }
    var loadedReminderCountOnce by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { reminderRefreshTick++ }
    LaunchedEffect(transitionSettled, reminderRefreshTick) {
        if (!transitionSettled && !loadedReminderCountOnce) return@LaunchedEffect
        pendingReminderCount = viewModel.connectors.loadDeviceReminders().size
        loadedReminderCountOnce = true
    }
    val availableUpdateVersion = remember(settings.cachedLatestRelease) {
        settings.cachedLatestRelease
            ?.takeIf { it.isNewerThan(BuildConfig.VERSION_NAME) }
            ?.versionName
    }
    val settingsActions = remember(viewModel) {
        SettingsActions(
            onThemeModeChange = viewModel.settings::setThemeMode,
            onWidgetVisualizationChange = viewModel.settings::setWidgetVisualizationEnabled,
            onExportBackup = viewModel.settings::exportBackupToUri,
            onParseBackup = viewModel.settings::parseBackupFromUri,
            onApplyBackup = viewModel.settings::applyImportedBackup,
            onDiscardBackup = viewModel.settings::discardPendingBackup,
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
    val settings by viewModel.settings.appSettings.collectAsState()
    val enabledConnectors by viewModel.chat.activeEnabledConnectors.collectAsState()
    val permissionsActions = remember(viewModel) {
        PermissionsSettingsActions(
            onWebPreviewNetworkPolicyChange = viewModel.settings::setWebPreviewNetworkPolicy,
            onToggleDeviceScope = viewModel.connectors::setDeviceApprovalScopeAllowed,
            onResetAllDeviceScopes = viewModel.connectors::clearAutoApprovedDeviceScopes,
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
    val settings by viewModel.settings.appSettings.collectAsState()
    val enabledConnectors by viewModel.chat.activeEnabledConnectors.collectAsState()
    RemindersSettingsScreen(
        isDeviceConnectorEnabled = ConnectorId.DEVICE in enabledConnectors ||
            ConnectorId.DEVICE in settings.defaultEnabledConnectors,
        onLoadReminders = viewModel.connectors::loadDeviceReminders,
        onCancelReminder = viewModel.connectors::cancelDeviceReminder,
        onOpenDeviceConnector = { viewModel.navigateTo(RhoScreen.ConnectorDetail(ConnectorId.DEVICE)) },
        onBack = { viewModel.navigateBack() },
    )
}

@Composable
internal fun ToolsSettingsRoute(viewModel: RhoViewModel) {
    val settings by viewModel.settings.appSettings.collectAsState()
    val webProviders by viewModel.settings.webProviders.collectAsState()
    val mcpServers by viewModel.connectors.mcpServers.collectAsState()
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
    val settings by viewModel.settings.appSettings.collectAsState()
    QuickJsSettingsScreen(
        config = settings.quickJsConfig,
        onSave = viewModel.settings::updateQuickJsConfig,
        onBack = { viewModel.navigateBack() },
    )
}

@Composable
internal fun CurlSettingsRoute(viewModel: RhoViewModel) {
    val settings by viewModel.settings.appSettings.collectAsState()
    CurlSettingsScreen(
        config = settings.curlConfig,
        onSave = viewModel.settings::updateCurlConfig,
        onBack = { viewModel.navigateBack() },
    )
}

@Composable
internal fun WorkspaceSettingsRoute(viewModel: RhoViewModel) {
    val settings by viewModel.settings.appSettings.collectAsState()
    WorkspaceSettingsScreen(
        config = settings.workspaceConfig,
        onSave = viewModel.settings::updateWorkspaceConfig,
        onBack = { viewModel.navigateBack() },
    )
}

@Composable
internal fun SystemPromptSettingsRoute(viewModel: RhoViewModel) {
    val settings by viewModel.settings.appSettings.collectAsState()
    val connectorConfigs by viewModel.connectors.connectorConfigs.collectAsState()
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
            viewModel.settings.systemPromptPreviewSections()
        }
    }
    SystemPromptSettingsScreen(
        systemPrompt = settings.systemPrompt,
        injectedSections = injectedSections,
        onSave = viewModel.settings::setSystemPrompt,
        onBack = { viewModel.navigateBack() },
    )
}

@Composable
internal fun StorageUsageRoute(viewModel: RhoViewModel) {
    val storageRevision by viewModel.storageRevision.collectAsState()
    val conversationCount by viewModel.chat.conversationCount.collectAsState()
    val storageActions = remember(viewModel) {
        StorageUsageActions(
            onScanStorage = viewModel.settings::scanStorageUsage,
            onClearCaches = viewModel.settings::clearAppCaches,
            onPruneOrphans = viewModel.settings::pruneOrphanStorage,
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
    val settings by viewModel.settings.appSettings.collectAsState()
    val storageRevision by viewModel.storageRevision.collectAsState()
    val scope = rememberCoroutineScope()
    val workspaceRoot = remember(screen.conversationId) {
        viewModel.settings.workspaceDirFor(screen.conversationId)
    }
    val convStorageActions = remember(viewModel, scope) {
        ConversationStorageActions(
            onLoadDetail = viewModel.settings::loadConversationStorageDetail,
            onImportFile = viewModel.settings::importFileToWorkspace,
            onDeleteFile = viewModel.settings::deleteWorkspaceFile,
            onClearWorkspace = viewModel.settings::clearConversationWorkspace,
            onClearToolImages = viewModel.settings::clearConversationToolImages,
            onDeleteConversation = viewModel::deleteConversation,
            onOpenConversation = { convId ->
                scope.launch {
                    viewModel.chat.openConversation(convId)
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
    val settings by viewModel.settings.appSettings.collectAsState()
    val registryRefreshing by viewModel.settings.registryRefreshing.collectAsState()
    val updateChecking by viewModel.settings.updateChecking.collectAsState()
    val updateCheckError by viewModel.settings.updateCheckError.collectAsState()
    val statusBanner by viewModel.statusBanner.collectAsState()
    LaunchedEffect(settings.cachedLatestRelease?.versionName) {
        settings.cachedLatestRelease?.takeIf { it.isNewerThan(BuildConfig.VERSION_NAME) }
            ?.let { viewModel.settings.markUpdatePromptShown(it.versionName) }
    }
    val aboutActions = remember(viewModel) {
        AboutActions(
            onCheckUpdate = { viewModel.settings.checkAppUpdate(silent = false) },
            onToggleAutoCheckUpdates = viewModel.settings::setAutoCheckUpdatesEnabled,
            onDismissUpdateError = viewModel.settings::clearUpdateCheckError,
            onDismissBanner = viewModel::clearStatusBanner,
            onRefreshRegistry = viewModel.settings::refreshModelRegistry,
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
