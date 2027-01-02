package app.rho.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import app.rho.core.model.BuiltInWebProviderPresets
import app.rho.core.model.ConnectorConfig
import app.rho.core.model.ConnectorId
import app.rho.ui.RhoScreen
import app.rho.ui.RhoViewModel
import app.rho.ui.screens.BiliLoginActions
import app.rho.ui.screens.BiliLoginScreen
import app.rho.ui.screens.ConnectorCacheUiState
import app.rho.ui.screens.ConnectorDetailActions
import app.rho.ui.screens.ConnectorDetailScreen
import app.rho.ui.screens.ConnectorDetailUiState
import app.rho.ui.screens.ConnectorWebViewLoginConfigs
import app.rho.ui.screens.ConnectorWebViewLoginScreen
import app.rho.ui.screens.ConnectorsSettingsActions
import app.rho.ui.screens.ConnectorsSettingsScreen
import app.rho.ui.screens.ConnectorsSettingsUiState
import app.rho.ui.screens.CoolapkAccessActions
import app.rho.ui.screens.CoolapkAccessScreen
import app.rho.ui.screens.DeviceOsPermissionsActions
import app.rho.ui.screens.McpSettingsActions
import app.rho.ui.screens.McpSettingsScreen
import app.rho.ui.screens.McpSettingsUiState
import app.rho.ui.screens.ProviderEditorScreen
import app.rho.ui.screens.ProvidersListScreen
import app.rho.ui.screens.WebProviderEditorActions
import app.rho.ui.screens.WebProviderEditorScreen
import app.rho.ui.screens.WebProviderEditorUiState
import app.rho.ui.screens.WebToolsSettingsScreen

@Composable
internal fun ConnectorsSettingsRoute(viewModel: RhoViewModel) {
    val connectorConfigs by viewModel.connectors.connectorConfigs.collectAsState()
    val settings by viewModel.settings.appSettings.collectAsState()
    val cacheStats by viewModel.connectors.connectorCacheStats.collectAsState()
    val enabledConnectors by viewModel.chat.activeEnabledConnectors.collectAsState()
    ConnectorsSettingsScreen(
        state = ConnectorsSettingsUiState(
            connectorConfigs = connectorConfigs,
            enabledConnectors = enabledConnectors,
            permissionsFor = viewModel.connectors::permissionsForConnector,
            cacheState = ConnectorCacheUiState(
                enabled = settings.connectorCacheEnabled,
                stats = cacheStats,
            ),
        ),
        actions = ConnectorsSettingsActions(
            onToggleCacheEnabled = viewModel.connectors::setConnectorCacheEnabled,
            onRefreshCacheStats = viewModel.connectors::refreshConnectorCacheStats,
            onClearCache = viewModel.connectors::clearConnectorCache,
            onOpenConnector = { id ->
                if (id == ConnectorId.MCP) {
                    viewModel.navigateTo(RhoScreen.McpSettings)
                } else {
                    viewModel.navigateTo(RhoScreen.ConnectorDetail(id))
                }
            },
            onBack = { viewModel.navigateBack() },
        ),
    )
}

@Composable
internal fun McpSettingsRoute(viewModel: RhoViewModel) {
    val mcpServers by viewModel.connectors.mcpServers.collectAsState()
    val enabledConnectors by viewModel.chat.activeEnabledConnectors.collectAsState()
    val howItWorksText = remember(viewModel) { viewModel.connectors.connectorHowItWorksText(ConnectorId.MCP) }
    McpSettingsScreen(
        state = McpSettingsUiState(
            servers = mcpServers,
            isConnectorEnabled = ConnectorId.MCP in enabledConnectors,
            howItWorksText = howItWorksText,
        ),
        actions = McpSettingsActions(
            onToggleConnectorEnabled = { enabled ->
                viewModel.connectors.setConnectorEnabled(ConnectorId.MCP, enabled)
            },
            loadSecret = viewModel.connectors::loadMcpSecret,
            onSaveServer = viewModel.connectors::saveMcpServer,
            onDeleteServer = viewModel.connectors::deleteMcpServer,
            onToggleServer = viewModel.connectors::toggleMcpServer,
            onToggleTool = viewModel.connectors::toggleMcpTool,
            onTestServer = viewModel.connectors::testMcpServer,
            onBack = { viewModel.navigateBack() },
        ),
    )
}

