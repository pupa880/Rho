package app.rho.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.rho.core.data.RhoRepository
import app.rho.core.model.Conversation
import app.rho.platform.AndroidAttachmentHelper
import app.rho.platform.ReplyNotificationHelper
import app.rho.ui.vm.AgentUiController
import app.rho.ui.vm.ChatSessionController
import app.rho.ui.vm.ChatStreamingBridge
import app.rho.ui.vm.ConnectorUiController
import app.rho.ui.vm.SettingsAndStorageController
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Root ViewModel hosting navigation state, global banners, and the 5 domain UI controllers:
 * [chat], [streaming], [agent], [connectors], and [settings].
 */
class RhoViewModel(application: Application, private val repository: RhoRepository) : AndroidViewModel(application) {
    private val appContext = application.applicationContext
    private val attachmentHelper = AndroidAttachmentHelper(appContext, repository)

    private val _storageRevision = MutableStateFlow(0L)
    val storageRevision: StateFlow<Long> = _storageRevision.asStateFlow()
    private fun bumpStorageRevision() {
        _storageRevision.update { it + 1L }
    }

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    private val _screenStack = MutableStateFlow<List<RhoScreen>>(
        listOf(
            if (repository.providers.value.isEmpty() && !repository.settings.value.onboardingCompleted) {
                RhoScreen.Onboarding
            } else {
                RhoScreen.Chat
            }
        )
    )
    val screenStack: StateFlow<List<RhoScreen>> = _screenStack.asStateFlow()

    internal val chat: ChatSessionController = ChatSessionController(
        appContext = appContext,
        repository = repository,
        scope = viewModelScope,
        onNavigateToChat = ::navigateToChat,
        onNavigateBack = { navigateBack() },
        onSyncForegroundFlag = ::syncRhoAgentForegroundFlag,
        onBumpStorageRevision = ::bumpStorageRevision,
    )

    internal val streaming: ChatStreamingBridge = ChatStreamingBridge(
        appContext = appContext,
        repository = repository,
        scope = viewModelScope,
        attachmentHelper = attachmentHelper,
        session = chat,
        onStatusBanner = ::showStatusBanner,
        tryAutoCompactAgentBeforeSend = { baseConv, provider, model, onCompacted ->
            agent.tryLaunchAutoCompactBeforeSend(baseConv, provider, model, onCompacted)
        },
    )

    internal val agent: AgentUiController = AgentUiController(
        appContext = appContext,
        repository = repository,
        scope = viewModelScope,
        activeConversation = chat.activeConversation,
        activeConversationId = chat.activeConversationId,
        streamingMessageIds = streaming.streamingMessageIds,
        isConversationStreaming = streaming::isConversationStreaming,
        selectedProviderAndModel = chat::selectedProviderAndModel,
        onStatusBanner = ::showStatusBanner,
        onSendMessage = streaming::sendMessage,
    )

    internal val connectors: ConnectorUiController = ConnectorUiController(
        repository = repository,
        scope = viewModelScope,
        getActiveConversation = { chat.activeConversation.value },
        getDraftEnabledConnectors = { chat.draftEnabledConnectors.value },
        setDraftEnabledConnectors = chat::updateDraftEnabledConnectors,
    )

    internal val settings: SettingsAndStorageController = SettingsAndStorageController(
        appContext = appContext,
        repository = repository,
        scope = viewModelScope,
        attachmentHelper = attachmentHelper,
        activeConversationId = chat.activeConversationId,
        onStatusBanner = ::showStatusBanner,
        onBumpStorageRevision = ::bumpStorageRevision,
        onFinishOnboardingScreen = { _screenStack.value = listOf(RhoScreen.Chat) },
        onBeforeReplaceBackup = streaming::stopAllAndClearQueues,
        onAfterBackupApplied = chat::syncAfterBackupApplied,
    )

    init {
        syncRhoAgentForegroundFlag()
        connectors.initBiliAutoRefresh()
        settings.initStartupChecks()
    }

    override fun onCleared() {
        streaming.onCleared()
        super.onCleared()
    }

    fun currentScreen(): RhoScreen = _screenStack.value.lastOrNull() ?: RhoScreen.Chat

    fun navigateTo(screen: RhoScreen) {
        val current = _screenStack.value
        if (current.lastOrNull() == screen) return
        val existingIdx = current.indexOfLast { it == screen }
        _screenStack.value = if (existingIdx >= 0) current.take(existingIdx + 1) else current + screen
        syncRhoAgentForegroundFlag()
    }

    fun navigateBack(): Boolean {
        val stack = _screenStack.value
        if (stack.size <= 1) return false
        _screenStack.value = stack.dropLast(1)
        syncRhoAgentForegroundFlag()
        return true
    }

    fun navigateToChat() {
        val stack = _screenStack.value
        if (RhoScreen.Chat in stack && stack.lastOrNull() != RhoScreen.Chat) {
            _screenStack.value = listOf(RhoScreen.Chat)
            syncRhoAgentForegroundFlag()
        }
    }

    private fun syncRhoAgentForegroundFlag() {
        val onChat = _screenStack.value.lastOrNull() == RhoScreen.Chat
        val isAgent = chat.activeConversationId.value == Conversation.RHO_AGENT_ID
        repository.isRhoAgentActiveInForeground = onChat && isAgent
        if (onChat && isAgent) repository.agentStore.clearUnreadProactiveCount()
    }

    fun onForegroundResumed() {
        syncRhoAgentForegroundFlag()
        if (_screenStack.value.lastOrNull() == RhoScreen.Chat) {
            chat.activeConversationId.value?.let { ReplyNotificationHelper.cancelForConversation(appContext, it) }
        }
    }

    fun showStatusBanner(message: String) {
        _statusBanner.value = message
    }

    fun clearStatusBanner() {
        _statusBanner.value = null
    }

    fun deleteConversation(conversationId: String) =
        chat.deleteConversation(conversationId, streaming::onConversationDeleted)
}
