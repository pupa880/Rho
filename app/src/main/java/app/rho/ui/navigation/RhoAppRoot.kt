package app.rho.ui.navigation

import android.app.Application
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.rho.BuildConfig
import app.rho.core.model.ConnectorId
import app.rho.core.model.pendingUpdatePrompt
import app.rho.ui.NAV_PARALLAX_FRACTION
import app.rho.ui.NAV_POP_MS
import app.rho.ui.NAV_PUSH_MS
import app.rho.ui.NAV_SCRIM_ALPHA
import app.rho.ui.NAV_SLIDE_EASING
import app.rho.ui.OverlayNavigationHost
import app.rho.ui.OverlayPredictiveBackState
import app.rho.ui.RhoScreen
import app.rho.ui.RhoViewModel
import app.rho.ui.StartupScreen
import app.rho.ui.StartupState
import app.rho.ui.audio.AudioPlaybackController
import app.rho.ui.screens.ChatScreen
import app.rho.ui.screens.CoolapkVerificationPrompt
import app.rho.ui.screens.DevicePendingPromptHost
import app.rho.ui.screens.OnboardingScreen
import app.rho.ui.screens.agent.RhoAgentSetupActions
import app.rho.ui.screens.agent.RhoAgentSetupDialog
import app.rho.ui.screens.agent.RhoAgentSetupUiState
import app.rho.ui.screens.chat.ChatActions
import app.rho.ui.screens.chat.ChatUiState
import app.rho.ui.theme.RhoTheme
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@Composable
internal fun RhoAppRoot(
    application: Application,
    startupState: StateFlow<StartupState>,
    onRetryStartup: () -> Unit,
    pendingLocateAudioTrigger: MutableStateFlow<Int>,
    pendingOpenConversationId: MutableStateFlow<String?>,
) {
    val boot by startupState.collectAsState()
    Crossfade(
        targetState = boot as? StartupState.Ready,
        animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
        label = "startup_ready_transition",
    ) { ready ->
        if (ready == null) {
            StartupScreen(boot == StartupState.Failed, onRetryStartup)
            return@Crossfade
        }
        val factory = remember(ready) {
            viewModelFactory { initializer { RhoViewModel(application, ready.repository) } }
        }
        val viewModel: RhoViewModel = viewModel(factory = factory)
        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
            viewModel.onForegroundResumed()
        }
        val locateAudioTrigger by pendingLocateAudioTrigger.collectAsState()
        LaunchedEffect(locateAudioTrigger, viewModel) {
            if (locateAudioTrigger > 0) {
                pendingLocateAudioTrigger.value = 0
                AudioPlaybackController.state.value.activeTrack?.let(viewModel.chat::locateAudioTrack)
            }
        }
        val openConvId by pendingOpenConversationId.collectAsState()
        LaunchedEffect(openConvId, viewModel) {
            val targetId = openConvId ?: return@LaunchedEffect
            pendingOpenConversationId.value = null
            viewModel.chat.openConversationFromNotification(targetId)
        }
        // Only collect themeMode and navigation stack at root so streaming tokens never recompose the nav shell.
        val themeModeFlow = remember { viewModel.settings.appSettings.map { it.themeMode } }
        val themeMode by themeModeFlow.collectAsState(initial = viewModel.settings.appSettings.value.themeMode)
        RhoTheme(themeMode = themeMode) {
            val stack by viewModel.screenStack.collectAsState()
            val currentScreen = stack.lastOrNull() ?: RhoScreen.Chat
            GlobalOverlayPromptsHost(
                viewModel = viewModel,
                currentScreen = currentScreen,
            )
            val showOnboarding = currentScreen == RhoScreen.Onboarding && RhoScreen.Chat !in stack
            AnimatedContent(
                targetState = showOnboarding,
                transitionSpec = {
                    (fadeIn(tween(240, easing = FastOutSlowInEasing)) +
                        scaleIn(initialScale = 0.98f, animationSpec = tween(240, easing = FastOutSlowInEasing))) togetherWith
                        fadeOut(tween(180, easing = FastOutSlowInEasing))
                },
                label = "onboarding_to_chat_transition",
            ) { inOnboarding ->
                if (inOnboarding) {
                    OnboardingScreen(
                        lookupCapabilities = viewModel.settings::lookupCapabilities,
                        onFetchModels = viewModel.settings::fetchModels,
                        onTestModel = viewModel.settings::testModel,
                        onCompleteWithProvider = { provider ->
                            viewModel.settings.saveProvider(provider)
                            viewModel.settings.finishOnboarding()
                        },
                        onSkip = { viewModel.settings.finishOnboarding() },
                    )
                } else {
                    MainNavigationShell(
                        stack = stack,
                        viewModel = viewModel,
                    )
                }
            }
        }
    }
}