@Composable
internal fun ConnectorDetailRoute(
    screen: RhoScreen.ConnectorDetail,
    viewModel: RhoViewModel,
) {
    val connectorConfigs by viewModel.connectors.connectorConfigs.collectAsState()
    val enabledConnectors by viewModel.chat.activeEnabledConnectors.collectAsState()
    val biliAutoRefresh by viewModel.connectors.biliAutoRefreshEnabled.collectAsState()
    val cfg = connectorConfigs[screen.connectorId] ?: ConnectorConfig(id = screen.connectorId)
    val permissions = remember(viewModel, screen.connectorId) {
        viewModel.connectors.permissionsForConnector(screen.connectorId)
    }
    val howItWorksText = remember(viewModel, screen.connectorId) {
        viewModel.connectors.connectorHowItWorksText(screen.connectorId)
    }
    val deviceActions = remember(viewModel, screen.connectorId) {
        if (screen.connectorId == ConnectorId.DEVICE) {
            DeviceOsPermissionsActions(
                loadStatuses = viewModel.connectors::devicePermissionStatuses,
                isGranted = viewModel.connectors::isDevicePermissionGranted,
                openExactAlarmSettings = viewModel.connectors::openExactAlarmSettings,
                openAppPermissionSettings = viewModel.connectors::openAppPermissionSettings,
                openApprovalSettings = { viewModel.navigateTo(RhoScreen.PermissionsSettings) },
                openReminders = { viewModel.navigateTo(RhoScreen.RemindersSettings) },
            )
        } else {
            null
        }
    }
    ConnectorDetailScreen(
        state = ConnectorDetailUiState(
            connectorId = screen.connectorId,
            config = cfg,
            isEnabled = screen.connectorId in enabledConnectors,
            permissions = permissions,
            howItWorksText = howItWorksText,
            autoRefreshEnabled = screen.connectorId == ConnectorId.BILIBILI && biliAutoRefresh,
        ),
        actions = ConnectorDetailActions(
            onToggleEnabled = { enabled ->
                viewModel.connectors.setConnectorEnabled(screen.connectorId, enabled)
            },
            onTogglePermission = { permId ->
                viewModel.connectors.toggleConnectorPermission(screen.connectorId, permId)
            },
            onSetPermissions = { permIds, enabled ->
                viewModel.connectors.setConnectorPermissions(screen.connectorId, permIds, enabled)
            },
            onLogin = { viewModel.navigateTo(RhoScreen.ConnectorLogin(screen.connectorId)) },
            onLogout = { viewModel.connectors.logoutConnector(screen.connectorId) },
            onBack = { viewModel.navigateBack() },
            devicePermissionsActions = deviceActions,
        ),
    )
}

@Composable
internal fun ConnectorLoginRoute(
    screen: RhoScreen.ConnectorLogin,
    viewModel: RhoViewModel,
) {
    when (screen.connectorId) {
        ConnectorId.BILIBILI -> {
            val biliActions = remember(viewModel) {
                BiliLoginActions(
                    generateQr = viewModel.connectors::generateBiliQrLogin,
                    pollQr = viewModel.connectors::pollBiliQrLogin,
                    loginByPassword = viewModel.connectors::loginBiliByPassword,
                    sendSmsCode = viewModel.connectors::sendBiliSmsCode,
                    loginBySms = viewModel.connectors::loginBiliBySms,
                    preCapture = viewModel.connectors::preCaptureBiliGeetest,
                    sendRiskSmsCode = viewModel.connectors::sendBiliRiskSmsCode,
                    verifyRiskSmsAndLogin = viewModel.connectors::verifyBiliRiskSmsAndLogin,
                    saveCredential = viewModel.connectors::saveBiliCredential,
                )
            }
            BiliLoginScreen(
                actions = biliActions,
                onLoginSuccess = { viewModel.navigateBack() },
                onBack = { viewModel.navigateBack() },
            )
        }
        ConnectorId.DOUBAN -> ConnectorWebViewLoginScreen(
            config = ConnectorWebViewLoginConfigs.DOUBAN,
            onSaveCookie = viewModel.connectors::saveDoubanCookie,
            onLoginSuccess = { viewModel.navigateBack() },
            onBack = { viewModel.navigateBack() },
        )
        ConnectorId.HUPU -> ConnectorWebViewLoginScreen(
            config = ConnectorWebViewLoginConfigs.HUPU,
            onSaveCookie = viewModel.connectors::saveHupuCookie,
            onLoginSuccess = { viewModel.navigateBack() },
            onBack = { viewModel.navigateBack() },
        )
        ConnectorId.WEIBO -> ConnectorWebViewLoginScreen(
            config = ConnectorWebViewLoginConfigs.WEIBO,
            onSaveCookie = viewModel.connectors::saveWeiboCookie,
            onLoginSuccess = { viewModel.navigateBack() },
            onBack = { viewModel.navigateBack() },
        )
        ConnectorId.ZHIHU -> ConnectorWebViewLoginScreen(
            config = ConnectorWebViewLoginConfigs.ZHIHU,
            onSaveCookie = viewModel.connectors::saveZhihuCookie,
            onLoginSuccess = { viewModel.navigateBack() },
            onBack = { viewModel.navigateBack() },
        )
        ConnectorId.TIEBA -> ConnectorWebViewLoginScreen(
            config = ConnectorWebViewLoginConfigs.TIEBA,
            onSaveCookie = viewModel.connectors::saveTiebaCookie,
            onLoginSuccess = { viewModel.navigateBack() },
            onBack = { viewModel.navigateBack() },
        )
        ConnectorId.COOLAPK -> CoolapkAccessScreen(
            actions = remember(viewModel) {
                CoolapkAccessActions(
                    viewModel.connectors::saveCoolapkCookie,
                    viewModel.connectors::prepareCoolapkVerification,
                    viewModel.connectors::completeCoolapkVerification,
                    viewModel.connectors::finishCoolapkVerification,
                )
            },
            onSuccess = { viewModel.navigateBack() },
            onBack = { viewModel.navigateBack() },
        )
        ConnectorId.TONGHUASHUN, ConnectorId.MCP, ConnectorId.DEVICE -> Unit
    }
}

