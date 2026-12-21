package app.rho

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import app.rho.ui.RhoScreen
import app.rho.ui.RhoViewModel
import app.rho.ui.screens.AboutScreen
import app.rho.ui.screens.ChatScreen
import app.rho.ui.screens.CodeViewerScreen
import app.rho.ui.screens.HtmlPreviewScreen
import app.rho.ui.screens.OnboardingScreen
import app.rho.ui.screens.ProviderEditorScreen
import app.rho.ui.screens.ProvidersListScreen
import app.rho.ui.screens.SettingsScreen
import app.rho.ui.theme.RhoTheme

class MainActivity : ComponentActivity() {
    private val viewModel: RhoViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val settings by viewModel.settings.collectAsState()
            RhoTheme(themeMode = settings.themeMode) {
                val stack by viewModel.screenStack.collectAsState()
                val providers by viewModel.providers.collectAsState()
                val conversations by viewModel.conversations.collectAsState()
                val activeConversation by viewModel.activeConversation.collectAsState()
                val draftReasoningEffort by viewModel.draftReasoningEffort.collectAsState()
                val registryRefreshing by viewModel.registryRefreshing.collectAsState()
                val streamingMessageId by viewModel.streamingMessageId.collectAsState()
                val statusBanner by viewModel.statusBanner.collectAsState()
                val scrollToUserMessageId by viewModel.scrollToUserMessageId.collectAsState()
                val pendingJumpToLastUserTurn by viewModel.pendingJumpToLastUserTurn.collectAsState()
                val pendingQuotedText by viewModel.pendingQuotedText.collectAsState()

                var lastDepth by remember { mutableIntStateOf(stack.size) }
                val isForward = stack.size >= lastDepth
                LaunchedEffect(stack.size) {
                    lastDepth = stack.size
                }

                BackHandler(enabled = stack.size > 1) {
                    viewModel.navigateBack()
                }

                val currentScreen = stack.lastOrNull() ?: RhoScreen.Chat
                AnimatedContent(
                    targetState = currentScreen,
                    transitionSpec = {
                        if (isForward) {
                            (slideInHorizontally(
                                animationSpec = tween(260, easing = FastOutSlowInEasing),
                                initialOffsetX = { fullWidth -> fullWidth / 4 },
                            ) + fadeIn(tween(220))) togetherWith (slideOutHorizontally(
                                animationSpec = tween(260, easing = FastOutSlowInEasing),
                                targetOffsetX = { fullWidth -> -fullWidth / 8 },
                            ) + fadeOut(tween(180)))
                        } else {
                            (slideInHorizontally(
                                animationSpec = tween(240, easing = FastOutSlowInEasing),
                                initialOffsetX = { fullWidth -> -fullWidth / 8 },
                            ) + fadeIn(tween(200))) togetherWith (slideOutHorizontally(
                                animationSpec = tween(240, easing = FastOutSlowInEasing),
                                targetOffsetX = { fullWidth -> fullWidth / 4 },
                            ) + fadeOut(tween(180)))
                        }
                    },
                    label = "screen_transition",
                ) { screen ->
                    when (screen) {
                        RhoScreen.Onboarding -> OnboardingScreen(
                            lookupCapabilities = viewModel::lookupCapabilities,
                            onFetchModels = viewModel::fetchModels,
                            onTestModel = viewModel::testModel,
                            onCompleteWithProvider = { provider ->
                                viewModel.saveProvider(provider)
                                viewModel.finishOnboarding()
                            },
                            onSkip = { viewModel.finishOnboarding() },
                        )

                        RhoScreen.Chat -> ChatScreen(
                            providers = providers,
                            conversations = conversations,
                            activeConversation = activeConversation,
                            draftReasoningEffort = draftReasoningEffort,
                            selectedPair = viewModel.selectedProviderAndModel(),
                            streamingMessageId = streamingMessageId,
                            statusBanner = statusBanner,
                            scrollToUserMessageId = scrollToUserMessageId,
                            pendingJumpToLastUserTurn = pendingJumpToLastUserTurn,
                            pendingQuotedText = pendingQuotedText,
                            defaultSaveDirUri = settings.defaultSaveDirUri,
                            defaultSaveDirName = settings.defaultSaveDirName,
                            savedScrollPosition = viewModel.getSavedScrollPosition(activeConversation?.id),
                            onSaveScrollPosition = viewModel::saveScrollPosition,
                            onAcknowledgeJumpToLastUserTurn = viewModel::acknowledgeJumpToLastUserTurn,
                            onAcknowledgePendingQuotedText = viewModel::acknowledgePendingQuotedText,
                            lookupCapabilities = viewModel::lookupCapabilities,
                            onAcknowledgeUserScroll = viewModel::acknowledgeUserScroll,
                            onDismissBanner = viewModel::clearStatusBanner,
                            onSelectModel = viewModel::selectModel,
                            onSelectReasoningEffort = viewModel::selectReasoningEffort,
                            onNewConversation = viewModel::startNewConversation,
                            onOpenConversation = viewModel::openConversation,
                            onRenameConversation = viewModel::renameConversation,
                            onDeleteConversation = viewModel::deleteConversation,
                            onSendMessage = viewModel::sendMessage,
                            onEditAndResendMessage = viewModel::editAndResendMessage,
                            onRegenerateMessage = viewModel::regenerateAssistantMessage,
                            onSwitchBranch = viewModel::switchBranch,
                            onStopStreaming = viewModel::stopStreaming,
                            onOpenSettings = { viewModel.navigateTo(RhoScreen.Settings) },
                            onOpenProviders = { viewModel.navigateTo(RhoScreen.Providers) },
                            onPreviewHtml = { html, title ->
                                viewModel.navigateTo(RhoScreen.HtmlPreview(html = html, title = title))
                            },
                            onOpenCodeViewer = { code, language ->
                                viewModel.navigateTo(RhoScreen.CodeViewer(code = code, language = language))
                            },
                            onResolveAttachment = viewModel::copyTextAttachmentPreview,
                        )

                        RhoScreen.Settings -> SettingsScreen(
                            providerCount = providers.size,
                            themeMode = settings.themeMode,
                            defaultSaveDirUri = settings.defaultSaveDirUri,
                            defaultSaveDirName = settings.defaultSaveDirName,
                            onThemeModeChange = viewModel::setThemeMode,
                            onDefaultSaveDirChange = viewModel::setDefaultSaveDir,
                            onOpenProviders = { viewModel.navigateTo(RhoScreen.Providers) },
                            onOpenAbout = { viewModel.navigateTo(RhoScreen.About) },
                            onBack = { viewModel.navigateBack() },
                        )

                        RhoScreen.Providers -> ProvidersListScreen(
                            providers = providers,
                            onAddProvider = { viewModel.navigateTo(RhoScreen.ProviderEditor(null)) },
                            onEditProvider = { p -> viewModel.navigateTo(RhoScreen.ProviderEditor(p.id)) },
                            onBack = { viewModel.navigateBack() },
                        )

                        is RhoScreen.ProviderEditor -> {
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

                        is RhoScreen.HtmlPreview -> HtmlPreviewScreen(
                            html = screen.html,
                            title = screen.title,
                            defaultSaveDirUri = settings.defaultSaveDirUri,
                            defaultSaveDirName = settings.defaultSaveDirName,
                            onBack = { viewModel.navigateBack() },
                        )

                        is RhoScreen.CodeViewer -> CodeViewerScreen(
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

                        RhoScreen.About -> AboutScreen(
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
        }
    }
}
