package app.rho

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import app.rho.core.model.BuiltInWebProviderPresets
import app.rho.core.model.ConnectorConfig
import app.rho.core.model.ConnectorId
import app.rho.core.model.ToolCategory
import app.rho.ui.RhoScreen
import app.rho.ui.RhoViewModel
import app.rho.ui.screens.AboutScreen
import app.rho.ui.screens.BiliLoginWebViewScreen
import app.rho.ui.screens.ChatScreen
import app.rho.ui.screens.CodeViewerScreen
import app.rho.ui.screens.ConnectorDetailScreen
import app.rho.ui.screens.ConnectorsSettingsScreen
import app.rho.ui.screens.HtmlPreviewScreen
import app.rho.ui.screens.OnboardingScreen
import app.rho.ui.screens.ProviderEditorScreen
import app.rho.ui.screens.ProvidersListScreen
import app.rho.ui.screens.QuickJsSettingsScreen
import app.rho.ui.screens.SettingsActions
import app.rho.ui.screens.SettingsScreen
import app.rho.ui.screens.SettingsUiState
import app.rho.ui.screens.ToolsSettingsScreen
import app.rho.ui.screens.WebProviderEditorScreen
import app.rho.ui.screens.WebToolsSettingsScreen
import app.rho.ui.screens.usage.UsageStatsActions
import app.rho.ui.screens.usage.UsageStatsScreen
import app.rho.ui.screens.usage.UsageStatsUiState
import app.rho.ui.screens.chat.ChatActions
import app.rho.ui.screens.chat.ChatUiState
import app.rho.ui.theme.RhoTheme
import kotlinx.coroutines.flow.map

class MainActivity : ComponentActivity() {
    private val viewModel: RhoViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            // Only collect themeMode and navigation stack at root so streaming tokens never recompose the nav shell.
            val themeModeFlow = remember { viewModel.settings.map { it.themeMode } }
            val themeMode by themeModeFlow.collectAsState(initial = viewModel.settings.value.themeMode)
            RhoTheme(themeMode = themeMode) {
                val stack by viewModel.screenStack.collectAsState()

                var lastDepth by remember { mutableIntStateOf(stack.size) }
                val isForward = stack.size >= lastDepth
                LaunchedEffect(stack.size) {
                    lastDepth = stack.size
                }

                BackHandler(enabled = stack.size > 1) {
                    viewModel.navigateBack()
                }

                val currentScreen = stack.lastOrNull() ?: RhoScreen.Chat
                val showOnboarding = currentScreen == RhoScreen.Onboarding && RhoScreen.Chat !in stack
                if (showOnboarding) {
                    OnboardingScreen(
                        lookupCapabilities = viewModel::lookupCapabilities,
                        onFetchModels = viewModel::fetchModels,
                        onTestModel = viewModel::testModel,
                        onCompleteWithProvider = { provider ->
                            viewModel.saveProvider(provider)
                            viewModel.finishOnboarding()
                        },
                        onSkip = { viewModel.finishOnboarding() },
                    )
                } else {
                    // Keep ChatScreen alive underneath pushed screens (CodeViewer, Settings, HtmlPreview, etc.)
                    // so returning back to Chat never re-composes LazyColumn/Markdown/LaTeX or loses scroll offset.
                    val overlayScreen = currentScreen.takeIf { it != RhoScreen.Chat && it != RhoScreen.Onboarding }
                    val rootFocusManager = LocalFocusManager.current
                    val rootKeyboard = LocalSoftwareKeyboardController.current
                    LaunchedEffect(overlayScreen != null) {
                        if (overlayScreen != null) {
                            rootFocusManager.clearFocus(force = true)
                            rootKeyboard?.hide()
                        }
                    }
                    val chatParallaxState = animateFloatAsState(
                        targetValue = if (overlayScreen != null) -0.125f else 0f,
                        animationSpec = tween(
                            durationMillis = if (overlayScreen != null) 260 else 240,
                            easing = FastOutSlowInEasing,
                        ),
                        label = "chat_parallax",
                    )

                    Box(modifier = Modifier.fillMaxSize()) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    translationX = size.width * chatParallaxState.value
                                },
                        ) {
                            ChatRootHost(viewModel = viewModel)
                        }

