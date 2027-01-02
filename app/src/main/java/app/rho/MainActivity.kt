package app.rho

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.rho.core.data.AgentCompactionService
import app.rho.core.data.InjectedSystemPromptSection
import app.rho.core.model.BuiltInWebProviderPresets
import app.rho.core.model.ConnectorConfig
import app.rho.core.model.ConnectorId
import app.rho.core.model.pendingUpdatePrompt
import app.rho.core.model.ToolCategory
import app.rho.ui.NAV_PARALLAX_FRACTION
import app.rho.ui.NAV_POP_MS
import app.rho.ui.NAV_PUSH_MS
import app.rho.ui.NAV_SCRIM_ALPHA
import app.rho.ui.NAV_SLIDE_EASING
import app.rho.ui.OverlayNavigationHost
import app.rho.ui.OverlayPredictiveBackState
import app.rho.ui.ReplyNotificationHelper
import app.rho.ui.RhoStreamService
import app.rho.ui.RhoScreen
import app.rho.ui.RhoViewModel
import app.rho.ui.StartupScreen
import app.rho.ui.StartupState
import app.rho.ui.StartupViewModel
import app.rho.ui.audio.AudioPlaybackController
import app.rho.ui.audio.RhoAudioService
import app.rho.ui.screens.AboutActions
import app.rho.ui.screens.AboutScreen
import app.rho.ui.screens.AboutUiState
import app.rho.ui.screens.BiliLoginActions
import app.rho.ui.screens.BiliLoginScreen
import app.rho.ui.screens.ChatScreen
import app.rho.ui.screens.CodeViewerScreen
import app.rho.ui.screens.ConnectorCacheUiState
import app.rho.ui.screens.CoolapkVerificationPrompt
import app.rho.ui.screens.CoolapkAccessScreen
import app.rho.ui.screens.CoolapkAccessActions
import app.rho.ui.screens.ConnectorDetailScreen
import app.rho.ui.screens.ConnectorWebViewLoginConfigs
import app.rho.ui.screens.ConnectorWebViewLoginScreen
import app.rho.ui.screens.ConnectorsSettingsScreen
import app.rho.ui.screens.DeviceOsPermissionsActions
import app.rho.ui.screens.DevicePendingPromptHost
import app.rho.ui.screens.CurlSettingsScreen
import app.rho.ui.screens.HtmlPreviewScreen
import app.rho.ui.screens.McpSettingsScreen
import app.rho.ui.screens.OnboardingScreen
import app.rho.ui.screens.PermissionsSettingsActions
import app.rho.ui.screens.PermissionsSettingsScreen
import app.rho.ui.screens.PermissionsSettingsUiState
import app.rho.ui.screens.ProviderEditorScreen
import app.rho.ui.screens.ProvidersListScreen
import app.rho.ui.screens.QuickJsSettingsScreen
import app.rho.ui.screens.RemindersSettingsScreen
import app.rho.ui.screens.SettingsActions
import app.rho.ui.screens.SettingsScreen
import app.rho.ui.screens.SettingsUiState
import app.rho.ui.screens.SystemPromptSettingsScreen
import app.rho.ui.screens.ToolsSettingsScreen
import app.rho.ui.screens.ToolsSettingsUiState
import app.rho.ui.screens.WebProviderEditorScreen
import app.rho.ui.screens.WebToolsSettingsScreen
import app.rho.ui.screens.WorkspaceSettingsScreen
import app.rho.ui.screens.agent.RhoAgentHubActions
import app.rho.ui.screens.agent.RhoAgentHubScreen
import app.rho.ui.screens.agent.RhoAgentHubUiState
import app.rho.ui.screens.agent.RhoAgentSetupDialog
import app.rho.ui.screens.chat.ChatActions
import app.rho.ui.screens.chat.ChatUiState
import app.rho.ui.screens.storage.ConversationStorageActions
import app.rho.ui.screens.storage.ConversationStorageScreen
import app.rho.ui.screens.storage.ConversationStorageUiState
import app.rho.ui.screens.storage.StorageUsageActions
import app.rho.ui.screens.storage.StorageUsageScreen
import app.rho.ui.screens.storage.StorageUsageUiState
import app.rho.ui.screens.usage.UsageStatsActions
import app.rho.ui.screens.usage.UsageStatsScreen
import app.rho.ui.screens.usage.UsageStatsUiState
import app.rho.ui.theme.RhoTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    private val startup: StartupViewModel by viewModels()
    private val pendingLocateAudioTrigger = MutableStateFlow(0)
    private val pendingOpenConversationId = MutableStateFlow<String?>(null)
    private var notificationPermissionRequestedThisSession = false
    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* playback and streaming proceed regardless of user choice */ }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumeLocateAudioIntent(intent)
        consumeOpenConversationIntent(intent)
    }

    private fun consumeLocateAudioIntent(intent: Intent?) {
        if (intent?.action == RhoAudioService.ACTION_LOCATE_AUDIO) {
            intent.action = null
            pendingLocateAudioTrigger.update { it + 1 }
        }
    }

    private fun consumeOpenConversationIntent(intent: Intent?) {
        if (intent?.action == ReplyNotificationHelper.ACTION_OPEN_CONVERSATION) {
            val convId = intent.getStringExtra(ReplyNotificationHelper.EXTRA_CONVERSATION_ID)
            intent.action = null
            intent.removeExtra(ReplyNotificationHelper.EXTRA_CONVERSATION_ID)
            if (!convId.isNullOrBlank()) {
                pendingOpenConversationId.value = convId
            }
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !notificationPermissionRequestedThisSession &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionRequestedThisSession = true
            try {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } catch (_: Throwable) {
            }
        }
    }

    override fun onStart() {
        super.onStart()
        ReplyNotificationHelper.setAppInForeground(true)
        RhoStreamService.onAppEnteredForeground(applicationContext)
    }

    override fun onPause() {
        if (!isChangingConfigurations) {
            RhoStreamService.onAppLeavingForeground(applicationContext)
        }
        super.onPause()
    }

    override fun onStop() {
        ReplyNotificationHelper.setAppInForeground(false)
        (startup.state.value as? StartupState.Ready)?.repository?.flushConversationsIfDirty()
        super.onStop()
    }

    override fun onDestroy() {
        AudioPlaybackController.onRequestNotificationPermission = null
        ReplyNotificationHelper.onRequestNotificationPermission = null
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AudioPlaybackController.attach(applicationContext)
        consumeLocateAudioIntent(intent)
        consumeOpenConversationIntent(intent)
        AudioPlaybackController.onRequestNotificationPermission = ::requestNotificationPermissionIfNeeded
        ReplyNotificationHelper.onRequestNotificationPermission = ::requestNotificationPermissionIfNeeded
        val startupState = startup.state
        enableEdgeToEdge()
        // Removing a focused AndroidView makes Android synchronously refocus the window.
        // Let the stable content frame take that request before Compose can remeasure a
        // LazyColumn in the middle of applying its changes. Direct child requests still work.
        findViewById<View>(android.R.id.content).isFocusableInTouchMode = true
        setContent {
            val boot by startupState.collectAsState()
            Crossfade(
                targetState = boot as? StartupState.Ready,
                animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
                label = "startup_ready_transition",
            ) { ready ->
                if (ready == null) {
                    StartupScreen(boot == StartupState.Failed, startup::retry)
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
                    }
                }
            }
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

        RhoScreen.Settings -> {
            val settings by viewModel.settings.collectAsState()
            val providers by viewModel.providers.collectAsState()
            val conversationCount by viewModel.conversationCount.collectAsState()
            val transitionSettled = app.rho.ui.motion.rememberOverlayTransitionSettled()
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

        RhoScreen.PermissionsSettings -> {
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

        RhoScreen.RemindersSettings -> {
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

        RhoScreen.ToolsSettings -> {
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

        RhoScreen.QuickJsSettings -> {
            val settings by viewModel.settings.collectAsState()
            QuickJsSettingsScreen(
                config = settings.quickJsConfig,
                onSave = viewModel::updateQuickJsConfig,
                onBack = { viewModel.navigateBack() },
            )
        }

        RhoScreen.CurlSettings -> {
            val settings by viewModel.settings.collectAsState()
            CurlSettingsScreen(
                config = settings.curlConfig,
                onSave = viewModel::updateCurlConfig,
                onBack = { viewModel.navigateBack() },
            )
        }

        RhoScreen.WorkspaceSettings -> {
            val settings by viewModel.settings.collectAsState()
            WorkspaceSettingsScreen(
                config = settings.workspaceConfig,
                onSave = viewModel::updateWorkspaceConfig,
                onBack = { viewModel.navigateBack() },
            )
        }

        RhoScreen.SystemPromptSettings -> {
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
            val transitionSettled = app.rho.ui.motion.rememberOverlayTransitionSettled()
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

        RhoScreen.StorageUsage -> {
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

        is RhoScreen.ConversationStorage -> {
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

        RhoScreen.ConnectorsSettings -> {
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

        RhoScreen.McpSettings -> {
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

        is RhoScreen.ConnectorDetail -> {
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
                connectorId = screen.connectorId,
                config = cfg,
                isEnabled = screen.connectorId in enabledConnectors,
                onToggleEnabled = { enabled ->
                    viewModel.setConnectorEnabled(screen.connectorId, enabled)
                },
                permissions = permissions,
                howItWorksText = howItWorksText,
                autoRefreshEnabled = screen.connectorId == ConnectorId.BILIBILI && biliAutoRefresh,
                devicePermissionsActions = deviceActions,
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
                    actions = remember(viewModel) { CoolapkAccessActions(viewModel::saveCoolapkCookie, viewModel::prepareCoolapkVerification, viewModel::completeCoolapkVerification, viewModel::finishCoolapkVerification) },
                    onSuccess = { viewModel.navigateBack() },
                    onBack = { viewModel.navigateBack() },
                )
                ConnectorId.TONGHUASHUN, ConnectorId.MCP, ConnectorId.DEVICE -> Unit
            }
        }

        RhoScreen.CoolapkVerification -> CoolapkAccessScreen(
            actions = remember(viewModel) { CoolapkAccessActions(viewModel::saveCoolapkCookie, viewModel::prepareCoolapkVerification, viewModel::completeCoolapkVerification, viewModel::finishCoolapkVerification) },
            onSuccess = { viewModel.navigateBack() },
            onBack = { viewModel.navigateBack() },
            startWithVerification = true,
        )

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
            val activeConvId by viewModel.activeConversationId.collectAsState()
            val workspaceDir = remember(activeConvId) {
                viewModel.workspaceDirFor(activeConvId)
            }
            HtmlPreviewScreen(
                html = screen.html,
                title = screen.title,
                isWidget = screen.isWidget,
                startInCode = screen.startInCode,
                workspaceRoot = workspaceDir,
                networkPolicy = settings.webPreviewNetworkPolicy,
                onQuoteText = viewModel::quoteTextFromViewer,
                onBack = { viewModel.navigateBack() },
            )
        }

        is RhoScreen.CodeViewer -> {
            CodeViewerScreen(
                code = screen.code,
                language = screen.language,
                onQuoteText = viewModel::quoteTextFromViewer,
                onPreviewHtml = { html, title ->
                    viewModel.navigateTo(RhoScreen.HtmlPreview(html = html, title = title))
                },
                onPreviewWidget = { code, title ->
                    viewModel.navigateTo(RhoScreen.HtmlPreview(html = code, title = title, isWidget = true))
                },
                onBack = { viewModel.navigateBack() },
            )
        }

        RhoScreen.RhoAgentHub -> {
            val agentSettings by viewModel.agentSettings.collectAsState()
            val agentTasks by viewModel.agentTasks.collectAsState()
            val runLogs by viewModel.agentTaskRunLogs.collectAsState()
            val providers by viewModel.providers.collectAsState()
            val rhoAgentConv by viewModel.rhoAgentConversation.collectAsState()
            val isCompacting by viewModel.isCompactingAgent.collectAsState()
            val runningTaskIds by viewModel.runningAgentTaskIds.collectAsState()
            val isRunningCheckIn by viewModel.isRunningCheckIn.collectAsState()
            val uncompactedCount = remember(rhoAgentConv) {
                AgentCompactionService.uncompactedMessageCount(rhoAgentConv)
            }
            val latestContextTokens = remember(rhoAgentConv) {
                AgentCompactionService.latestContextInputTokens(rhoAgentConv)
            }
            val agentModelContextWindow = remember(rhoAgentConv, providers) {
                val p = providers.firstOrNull { it.id == rhoAgentConv?.selectedProviderId && it.enabled }
                val m = p?.models?.firstOrNull { it.id == rhoAgentConv?.selectedModelId }
                m?.capabilities?.contextWindow ?: m?.id?.let { viewModel.lookupCapabilities(it)?.contextWindow }
            }
            val effectiveSuggestTokens = remember(agentModelContextWindow, agentSettings) {
                AgentCompactionService.effectiveSuggestTokenThreshold(agentModelContextWindow, agentSettings)
            }
            val transitionSettled = app.rho.ui.motion.rememberOverlayTransitionSettled()
            val appCtx = androidx.compose.ui.platform.LocalContext.current.applicationContext
            var permRefreshTick by remember { mutableStateOf(0) }
            LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { permRefreshTick++ }
            val systemPermStatus by produceState(
                initialValue = Triple(true, true, true),
                key1 = permRefreshTick,
                key2 = transitionSettled,
            ) {
                if (!transitionSettled && permRefreshTick <= 1) return@produceState
                value = withContext(Dispatchers.IO) {
                    val notifications = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                        ContextCompat.checkSelfPermission(appCtx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
                    val exactAlarms = viewModel.canScheduleExactAlarms()
                    val battery = viewModel.isIgnoringBatteryOptimizations()
                    Triple(notifications, exactAlarms, battery)
                }
            }
            val (notificationsGranted, exactAlarmsGranted, batteryIgnored) = systemPermStatus
            val hubActions = remember(viewModel) {
                RhoAgentHubActions(
                    onLoadMemory = viewModel::loadAgentMemorySnapshot,
                    onSaveCoreMemory = viewModel::saveAgentCoreMemory,
                    onReadDailyLog = viewModel::readAgentDailyLog,
                    onDeleteDailyLog = viewModel::deleteAgentDailyLog,
                    onCompactNow = { viewModel.compactRhoAgent() },
                    onFoldContextOnly = viewModel::foldRhoAgentContextOnly,
                    onLoadAgentPromptPreview = viewModel::agentPromptPreviewSections,
                    onSaveTask = viewModel::saveAgentTask,
                    onToggleTask = viewModel::toggleAgentTaskEnabled,
                    onDeleteTask = viewModel::deleteAgentTask,
                    onRunTaskNow = viewModel::runAgentTaskNow,
                    onRunCheckInNow = viewModel::runAgentCheckInNow,
                    onUpdateAgentSettings = viewModel::updateAgentSettings,
                    onSaveAgentSecret = viewModel::saveAgentSecret,
                    onDeleteAgentSecret = viewModel::deleteAgentSecret,
                    onOpenAppPermissionSettings = viewModel::openAppPermissionSettings,
                    onOpenExactAlarmSettings = viewModel::openExactAlarmSettings,
                    onOpenBatteryOptimizationSettings = viewModel::openBatteryOptimizationSettings,
                    onUpdateAgentConversation = viewModel::updateRhoAgentConversation,
                    onOpenProviders = { viewModel.navigateTo(RhoScreen.Providers) },
                    onOpenToolsSettings = { viewModel.navigateTo(RhoScreen.ToolsSettings) },
                    onOpenConnectorsSettings = { viewModel.navigateTo(RhoScreen.ConnectorsSettings) },
                    onBack = { viewModel.navigateBack() },
                )
            }
            RhoAgentHubScreen(
                state = RhoAgentHubUiState(
                    agentSettings = agentSettings,
                    tasks = agentTasks,
                    runLogs = runLogs,
                    providers = providers,
                    uncompactedMessageCount = uncompactedCount,
                    latestContextTokens = latestContextTokens,
                    effectiveSuggestTokens = effectiveSuggestTokens,
                    isCompacting = isCompacting,
                    runningTaskIds = runningTaskIds,
                    isRunningCheckIn = isRunningCheckIn,
                    notificationsGranted = notificationsGranted,
                    exactAlarmsGranted = exactAlarmsGranted,
                    batteryOptimizationIgnored = batteryIgnored,
                    agentConversation = rhoAgentConv,
                ),
                actions = hubActions,
            )
        }

        RhoScreen.About -> {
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
    }
}