@Composable
internal fun CoolapkVerificationRoute(viewModel: RhoViewModel) {
    CoolapkAccessScreen(
        actions = remember(viewModel) {
            CoolapkAccessActions(
                viewModel.connectors::saveCoolapkCookie,
                viewModel.connectors::prepareCoolapkVerification,
                viewModel.connectors::completeCoolapkVerification,
                viewModel.connectors::finishCoolapkVerification,
            )
        },
        onSuccess = { viewModel.navigateBack() },
        onBack = { viewModel.navigateBack() },
        startWithVerification = true,
    )
}

@Composable
internal fun WebToolsSettingsRoute(viewModel: RhoViewModel) {
    val settings by viewModel.settings.appSettings.collectAsState()
    val webProviders by viewModel.settings.webProviders.collectAsState()
    WebToolsSettingsScreen(
        webProviders = webProviders,
        activeWebProviderId = settings.activeWebProviderId,
        onSelectActive = viewModel.settings::selectWebProvider,
        onEditPreset = { kind -> viewModel.navigateTo(RhoScreen.WebProviderEditor(kind)) },
        onBack = { viewModel.navigateBack() },
    )
}

@Composable
internal fun WebProviderEditorRoute(
    screen: RhoScreen.WebProviderEditor,
    viewModel: RhoViewModel,
) {
    val settings by viewModel.settings.appSettings.collectAsState()
    val providers by viewModel.settings.providers.collectAsState()
    val webProviders by viewModel.settings.webProviders.collectAsState()
    val preset = BuiltInWebProviderPresets.byKind(screen.kind)
    val existing = webProviders.firstOrNull { it.kind == screen.kind }
    val isActive = existing != null && existing.id == settings.activeWebProviderId && existing.isConfigured
    WebProviderEditorScreen(
        state = WebProviderEditorUiState(
            preset = preset,
            existing = existing,
            isCurrentlyActive = isActive,
            llmProviders = providers,
        ),
        actions = WebProviderEditorActions(
            onTestSearch = viewModel.settings::testWebSearch,
            onTestFetch = viewModel.settings::testWebFetch,
            onSave = { config, setActive ->
                viewModel.settings.saveWebProvider(config, setActive = setActive)
                viewModel.navigateBack()
            },
            onDelete = existing?.let { cfg ->
                {
                    viewModel.settings.deleteWebProvider(cfg.id)
                    viewModel.navigateBack()
                }
            },
            onBack = { viewModel.navigateBack() },
        ),
    )
}

@Composable
internal fun ProvidersRoute(viewModel: RhoViewModel) {
    val providers by viewModel.settings.providers.collectAsState()
    ProvidersListScreen(
        providers = providers,
        onAddProvider = { viewModel.navigateTo(RhoScreen.ProviderEditor(null)) },
        onEditProvider = { p -> viewModel.navigateTo(RhoScreen.ProviderEditor(p.id)) },
        onBack = { viewModel.navigateBack() },
    )
}

@Composable
internal fun ProviderEditorRoute(
    screen: RhoScreen.ProviderEditor,
    viewModel: RhoViewModel,
) {
    val providers by viewModel.settings.providers.collectAsState()
    val existing = screen.editingProviderId?.let { id ->
        providers.firstOrNull { it.id == id }
    }
    ProviderEditorScreen(
        existing = existing,
        lookupCapabilities = viewModel.settings::lookupCapabilities,
        onFetchModels = viewModel.settings::fetchModels,
        onTestModel = viewModel.settings::testModel,
        onSave = { updated ->
            viewModel.settings.saveProvider(updated)
            viewModel.navigateBack()
        },
        onDelete = existing?.let { p ->
            {
                viewModel.settings.deleteProvider(p.id)
                viewModel.navigateBack()
            }
        },
        onBack = { viewModel.navigateBack() },
    )
}