@Composable
private fun MainNavigationShell(
    stack: List<RhoScreen>,
    viewModel: RhoViewModel,
) {
    // Keep ChatScreen alive underneath pushed screens (CodeViewer, Settings, HtmlPreview, etc.)
    // so returning back to Chat never re-composes LazyColumn/Markdown/LaTeX or loses scroll offset.
    val overlayStack = remember(stack) {
        stack.filter { it != RhoScreen.Chat && it != RhoScreen.Onboarding }
    }
    val hasOverlay = overlayStack.isNotEmpty()
    val navScope = rememberCoroutineScope()
    val predictiveBackState = remember { OverlayPredictiveBackState() }
    val chatParallax = remember { Animatable(if (hasOverlay) NAV_PARALLAX_FRACTION else 0f) }
    val chatScrim = remember { Animatable(if (hasOverlay) NAV_SCRIM_ALPHA else 0f) }

    BackHandler(enabled = stack.size > 1 && overlayStack.isEmpty()) {
        viewModel.navigateBack()
    }

    PredictiveBackHandler(enabled = overlayStack.isNotEmpty()) { events ->
        try {
            events.collect { event ->
                predictiveBackState.progress.snapTo(event.progress.coerceIn(0f, 1f))
            }
            val committedDrag = predictiveBackState.dragFraction
            predictiveBackState.pendingCommittedDragFraction = committedDrag
            if (overlayStack.size == 1 && committedDrag > 0.001f) {
                chatParallax.snapTo(NAV_PARALLAX_FRACTION * (1f - committedDrag))
                chatScrim.snapTo(NAV_SCRIM_ALPHA * (1f - committedDrag))
            }
            predictiveBackState.progress.snapTo(0f)
            viewModel.navigateBack()
        } catch (e: CancellationException) {
            navScope.launch {
                predictiveBackState.progress.animateTo(
                    targetValue = 0f,
                    animationSpec = tween(durationMillis = 180, easing = NAV_SLIDE_EASING),
                )
            }
            throw e
        }
    }

    val rootFocusManager = LocalFocusManager.current
    val rootKeyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(hasOverlay) {
        if (hasOverlay) {
            rootFocusManager.clearFocus(force = true)
            rootKeyboard?.hide()
        }
    }

    // Delay toggling Chat's foreground flag until slide animations settle so pushing or
    // popping an overlay never recomposes ChatRootHost or resumes WebViews mid-transition.
    var settledChatForeground by remember { mutableStateOf(!hasOverlay) }
    LaunchedEffect(hasOverlay) {
        val targetParallax = if (hasOverlay) NAV_PARALLAX_FRACTION else 0f
        val targetScrim = if (hasOverlay) NAV_SCRIM_ALPHA else 0f
        val remainingRatio = if (!hasOverlay && NAV_PARALLAX_FRACTION != 0f) {
            (chatParallax.value / NAV_PARALLAX_FRACTION).coerceIn(0.25f, 1f)
        } else {
            1f
        }
        val durationMs = ((if (hasOverlay) NAV_PUSH_MS else NAV_POP_MS) * remainingRatio)
            .roundToInt()
            .coerceAtLeast(110)
        coroutineScope {
            launch {
                chatParallax.animateTo(
                    targetValue = targetParallax,
                    animationSpec = tween(durationMillis = durationMs, easing = NAV_SLIDE_EASING),
                )
            }
            launch {
                chatScrim.animateTo(
                    targetValue = targetScrim,
                    animationSpec = tween(durationMillis = durationMs, easing = NAV_SLIDE_EASING),
                )
            }
        }
        settledChatForeground = !hasOverlay
    }

    val revealChatOnPredictiveBack = overlayStack.size == 1
    val overlayDepth = overlayStack.size

    Box(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    // Skip drawing heavy ChatScreen via RenderNode alpha=0f when fully occluded,
                    // without invalidating or re-recording its display list during slide frames.
                    val drag = if (revealChatOnPredictiveBack) predictiveBackState.dragFraction else 0f
                    val occludedByStack = overlayDepth >= 2
                    val occludedBySettledOverlay = overlayDepth == 1 &&
                        !settledChatForeground &&
                        chatParallax.value <= NAV_PARALLAX_FRACTION + 0.001f &&
                        drag <= 0.001f
                    if (occludedByStack || occludedBySettledOverlay) {
                        alpha = 0f
                        compositingStrategy = CompositingStrategy.Auto
                    } else {
                        alpha = 1f
                        translationX = size.width * (chatParallax.value * (1f - drag))
                        val inMotion = chatParallax.isRunning || (revealChatOnPredictiveBack && drag > 0.001f)
                        compositingStrategy = if (inMotion) {
                            CompositingStrategy.Offscreen
                        } else {
                            CompositingStrategy.Auto
                        }
                    }
                },
        ) {
            ChatRootHost(
                viewModel = viewModel,
                isForeground = settledChatForeground,
            )
        }

        // Subtle scrim over underlying chat page in its own RenderNode so animating
        // alpha only updates a GPU layer property and never re-records ChatScreen.
        Spacer(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val drag = if (revealChatOnPredictiveBack) predictiveBackState.dragFraction else 0f
                    alpha = (chatScrim.value * (1f - drag)).coerceIn(0f, 1f)
                }
                .background(Color.Black),
        )

        OverlayNavigationHost(
            overlayStack = overlayStack,
            predictiveBackState = predictiveBackState,
            modifier = Modifier.fillMaxSize(),
        ) { screen ->
            OverlayScreenHost(
                screen = screen,
                viewModel = viewModel,
            )
        }
    }
}