                        AnimatedContent(
                            targetState = overlayScreen,
                            transitionSpec = {
                                when {
                                    initialState == null && targetState != null -> {
                                        (slideInHorizontally(
                                            animationSpec = tween(260, easing = FastOutSlowInEasing),
                                            initialOffsetX = { fullWidth -> fullWidth / 4 },
                                        ) + fadeIn(tween(220))) togetherWith ExitTransition.None
                                    }
                                    initialState != null && targetState == null -> {
                                        EnterTransition.None togetherWith (slideOutHorizontally(
                                            animationSpec = tween(240, easing = FastOutSlowInEasing),
                                            targetOffsetX = { fullWidth -> fullWidth / 4 },
                                        ) + fadeOut(tween(180)))
                                    }
                                    isForward -> {
                                        (slideInHorizontally(
                                            animationSpec = tween(260, easing = FastOutSlowInEasing),
                                            initialOffsetX = { fullWidth -> fullWidth / 4 },
                                        ) + fadeIn(tween(220))) togetherWith (slideOutHorizontally(
                                            animationSpec = tween(260, easing = FastOutSlowInEasing),
                                            targetOffsetX = { fullWidth -> -fullWidth / 8 },
                                        ) + fadeOut(tween(180)))
                                    }
                                    else -> {
                                        (slideInHorizontally(
                                            animationSpec = tween(240, easing = FastOutSlowInEasing),
                                            initialOffsetX = { fullWidth -> -fullWidth / 8 },
                                        ) + fadeIn(tween(200))) togetherWith (slideOutHorizontally(
                                            animationSpec = tween(240, easing = FastOutSlowInEasing),
                                            targetOffsetX = { fullWidth -> fullWidth / 4 },
                                        ) + fadeOut(tween(180)))
                                    }
                                }
                            },
                            label = "overlay_screen_transition",
                        ) { screen ->
                            if (screen != null) {
                                Surface(
                                    color = MaterialTheme.colorScheme.background,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .clickable(
                                            interactionSource = remember { MutableInteractionSource() },
                                            indication = null,
                                            onClick = {},
                                        ),
                                ) {
                                    OverlayScreenHost(
                                        screen = screen,
                                        viewModel = viewModel,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatRootHost(viewModel: RhoViewModel) {
    val settings by viewModel.settings.collectAsState()
    val providers by viewModel.providers.collectAsState()
    val webProviders by viewModel.webProviders.collectAsState()
    val conversations by viewModel.conversations.collectAsState()
    val activeConversation by viewModel.activeConversation.collectAsState()
    val draftReasoningEffort by viewModel.draftReasoningEffort.collectAsState()
    val draftEnabledTools by viewModel.draftEnabledTools.collectAsState()
    val draftEnabledConnectors by viewModel.draftEnabledConnectors.collectAsState()
    val connectorConfigs by viewModel.connectorConfigs.collectAsState()
    val streamingMessageId by viewModel.streamingMessageId.collectAsState()
    val streamingMessageIds by viewModel.streamingMessageIds.collectAsState()
    val statusBanner by viewModel.statusBanner.collectAsState()
    val scrollToUserMessageId by viewModel.scrollToUserMessageId.collectAsState()
    val pendingJumpToLastUserTurn by viewModel.pendingJumpToLastUserTurn.collectAsState()
    val pendingQuotedText by viewModel.pendingQuotedText.collectAsState()
    val emptyStateDismissed by viewModel.emptyStateDismissed.collectAsState()
    val chatActions = remember(viewModel) {
        ChatActions(
            onDismissEmptyState = viewModel::dismissEmptyState,
            onSaveScrollPosition = viewModel::saveScrollPosition,
            onAcknowledgeJumpToLastUserTurn = viewModel::acknowledgeJumpToLastUserTurn,
            onAcknowledgePendingQuotedText = viewModel::acknowledgePendingQuotedText,
            lookupCapabilities = viewModel::lookupCapabilities,
            effectiveSupportsTools = viewModel::effectiveSupportsTools,
            onAcknowledgeUserScroll = viewModel::acknowledgeUserScroll,
            onDismissBanner = viewModel::clearStatusBanner,
            onSelectModel = viewModel::selectModel,
            onSelectReasoningEffort = viewModel::selectReasoningEffort,
            onToggleTool = viewModel::toggleTool,
            onToggleConnector = viewModel::toggleConnector,
            onSelectWebProvider = viewModel::selectWebProvider,
            onNewConversation = viewModel::startNewConversation,
            onOpenConversation = viewModel::openConversation,
            onRenameConversation = viewModel::renameConversation,
            onDeleteConversation = viewModel::deleteConversation,
            onSendMessage = viewModel::sendMessage,
            onEditAndResendMessage = viewModel::editAndResendMessage,
            onRegenerateMessage = viewModel::regenerateAssistantMessage,
            onRetryCurrentRound = viewModel::retryCurrentRound,
            onSwitchBranch = viewModel::switchBranch,
            onStopStreaming = viewModel::stopStreaming,
            onOpenUsageStats = { viewModel.navigateTo(RhoScreen.UsageStats) },
            onOpenSettings = { viewModel.navigateTo(RhoScreen.Settings) },
            onOpenProviders = { viewModel.navigateTo(RhoScreen.Providers) },
            onOpenWebToolsSettings = { viewModel.navigateTo(RhoScreen.WebToolsSettings) },
            onOpenConnectorsSettings = { viewModel.navigateTo(RhoScreen.ConnectorsSettings) },
            onOpenQuickJsSettings = { viewModel.navigateTo(RhoScreen.QuickJsSettings) },
            onPreviewHtml = { html, title ->
                viewModel.navigateTo(RhoScreen.HtmlPreview(html = html, title = title))
            },
            onOpenCodeViewer = { code, language ->
                viewModel.navigateTo(RhoScreen.CodeViewer(code = code, language = language))
            },
            onResolveAttachment = viewModel::copyTextAttachmentPreview,
        )
    }
    val selectedPair = remember(providers, activeConversation, settings) {
        viewModel.selectedProviderAndModel()
    }
    val chatState = ChatUiState(
        providers = providers,
        conversations = conversations,
        activeConversation = activeConversation,
        draftReasoningEffort = draftReasoningEffort,
        draftEnabledTools = draftEnabledTools,
        draftEnabledConnectors = draftEnabledConnectors,
        connectorConfigs = connectorConfigs,
        webProviders = webProviders,
        activeWebProviderId = settings.activeWebProviderId,
        selectedPair = selectedPair,
        streamingMessageId = streamingMessageId,
        streamingConversationIds = streamingMessageIds.keys,
        statusBanner = statusBanner,
        scrollToUserMessageId = scrollToUserMessageId,
        pendingJumpToLastUserTurn = pendingJumpToLastUserTurn,
        pendingQuotedText = pendingQuotedText,
        emptyStateDismissed = emptyStateDismissed,
        defaultSaveDirUri = settings.defaultSaveDirUri,
        defaultSaveDirName = settings.defaultSaveDirName,
        savedScrollPosition = viewModel.getSavedScrollPosition(activeConversation?.id),
    )
    ChatScreen(
        state = chatState,
        actions = chatActions,
    )
}

@Composable
private fun OverlayScreenHost(
    screen: RhoScreen,
    viewModel: RhoViewModel,
) {
    when (screen) {
        RhoScreen.Onboarding,
        RhoScreen.Chat,
        -> Unit

        RhoScreen.UsageStats -> {
            val events by viewModel.usageEvents.collectAsState()
            val conversations by viewModel.conversations.collectAsState()
            val providers by viewModel.providers.collectAsState()
            val webProviders by viewModel.webProviders.collectAsState()
            val settings by viewModel.settings.collectAsState()
            UsageStatsScreen(
                state = UsageStatsUiState(
                    events = events,
                    conversations = conversations,
                    providers = providers,
                    webProviders = webProviders,
                    convertToCny = settings.usageConvertToCny,
                    usdToCnyRate = settings.usageUsdToCnyRate,
                ),
                actions = UsageStatsActions(
                    resolveModelPricing = viewModel::resolveModelPricing,
                    resolveWebPricing = viewModel::resolveWebProviderPricing,
                    onSaveModelPricing = viewModel::updateModelPricing,
                    onSaveWebPricing = viewModel::updateWebProviderPricing,
                    onUpdateDisplaySettings = viewModel::updateUsageDisplaySettings,
                    onClearHistory = viewModel::clearUsageLedger,
                    onOpenConversation = { id ->
                        viewModel.openConversation(id)
                        viewModel.navigateBack()
                    },
                    onBack = { viewModel.navigateBack() },
                ),
            )
        }

        RhoScreen.Settings -> {
            val settings by viewModel.settings.collectAsState()
            val providers by viewModel.providers.collectAsState()
            val conversations by viewModel.conversations.collectAsState()
            SettingsScreen(
                state = SettingsUiState(
                    providerCount = providers.size,
                    conversationCount = conversations.size,
                    themeMode = settings.themeMode,
                    defaultSaveDirUri = settings.defaultSaveDirUri,
                    defaultSaveDirName = settings.defaultSaveDirName,
                ),
                actions = SettingsActions(
                    onThemeModeChange = viewModel::setThemeMode,
                    onDefaultSaveDirChange = viewModel::setDefaultSaveDir,
                    onExportBackup = viewModel::exportBackupToUri,
                    onParseBackup = viewModel::parseBackupFromUri,
                    onApplyBackup = viewModel::applyImportedBackup,
                    onOpenProviders = { viewModel.navigateTo(RhoScreen.Providers) },
                    onOpenWebTools = { viewModel.navigateTo(RhoScreen.ToolsSettings) },
                    onOpenAbout = { viewModel.navigateTo(RhoScreen.About) },
                    onBack = { viewModel.navigateBack() },
                ),
            )
        }

        RhoScreen.ToolsSettings -> {
            val settings by viewModel.settings.collectAsState()
            val webProviders by viewModel.webProviders.collectAsState()
            val configuredCount = webProviders.count { it.isConfigured }
            val activeWebName = webProviders
                .firstOrNull { it.id == settings.activeWebProviderId && it.isConfigured }
                ?.name
            val enabledConnectors = settings.defaultEnabledConnectors.size
            ToolsSettingsScreen(
                activeWebProviderName = activeWebName,
                configuredWebProviderCount = configuredCount,
                enabledConnectorCount = enabledConnectors,
                totalConnectorCount = ConnectorId.entries.size,
                quickJsConfig = settings.quickJsConfig,
                onOpenCategory = { category ->
                    when (category) {
                        ToolCategory.INTERNET -> viewModel.navigateTo(RhoScreen.WebToolsSettings)
                        ToolCategory.CONNECTORS -> viewModel.navigateTo(RhoScreen.ConnectorsSettings)
                        ToolCategory.SCRIPTING -> viewModel.navigateTo(RhoScreen.QuickJsSettings)
                    }
                },
                onBack = { viewModel.navigateBack() },
            )
        }

        RhoScreen.QuickJsSettings -> {
            val settings by viewModel.settings.collectAsState()
            QuickJsSettingsScreen(
                config = settings.quickJsConfig,
                onSave = viewModel::updateQuickJsConfig,
                onBack = { viewModel.navigateBack() },
            )
        }

        RhoScreen.ConnectorsSettings -> {
            val connectorConfigs by viewModel.connectorConfigs.collectAsState()
            ConnectorsSettingsScreen(
                connectorConfigs = connectorConfigs,
                permissionsFor = viewModel::permissionsForConnector,
                onOpenConnector = { id -> viewModel.navigateTo(RhoScreen.ConnectorDetail(id)) },
                onBack = { viewModel.navigateBack() },
            )
        }

        is RhoScreen.ConnectorDetail -> {
            val connectorConfigs by viewModel.connectorConfigs.collectAsState()
            val cfg = connectorConfigs[screen.connectorId] ?: ConnectorConfig(id = screen.connectorId)
            ConnectorDetailScreen(
                connectorId = screen.connectorId,
                config = cfg,
                permissions = viewModel.permissionsForConnector(screen.connectorId),
                howItWorksText = viewModel.connectorHowItWorksText(screen.connectorId),
                onTogglePermission = { permId ->
                    viewModel.toggleConnectorPermission(screen.connectorId, permId)
                },
                onSetPermissions = { permIds, enabled ->
                    viewModel.setConnectorPermissions(screen.connectorId, permIds, enabled)
                },
                onLogin = { viewModel.navigateTo(RhoScreen.ConnectorLogin(screen.connectorId)) },
                onLogout = { viewModel.logoutConnector(screen.connectorId) },
                onBack = { viewModel.navigateBack() },
            )
        }

        is RhoScreen.ConnectorLogin -> {
            when (screen.connectorId) {
                ConnectorId.BILIBILI -> BiliLoginWebViewScreen(
                    onSaveCookie = viewModel::saveBiliCookie,
                    onLoginSuccess = { viewModel.navigateBack() },
                    onBack = { viewModel.navigateBack() },
                )
            }
        }

        RhoScreen.WebToolsSettings -> {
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

        is RhoScreen.WebProviderEditor -> {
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

        RhoScreen.Providers -> {
            val providers by viewModel.providers.collectAsState()
            ProvidersListScreen(
                providers = providers,
                onAddProvider = { viewModel.navigateTo(RhoScreen.ProviderEditor(null)) },
                onEditProvider = { p -> viewModel.navigateTo(RhoScreen.ProviderEditor(p.id)) },
                onBack = { viewModel.navigateBack() },
            )
        }

        is RhoScreen.ProviderEditor -> {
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

        is RhoScreen.HtmlPreview -> {
            val settings by viewModel.settings.collectAsState()
            HtmlPreviewScreen(
                html = screen.html,
                title = screen.title,
                defaultSaveDirUri = settings.defaultSaveDirUri,
                defaultSaveDirName = settings.defaultSaveDirName,
                onBack = { viewModel.navigateBack() },
            )
        }

        is RhoScreen.CodeViewer -> {
            val settings by viewModel.settings.collectAsState()
            CodeViewerScreen(
                code = screen.code,
                language = screen.language,
                defaultSaveDirUri = settings.defaultSaveDirUri,
                defaultSaveDirName = settings.defaultSaveDirName,
                onQuoteText = viewModel::quoteTextFromViewer,
                onPreviewHtml = { html, title ->
                    viewModel.navigateTo(RhoScreen.HtmlPreview(html = html, title = title))
                },
                onBack = { viewModel.navigateBack() },
            )
        }

        RhoScreen.About -> {
            val settings by viewModel.settings.collectAsState()
            val registryRefreshing by viewModel.registryRefreshing.collectAsState()
            val statusBanner by viewModel.statusBanner.collectAsState()
            AboutScreen(
                registryUpdatedAt = settings.registryUpdatedAt,
                registryRefreshing = registryRefreshing,
                statusBanner = statusBanner,
                onDismissBanner = viewModel::clearStatusBanner,
                onRefreshRegistry = viewModel::refreshModelRegistry,
                onBack = { viewModel.navigateBack() },
            )
        }
    }
}
