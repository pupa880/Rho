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
import app.rho.ui.screens.agent.RhoAgentSetupDialog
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
                AudioPlaybackController.state.value.activeTrack?.let(viewModel::locateAudioTrack)
            }
        }
        val openConvId by pendingOpenConversationId.collectAsState()
        LaunchedEffect(openConvId, viewModel) {
            val targetId = openConvId ?: return@LaunchedEffect
            pendingOpenConversationId.value = null
            viewModel.openConversationFromNotification(targetId)
        }
        // Only collect themeMode and navigation stack at root so streaming tokens never recompose the nav shell.
        val themeModeFlow = remember { viewModel.settings.map { it.themeMode } }
        val themeMode by themeModeFlow.collectAsState(initial = viewModel.settings.value.themeMode)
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
    val verifyCoolapk by viewModel.coolapkVerificationRequested.collectAsState()
    if (verifyCoolapk && currentScreen != RhoScreen.CoolapkVerification) {
        CoolapkVerificationPrompt(
            onVerify = {
                viewModel.beginCoolapkVerification()
                viewModel.navigateTo(RhoScreen.CoolapkVerification)
            },
            onDismiss = viewModel::dismissCoolapkVerificationRequest,
        )
    }
    val devicePrompt by viewModel.devicePendingPrompt.collectAsState()
    DevicePendingPromptHost(
        prompt = devicePrompt,
        onResolve = viewModel::resolveDevicePrompt,
        onOpenExactAlarmSettings = viewModel::openExactAlarmSettings,
        onOpenAppSettings = viewModel::openAppPermissionSettings,
    )
    if (currentScreen == RhoScreen.Chat) {
        val firstRunAgentConv by viewModel.firstRunAgentConversation.collectAsState()
        if (firstRunAgentConv != null) {
            val globalAgentSettings by viewModel.agentSettings.collectAsState()
            val globalProviders by viewModel.providers.collectAsState()
            RhoAgentSetupDialog(
                conversation = firstRunAgentConv!!,
                agentSettings = globalAgentSettings,
                providers = globalProviders,
                isFirstRun = true,
                onConfirm = viewModel::completeRhoAgentSetup,
                onDismiss = viewModel::markRhoAgentSetupSkipped,
                onOpenProviders = { viewModel.navigateTo(RhoScreen.Providers) },
                onOpenToolsSettings = { viewModel.navigateTo(RhoScreen.ToolsSettings) },
                onOpenConnectorsSettings = { viewModel.navigateTo(RhoScreen.ConnectorsSettings) },
            )
        }
    }
}