/**
 * Isolated host for infrequent global prompts/dialogs so collecting their flows never
 * recomposes the root navigation shell or [OverlayNavigationHost] during streaming.
 */
@Composable
private fun GlobalOverlayPromptsHost(
    viewModel: RhoViewModel,
    currentScreen: RhoScreen,
) {
    val verifyCoolapk by viewModel.connectors.coolapkVerificationRequested.collectAsState()
    if (verifyCoolapk && currentScreen != RhoScreen.CoolapkVerification) {
        CoolapkVerificationPrompt(
            onVerify = {
                viewModel.connectors.beginCoolapkVerification()
                viewModel.navigateTo(RhoScreen.CoolapkVerification)
            },
            onDismiss = viewModel.connectors::dismissCoolapkVerificationRequest,
        )
    }
    val devicePrompt by viewModel.connectors.devicePendingPrompt.collectAsState()
    DevicePendingPromptHost(
        prompt = devicePrompt,
        onResolve = viewModel.connectors::resolveDevicePrompt,
        onOpenExactAlarmSettings = viewModel.connectors::openExactAlarmSettings,
        onOpenAppSettings = viewModel.connectors::openAppPermissionSettings,
    )
    if (currentScreen == RhoScreen.Chat) {
        val firstRunAgentConv by viewModel.agent.firstRunAgentConversation.collectAsState()
        if (firstRunAgentConv != null) {
            val globalAgentSettings by viewModel.agent.agentSettings.collectAsState()
            val globalProviders by viewModel.settings.providers.collectAsState()
            RhoAgentSetupDialog(
                state = RhoAgentSetupUiState(
                    conversation = firstRunAgentConv!!,
                    agentSettings = globalAgentSettings,
                    providers = globalProviders,
                    isFirstRun = true,
                ),
                actions = RhoAgentSetupActions(
                    onConfirm = viewModel.agent::completeRhoAgentSetup,
                    onDismiss = viewModel.agent::markRhoAgentSetupSkipped,
                    onOpenProviders = { viewModel.navigateTo(RhoScreen.Providers) },
                    onOpenToolsSettings = { viewModel.navigateTo(RhoScreen.ToolsSettings) },
                    onOpenConnectorsSettings = { viewModel.navigateTo(RhoScreen.ConnectorsSettings) },
                ),
            )
        }
    }
}

