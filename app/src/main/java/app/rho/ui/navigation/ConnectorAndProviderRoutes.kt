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
import app.rho.ui.screens.ConnectorsSettingsScreen
import app.rho.ui.screens.CoolapkAccessActions
import app.rho.ui.screens.CoolapkAccessScreen
import app.rho.ui.screens.DeviceOsPermissionsActions
import app.rho.ui.screens.McpSettingsScreen
import app.rho.ui.screens.ProviderEditorScreen
import app.rho.ui.screens.ProvidersListScreen
import app.rho.ui.screens.WebProviderEditorScreen
import app.rho.ui.screens.WebToolsSettingsScreen

@Composable
internal fun ConnectorsSettingsRoute(viewModel: RhoViewModel) {
    val connectorConfigs by viewModel.connectorConfigs.collectAsState()
    val settings by viewModel.settings.collectAsState()
    val cacheStats by viewModel.connectorCacheStats.collectAsState()
    val enabledConnectors by viewModel.activeEnabledConnectors.collectAsState()
    ConnectorsSettingsScreen(
        connectorConfigs = connectorConfigs,
        enabledConnectors = enabledConnectors,
        permissionsFor = viewModel::permissionsForConnector,
        cacheState = ConnectorCacheUiState(
            enabled = settings.connectorCacheEnabled,
            stats = cacheStats,
        ),
        onToggleCacheEnabled = viewModel::setConnectorCacheEnabled,
        onRefreshCacheStats = viewModel::refreshConnectorCacheStats,
        onClearCache = viewModel::clearConnectorCache,
        onOpenConnector = { id ->
            if (id == ConnectorId.MCP) {
                viewModel.navigateTo(RhoScreen.McpSettings)
            } else {
                viewModel.navigateTo(RhoScreen.ConnectorDetail(id))
            }
        },
        onBack = { viewModel.navigateBack() },
    )
}

@Composable
internal fun McpSettingsRoute(viewModel: RhoViewModel) {
    val mcpServers by viewModel.mcpServers.collectAsState()
    val enabledConnectors by viewModel.activeEnabledConnectors.collectAsState()
    val howItWorksText = remember(viewModel) { viewModel.connectorHowItWorksText(ConnectorId.MCP) }
    McpSettingsScreen(
        servers = mcpServers,
        isConnectorEnabled = ConnectorId.MCP in enabledConnectors,
        onToggleConnectorEnabled = { enabled ->
            viewModel.setConnectorEnabled(ConnectorId.MCP, enabled)
        },
        loadSecret = viewModel::loadMcpSecret,
        howItWorksText = howItWorksText,
        onSaveServer = viewModel::saveMcpServer,
        onDeleteServer = viewModel::deleteMcpServer,
        onToggleServer = viewModel::toggleMcpServer,
        onToggleTool = viewModel::toggleMcpTool,
        onTestServer = viewModel::testMcpServer,
        onBack = { viewModel.navigateBack() },
    )
}