@Composable
private fun ChatRootHost(
    viewModel: RhoViewModel,
    isForeground: Boolean,
) {
    val settings by viewModel.settings.collectAsState()
    val providers by viewModel.providers.collectAsState()
    val webProviders by viewModel.webProviders.collectAsState()
    val drawerConversations by viewModel.drawerConversations.collectAsState()
    val pinnedAgentState by viewModel.pinnedAgentState.collectAsState()
    val activeConversation by viewModel.activeConversation.collectAsState()
    val isCompactingAgent by viewModel.isCompactingAgent.collectAsState()
    val draftReasoningEffort by viewModel.draftReasoningEffort.collectAsState()
    val draftEnabledTools by viewModel.draftEnabledTools.collectAsState()
    val draftEnabledConnectors by viewModel.draftEnabledConnectors.collectAsState()
    val connectorConfigs by viewModel.connectorConfigs.collectAsState()
    val streamingMessageId by viewModel.streamingMessageId.collectAsState()
    val activeQueuedMessages by viewModel.activeQueuedMessages.collectAsState()
    val activeComposerRestore by viewModel.activeComposerRestore.collectAsState()
    val statusBanner by viewModel.statusBanner.collectAsState()
    val scrollToUserMessageId by viewModel.scrollToUserMessageId.collectAsState()
    val scrollToItemKey by viewModel.scrollToItemKey.collectAsState()
    val pendingJumpToLastUserTurn by viewModel.pendingJumpToLastUserTurn.collectAsState()
    val pendingQuotedText by viewModel.pendingQuotedText.collectAsState()
    val emptyStateDismissed by viewModel.emptyStateDismissed.collectAsState()
    val chatActions = remember(viewModel) {
        ChatActions(
            onDismissEmptyState = viewModel::dismissEmptyState,
            onUpdatePromptShown = viewModel::markUpdatePromptShown,
            onSaveScrollPosition = viewModel::saveScrollPosition,
            onAcknowledgeJumpToLastUserTurn = viewModel::acknowledgeJumpToLastUserTurn,
            onAcknowledgePendingQuotedText = viewModel::acknowledgePendingQuotedText,
            lookupCapabilities = viewModel::lookupCapabilities,
            resolveMessagePricing = viewModel::resolveMessageModelPricing,
            effectiveSupportsTools = viewModel::effectiveSupportsTools,
            onAcknowledgeUserScroll = viewModel::acknowledgeUserScroll,
            onAcknowledgeItemScroll = viewModel::acknowledgeItemScroll,
            onLocateAudioTrack = viewModel::locateAudioTrack,
            onDismissBanner = viewModel::clearStatusBanner,
            onSelectModel = viewModel::selectModel,
            onSelectReasoningEffort = viewModel::selectReasoningEffort,
            onToggleTool = viewModel::toggleTool,
            onToggleConnector = viewModel::toggleConnector,
            onSelectWebProvider = viewModel::selectWebProvider,
            onNewConversation = viewModel::startNewConversation,
            onOpenRhoAgent = viewModel::openRhoAgent,
            onOpenRhoAgentHub = { viewModel.navigateTo(RhoScreen.RhoAgentHub) },
            onCompactRhoAgent = { viewModel.compactRhoAgent() },
            onFoldRhoAgentContext = viewModel::foldRhoAgentContextOnly,
            onRunAgentTaskNow = viewModel::runAgentTaskNow,
            onContinueProactiveMessage = viewModel::continueProactiveMessage,
            onOpenConversation = viewModel::openConversation,
            findConversation = viewModel::findConversation,
            streamingMessageIdFor = viewModel::streamingMessageIdFor,
            onRenameConversation = viewModel::renameConversation,
            onDeleteConversation = viewModel::deleteConversation,
            onSendMessage = viewModel::sendMessage,
            onSendQueuedMessagesNow = viewModel::sendQueuedMessagesNow,
            onRemoveQueuedMessage = viewModel::removeQueuedMessage,
            onAcknowledgeComposerRestore = viewModel::acknowledgeComposerRestore,
            onEditAndResendMessage = viewModel::editAndResendMessage,
            onRegenerateMessage = viewModel::regenerateAssistantMessage,
            onRetryFromUserMessage = viewModel::retryFromUserMessage,
            onRetryCurrentRound = viewModel::retryCurrentRound,
            onSwitchBranch = viewModel::switchBranch,
            onStopStreaming = viewModel::stopStreaming,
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
            onResolveAttachment = viewModel::importAttachment,
            onListWorkspaceFiles = viewModel::listActiveWorkspaceFiles,
            onImportWorkspaceFile = viewModel::importFileToActiveWorkspace,
            onDeleteWorkspaceFile = viewModel::deleteActiveWorkspaceFile,
        )
    }
    val selectedPair = remember(
        providers,
        activeConversation?.selectedProviderId,
        activeConversation?.selectedModelId,
        settings.lastProviderId,
        settings.lastModelId,
    ) {
        viewModel.selectedProviderAndModel()
    }
    val agentSettingsForChat by viewModel.agentSettings.collectAsState()
    val suggestCompaction = remember(activeConversation, selectedPair, agentSettingsForChat) {
        viewModel.shouldSuggestAgentCompaction(activeConversation, selectedPair?.second)
    }
    val registryReady by viewModel.modelCacheReady.collectAsState()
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
        savedScrollPosition = viewModel.getSavedScrollPosition(activeConversation?.id),
        isForeground = isForeground,
        usageConvertToCny = settings.usageConvertToCny,
        usageUsdToCnyRate = settings.usageUsdToCnyRate,
        activeWorkspaceDir = remember(activeConversation?.id) {
            viewModel.workspaceDirFor(activeConversation?.id)
        },
        webPreviewNetworkPolicy = settings.webPreviewNetworkPolicy,
    )
    ChatScreen(
        state = chatState,
        actions = chatActions,
    )
}