@Composable
private fun ChatRootHost(
    viewModel: RhoViewModel,
    isForeground: Boolean,
) {
    val settings by viewModel.settings.appSettings.collectAsState()
    val providers by viewModel.settings.providers.collectAsState()
    val webProviders by viewModel.settings.webProviders.collectAsState()
    val drawerConversations by viewModel.streaming.drawerConversations.collectAsState()
    val pinnedAgentState by viewModel.agent.pinnedAgentState.collectAsState()
    val activeConversation by viewModel.chat.activeConversation.collectAsState()
    val isCompactingAgent by viewModel.agent.isCompactingAgent.collectAsState()
    val draftReasoningEffort by viewModel.chat.draftReasoningEffort.collectAsState()
    val draftEnabledTools by viewModel.chat.draftEnabledTools.collectAsState()
    val draftEnabledConnectors by viewModel.chat.draftEnabledConnectors.collectAsState()
    val connectorConfigs by viewModel.connectors.connectorConfigs.collectAsState()
    val streamingMessageId by viewModel.streaming.streamingMessageId.collectAsState()
    val activeQueuedMessages by viewModel.streaming.activeQueuedMessages.collectAsState()
    val activeComposerRestore by viewModel.streaming.activeComposerRestore.collectAsState()
    val statusBanner by viewModel.statusBanner.collectAsState()
    val scrollToUserMessageId by viewModel.chat.scrollToUserMessageId.collectAsState()
    val scrollToItemKey by viewModel.chat.scrollToItemKey.collectAsState()
    val pendingJumpToLastUserTurn by viewModel.chat.pendingJumpToLastUserTurn.collectAsState()
    val pendingQuotedText by viewModel.chat.pendingQuotedText.collectAsState()
    val emptyStateDismissed by viewModel.chat.emptyStateDismissed.collectAsState()
    val chatActions = remember(viewModel) {
        ChatActions(
            onDismissEmptyState = viewModel.chat::dismissEmptyState,
            onUpdatePromptShown = viewModel.settings::markUpdatePromptShown,
            onSaveScrollPosition = viewModel.chat::saveScrollPosition,
            onAcknowledgeJumpToLastUserTurn = viewModel.chat::acknowledgeJumpToLastUserTurn,
            onAcknowledgePendingQuotedText = viewModel.chat::acknowledgePendingQuotedText,
            lookupCapabilities = viewModel.settings::lookupCapabilities,
            resolveMessagePricing = viewModel.settings::resolveMessageModelPricing,
            effectiveSupportsTools = viewModel.settings::effectiveSupportsTools,
            onAcknowledgeUserScroll = viewModel.chat::acknowledgeUserScroll,
            onAcknowledgeItemScroll = viewModel.chat::acknowledgeItemScroll,
            onLocateAudioTrack = viewModel.chat::locateAudioTrack,
            onDismissBanner = viewModel::clearStatusBanner,
            onSelectModel = viewModel.chat::selectModel,
            onSelectReasoningEffort = viewModel.chat::selectReasoningEffort,
            onToggleTool = viewModel.chat::toggleTool,
            onToggleConnector = viewModel.connectors::toggleConnector,
            onSelectWebProvider = viewModel.settings::selectWebProvider,
            onNewConversation = viewModel.chat::startNewConversation,
            onOpenRhoAgent = viewModel.chat::openRhoAgent,
            onOpenRhoAgentHub = { viewModel.navigateTo(RhoScreen.RhoAgentHub) },
            onCompactRhoAgent = { viewModel.agent.compactRhoAgent() },
            onFoldRhoAgentContext = viewModel.agent::foldRhoAgentContextOnly,
            onRunAgentTaskNow = viewModel.agent::runAgentTaskNow,
            onContinueProactiveMessage = viewModel.agent::continueProactiveMessage,
            onOpenConversation = viewModel.chat::openConversation,
            findConversation = viewModel.chat::findConversation,
            streamingMessageIdFor = viewModel.streaming::streamingMessageIdFor,
            onRenameConversation = viewModel.chat::renameConversation,
            onDeleteConversation = viewModel::deleteConversation,
            onSendMessage = viewModel.streaming::sendMessage,
            onSendQueuedMessagesNow = viewModel.streaming::sendQueuedMessagesNow,
            onRemoveQueuedMessage = viewModel.streaming::removeQueuedMessage,
            onAcknowledgeComposerRestore = viewModel.streaming::acknowledgeComposerRestore,
            onEditAndResendMessage = viewModel.streaming::editAndResendMessage,
            onRegenerateMessage = viewModel.streaming::regenerateAssistantMessage,
            onRetryFromUserMessage = viewModel.streaming::retryFromUserMessage,
            onRetryCurrentRound = viewModel.streaming::retryCurrentRound,
            onSwitchBranch = viewModel.streaming::switchBranch,
            onStopStreaming = viewModel.streaming::stopStreaming,
            onOpenUsageStats = { viewModel.navigateTo(RhoScreen.UsageStats) },
            onOpenSettings = { viewModel.navigateTo(RhoScreen.Settings) },
            onOpenProviders = { viewModel.navigateTo(RhoScreen.Providers) },
            onOpenWebToolsSettings = { viewModel.navigateTo(RhoScreen.WebToolsSettings) },
            onOpenConnectorsSettings = { viewModel.navigateTo(RhoScreen.ConnectorsSettings) },
            onOpenConnectorDetail = { id ->
                if (id == ConnectorId.MCP) {
                    viewModel.navigateTo(RhoScreen.McpSettings)
                } else {
                    viewModel.navigateTo(RhoScreen.ConnectorDetail(id))
                }
            },
            onOpenQuickJsSettings = { viewModel.navigateTo(RhoScreen.QuickJsSettings) },
            onOpenCurlSettings = { viewModel.navigateTo(RhoScreen.CurlSettings) },
            onOpenWorkspaceSettings = { viewModel.navigateTo(RhoScreen.WorkspaceSettings) },
            onPreviewHtml = { html, title ->
                viewModel.navigateTo(RhoScreen.HtmlPreview(html = html, title = title, startInCode = false))
            },
            onOpenHtmlCode = { html, title ->
                viewModel.navigateTo(RhoScreen.HtmlPreview(html = html, title = title, startInCode = true))
            },
            onPreviewWidget = { code, title ->
                viewModel.navigateTo(RhoScreen.HtmlPreview(html = code, title = title, isWidget = true, startInCode = false))
            },
            onOpenWidgetCode = { code, title ->
                viewModel.navigateTo(RhoScreen.HtmlPreview(html = code, title = title, isWidget = true, startInCode = true))
            },
            onOpenCodeViewer = { code, language ->
                viewModel.navigateTo(RhoScreen.CodeViewer(code = code, language = language))
            },
            onResolveAttachment = viewModel.settings::importAttachment,
            onListWorkspaceFiles = viewModel.settings::listActiveWorkspaceFiles,
            onImportWorkspaceFile = viewModel.settings::importFileToActiveWorkspace,
            onDeleteWorkspaceFile = viewModel.settings::deleteActiveWorkspaceFile,
        )
    }
    val selectedPair = remember(
        providers,
        activeConversation?.selectedProviderId,
        activeConversation?.selectedModelId,
        settings.lastProviderId,
        settings.lastModelId,
    ) {
        viewModel.chat.selectedProviderAndModel()
    }
    val agentSettingsForChat by viewModel.agent.agentSettings.collectAsState()
    val suggestCompaction = remember(activeConversation, selectedPair, agentSettingsForChat) {
        viewModel.agent.shouldSuggestAgentCompaction(activeConversation, selectedPair?.second)
    }
    val registryReady by viewModel.settings.modelCacheReady.collectAsState()
    val pendingUpdate = remember(settings.cachedLatestRelease, settings.lastPromptedUpdateVersion, settings.autoCheckUpdatesEnabled) {
        settings.pendingUpdatePrompt(BuildConfig.VERSION_NAME)
    }
    val chatState = ChatUiState(
        registryReady = registryReady,
        registryUpdatedAt = settings.registryUpdatedAt,
        pendingUpdate = pendingUpdate,
        providers = providers,
        drawerConversations = drawerConversations,
        pinnedAgentState = pinnedAgentState,
        activeConversation = activeConversation,
        suggestCompaction = suggestCompaction,
        isCompactingAgent = isCompactingAgent,
        draftReasoningEffort = draftReasoningEffort,
        draftEnabledTools = draftEnabledTools,
        draftEnabledConnectors = draftEnabledConnectors,
        connectorConfigs = connectorConfigs,
        webProviders = webProviders,
        activeWebProviderId = settings.activeWebProviderId,
        selectedPair = selectedPair,
        streamingMessageId = streamingMessageId,
        queuedMessages = activeQueuedMessages,
        pendingComposerRestore = activeComposerRestore,
        statusBanner = statusBanner,
        scrollToUserMessageId = scrollToUserMessageId,
        scrollToItemKey = scrollToItemKey,
        pendingJumpToLastUserTurn = pendingJumpToLastUserTurn,
        pendingQuotedText = pendingQuotedText,
        emptyStateDismissed = emptyStateDismissed,
        savedScrollPosition = viewModel.chat.getSavedScrollPosition(activeConversation?.id),
        isForeground = isForeground,
        usageConvertToCny = settings.usageConvertToCny,
        usageUsdToCnyRate = settings.usageUsdToCnyRate,
        activeWorkspaceDir = remember(activeConversation?.id) {
            viewModel.settings.workspaceDirFor(activeConversation?.id)
        },
        webPreviewNetworkPolicy = settings.webPreviewNetworkPolicy,
    )
    ChatScreen(
        state = chatState,
        actions = chatActions,
    )
}