@Composable
internal fun ConnectorDetailRoute(
    screen: RhoScreen.ConnectorDetail,
    viewModel: RhoViewModel,
) {
    val connectorConfigs by viewModel.connectorConfigs.collectAsState()
    val enabledConnectors by viewModel.activeEnabledConnectors.collectAsState()
    val biliAutoRefresh by viewModel.biliAutoRefreshEnabled.collectAsState()
    val cfg = connectorConfigs[screen.connectorId] ?: ConnectorConfig(id = screen.connectorId)
    val permissions = remember(viewModel, screen.connectorId) {
        viewModel.permissionsForConnector(screen.connectorId)
    }
    val howItWorksText = remember(viewModel, screen.connectorId) {
        viewModel.connectorHowItWorksText(screen.connectorId)
    }
    val deviceActions = remember(viewModel, screen.connectorId) {
        if (screen.connectorId == ConnectorId.DEVICE) {
            DeviceOsPermissionsActions(
                loadStatuses = viewModel::devicePermissionStatuses,
                isGranted = viewModel::isDevicePermissionGranted,
                openExactAlarmSettings = viewModel::openExactAlarmSettings,
                openAppPermissionSettings = viewModel::openAppPermissionSettings,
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
                viewModel.setConnectorEnabled(screen.connectorId, enabled)
            },
            onTogglePermission = { permId ->
                viewModel.toggleConnectorPermission(screen.connectorId, permId)
            },
            onSetPermissions = { permIds, enabled ->
                viewModel.setConnectorPermissions(screen.connectorId, permIds, enabled)
            },
            onLogin = { viewModel.navigateTo(RhoScreen.ConnectorLogin(screen.connectorId)) },
            onLogout = { viewModel.logoutConnector(screen.connectorId) },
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
                    generateQr = viewModel::generateBiliQrLogin,
                    pollQr = viewModel::pollBiliQrLogin,
                    loginByPassword = viewModel::loginBiliByPassword,
                    sendSmsCode = viewModel::sendBiliSmsCode,
                    loginBySms = viewModel::loginBiliBySms,
                    preCapture = viewModel::preCaptureBiliGeetest,
                    sendRiskSmsCode = viewModel::sendBiliRiskSmsCode,
                    verifyRiskSmsAndLogin = viewModel::verifyBiliRiskSmsAndLogin,
                    saveCredential = viewModel::saveBiliCredential,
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
            onSaveCookie = viewModel::saveDoubanCookie,
            onLoginSuccess = { viewModel.navigateBack() },
            onBack = { viewModel.navigateBack() },
        )
        ConnectorId.HUPU -> ConnectorWebViewLoginScreen(
            config = ConnectorWebViewLoginConfigs.HUPU,
            onSaveCookie = viewModel::saveHupuCookie,
            onLoginSuccess = { viewModel.navigateBack() },
            onBack = { viewModel.navigateBack() },
        )
        ConnectorId.WEIBO -> ConnectorWebViewLoginScreen(
            config = ConnectorWebViewLoginConfigs.WEIBO,
            onSaveCookie = viewModel::saveWeiboCookie,
            onLoginSuccess = { viewModel.navigateBack() },
            onBack = { viewModel.navigateBack() },
        )
        ConnectorId.ZHIHU -> ConnectorWebViewLoginScreen(
            config = ConnectorWebViewLoginConfigs.ZHIHU,
            onSaveCookie = viewModel::saveZhihuCookie,
            onLoginSuccess = { viewModel.navigateBack() },
            onBack = { viewModel.navigateBack() },
        )
        ConnectorId.TIEBA -> ConnectorWebViewLoginScreen(
            config = ConnectorWebViewLoginConfigs.TIEBA,
            onSaveCookie = viewModel::saveTiebaCookie,
            onLoginSuccess = { viewModel.navigateBack() },
            onBack = { viewModel.navigateBack() },
        )
        ConnectorId.COOLAPK -> CoolapkAccessScreen(
            actions = remember(viewModel) {
                CoolapkAccessActions(
                    viewModel::saveCoolapkCookie,
                    viewModel::prepareCoolapkVerification,
                    viewModel::completeCoolapkVerification,
                    viewModel::finishCoolapkVerification,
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
                viewModel::saveCoolapkCookie,
                viewModel::prepareCoolapkVerification,
                viewModel::completeCoolapkVerification,
                viewModel::finishCoolapkVerification,
            )
        },
        onSuccess = { viewModel.navigateBack() },
        onBack = { viewModel.navigateBack() },
        startWithVerification = true,
    )
}

@Composable
internal fun WebToolsSettingsRoute(viewModel: RhoViewModel) {
    val settings by viewModel.settings.collectAsState()
    val webProviders by viewModel.webProviders.collectAsState()
    WebToolsSettingsScreen(
        webProviders = webProviders,
        activeWebProviderId = settings.activeWebProviderId,
        onSelectActive = viewModel::selectWebProvider,
        onEditPreset = { kind -> viewModel.navigateTo(RhoScreen.WebProviderEditor(kind)) },
        onBack = { viewModel.navigateBack() },
    )
}

@Composable
internal fun WebProviderEditorRoute(
    screen: RhoScreen.WebProviderEditor,
    viewModel: RhoViewModel,
) {
    val settings by viewModel.settings.collectAsState()
    val providers by viewModel.providers.collectAsState()
    val webProviders by viewModel.webProviders.collectAsState()
    val preset = BuiltInWebProviderPresets.byKind(screen.kind)
    val existing = webProviders.firstOrNull { it.kind == screen.kind }
    val isActive = existing != null && existing.id == settings.activeWebProviderId && existing.isConfigured
    WebProviderEditorScreen(
        preset = preset,
        existing = existing,
        isCurrentlyActive = isActive,
        llmProviders = providers,
        onTestSearch = viewModel::testWebSearch,
        onTestFetch = viewModel::testWebFetch,
        onSave = { config, setActive ->
            viewModel.saveWebProvider(config, setActive = setActive)
            viewModel.navigateBack()
        },
        onDelete = existing?.let { cfg ->
            {
                viewModel.deleteWebProvider(cfg.id)
                viewModel.navigateBack()
            }
        },
        onBack = { viewModel.navigateBack() },
    )
}

@Composable
internal fun ProvidersRoute(viewModel: RhoViewModel) {
    val providers by viewModel.providers.collectAsState()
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
    val providers by viewModel.providers.collectAsState()
    val existing = screen.editingProviderId?.let { id ->
        providers.firstOrNull { it.id == id }
    }
    ProviderEditorScreen(
        existing = existing,
        lookupCapabilities = viewModel::lookupCapabilities,
        onFetchModels = viewModel::fetchModels,
        onTestModel = viewModel::testModel,
        onSave = { updated ->
            viewModel.saveProvider(updated)
            viewModel.navigateBack()
        },
        onDelete = existing?.let { p ->
            {
                viewModel.deleteProvider(p.id)
                viewModel.navigateBack()
            }
        },
        onBack = { viewModel.navigateBack() },
    )
}
