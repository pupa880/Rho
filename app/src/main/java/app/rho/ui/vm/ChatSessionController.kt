package app.rho.ui.vm

import android.content.Context
import app.rho.core.data.RhoRepository
import app.rho.core.model.BackupImportMode
import app.rho.core.model.BuiltInToolId
import app.rho.core.model.ConnectorId
import app.rho.core.model.Conversation
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProviderConfig
import app.rho.core.model.ReasoningEffort
import app.rho.platform.ReplyNotificationHelper
import app.rho.ui.audio.AudioTrackSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

internal class ChatSessionController(
    private val appContext: Context,
    private val repository: RhoRepository,
    scope: CoroutineScope,
    private val onNavigateToChat: () -> Unit,
    private val onNavigateBack: () -> Unit,
    private val onSyncForegroundFlag: () -> Unit,
    private val onBumpStorageRevision: () -> Unit,
) {
    val conversations: StateFlow<List<Conversation>> = repository.conversations

    private val _activeConversationId = MutableStateFlow<String?>(repository.conversations.value.firstOrNull()?.id)
    val activeConversationId: StateFlow<String?> = _activeConversationId.asStateFlow()

    val conversationCount: StateFlow<Int> = repository.conversations
        .map { it.size }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, repository.conversations.value.size)

    val activeConversation: StateFlow<Conversation?> = combine(
        repository.conversations,
        _activeConversationId,
    ) { list, id ->
        if (id == null) null else list.firstOrNull { it.id == id }
    }.distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, repository.conversations.value.firstOrNull())

    /** Kept only in memory while on the blank draft screen so repeated "New chat" taps never add empty items. */
    private val _draftReasoningEffort = MutableStateFlow(ReasoningEffort.AUTO)
    val draftReasoningEffort: StateFlow<ReasoningEffort> = _draftReasoningEffort.asStateFlow()

    /** Inherited from [app.rho.core.model.AppSettings.defaultEnabledTools] for new conversations. */
    private val _draftEnabledTools = MutableStateFlow(repository.settings.value.defaultEnabledTools)
    val draftEnabledTools: StateFlow<Set<BuiltInToolId>> = _draftEnabledTools.asStateFlow()

    /** Inherited from [app.rho.core.model.AppSettings.defaultEnabledConnectors] for new conversations. */
    private val _draftEnabledConnectors = MutableStateFlow(repository.settings.value.defaultEnabledConnectors)
    val draftEnabledConnectors: StateFlow<Set<ConnectorId>> = _draftEnabledConnectors.asStateFlow()

    val activeEnabledConnectors: StateFlow<Set<ConnectorId>> = combine(
        activeConversation.map { it?.enabledConnectors }.distinctUntilChanged(),
        _draftEnabledConnectors,
    ) { convConnectors, draftConnectors ->
        convConnectors ?: draftConnectors
    }.distinctUntilChanged()
        .stateIn(
            scope,
            SharingStarted.Eagerly,
            activeConversation.value?.enabledConnectors ?: _draftEnabledConnectors.value,
        )

    private val _scrollToUserMessageId = MutableStateFlow<String?>(null)
    val scrollToUserMessageId: StateFlow<String?> = _scrollToUserMessageId.asStateFlow()

    private val _scrollToItemKey = MutableStateFlow<String?>(null)
    val scrollToItemKey: StateFlow<String?> = _scrollToItemKey.asStateFlow()

    /** Set when entering an existing conversation from cold start or the drawer so it snaps to the last user turn at top. */
    private val _pendingJumpToLastUserTurn = MutableStateFlow(_activeConversationId.value != null)
    val pendingJumpToLastUserTurn: StateFlow<Boolean> = _pendingJumpToLastUserTurn.asStateFlow()

    /** One-shot quoted text returned from [app.rho.ui.RhoScreen.CodeViewer] back to [app.rho.ui.RhoScreen.Chat]. */
    private val _pendingQuotedText = MutableStateFlow<String?>(null)
    val pendingQuotedText: StateFlow<String?> = _pendingQuotedText.asStateFlow()

    /** Hides the empty-chat logo/hint after the user taps the input box; resets only on New Conversation. */
    private val _emptyStateDismissed = MutableStateFlow(false)
    val emptyStateDismissed: StateFlow<Boolean> = _emptyStateDismissed.asStateFlow()

    /** In-memory scroll positions preserved across screen navigation (e.g. HTML preview -> back). */
    private val savedScrollPositions = mutableMapOf<String, Pair<Int, Int>>()

    fun quoteTextFromViewer(text: String) {
        val cleaned = text.trim { it.isWhitespace() || it == '\u00A0' || it == '\u3000' }
        if (cleaned.isNotEmpty()) {
            _pendingQuotedText.value = cleaned
        }
        onNavigateBack()
    }

    fun acknowledgePendingQuotedText() {
        _pendingQuotedText.value = null
    }

    fun acknowledgeUserScroll(expectedId: String) {
        if (_scrollToUserMessageId.value == expectedId) {
            _scrollToUserMessageId.value = null
        }
    }

    fun acknowledgeItemScroll(expectedKey: String) {
        if (_scrollToItemKey.value == expectedKey) {
            _scrollToItemKey.value = null
        }
    }

    fun locateAudioTrack(track: AudioTrackSource) {
        onNavigateToChat()
        val targetConvId = track.conversationId
        val targetItemKey = track.itemKey
        if (targetConvId != null && targetConvId != _activeConversationId.value) {
            if (repository.conversations.value.none { it.id == targetConvId }) return
            _pendingJumpToLastUserTurn.value = false
            savedScrollPositions.remove(targetConvId)
            _activeConversationId.value = targetConvId
        }
        if (targetItemKey != null) {
            _scrollToItemKey.value = targetItemKey
        }
    }

    fun acknowledgeJumpToLastUserTurn() {
        _pendingJumpToLastUserTurn.value = false
    }

    fun dismissEmptyState() {
        _emptyStateDismissed.value = true
    }

    fun saveScrollPosition(conversationId: String, firstVisibleItemIndex: Int, firstVisibleItemScrollOffset: Int) {
        savedScrollPositions[conversationId] = firstVisibleItemIndex to firstVisibleItemScrollOffset
    }

    fun getSavedScrollPosition(conversationId: String?): Pair<Int, Int>? =
        if (conversationId == null) null else savedScrollPositions[conversationId]

    fun selectedProviderAndModel(): Pair<ProviderConfig, ModelConfig>? {
        val conv = activeConversation.value
        repository.providerStore.findModel(conv?.selectedProviderId, conv?.selectedModelId)?.let { return it }

        val s = repository.settings.value
        repository.providerStore.findModel(s.lastProviderId, s.lastModelId)?.let { return it }

        val fallbackProvider = repository.providers.value.firstOrNull { it.enabled && it.models.isNotEmpty() } ?: return null
        return fallbackProvider to fallbackProvider.models.first()
    }

    fun resolveProviderAndModelFor(conv: Conversation): Pair<ProviderConfig, ModelConfig>? {
        repository.providerStore.findModel(conv.selectedProviderId, conv.selectedModelId)?.let { return it }
        val s = repository.settings.value
        repository.providerStore.findModel(s.lastProviderId, s.lastModelId)?.let { return it }
        val fallbackProvider = repository.providers.value.firstOrNull { it.enabled && it.models.isNotEmpty() } ?: return null
        return fallbackProvider to fallbackProvider.models.first()
    }

    fun selectModel(provider: ProviderConfig, model: ModelConfig) {
        repository.providerStore.updateSettings {
            it.copy(lastProviderId = provider.id, lastModelId = model.id)
        }
        val conv = activeConversation.value
        if (conv != null) {
            repository.conversationStore.upsertConversation(
                conv.copy(
                    selectedProviderId = provider.id,
                    selectedModelId = model.id,
                )
            )
        }
    }

    fun selectReasoningEffort(effort: ReasoningEffort) {
        val conv = activeConversation.value
        if (conv != null) {
            repository.conversationStore.upsertConversation(conv.copy(reasoningEffort = effort))
        } else {
            _draftReasoningEffort.value = effort
        }
    }

    fun toggleTool(toolId: BuiltInToolId) {
        val conv = activeConversation.value
        if (conv?.isRhoAgent == true) {
            if (toolId == BuiltInToolId.WORKSPACE) return
            val current = conv.enabledTools + BuiltInToolId.WORKSPACE
            val next = (if (toolId in current) current - toolId else current + toolId) + BuiltInToolId.WORKSPACE
            repository.conversationStore.upsertConversation(conv.copy(enabledTools = next))
            return
        }
        val current = conv?.enabledTools ?: _draftEnabledTools.value
        val next = if (toolId in current) current - toolId else current + toolId
        repository.providerStore.updateSettings { it.copy(defaultEnabledTools = next) }
        if (conv != null) {
            repository.conversationStore.upsertConversation(conv.copy(enabledTools = next))
        } else {
            _draftEnabledTools.value = next
        }
    }

    fun updateDraftEnabledConnectors(next: Set<ConnectorId>) {
        _draftEnabledConnectors.value = next
    }

    fun startNewConversation() {
        // Keep any existing background conversation streams running untouched.
        _activeConversationId.value = null
        _draftReasoningEffort.value = ReasoningEffort.AUTO
        _draftEnabledTools.value = repository.settings.value.defaultEnabledTools
        _draftEnabledConnectors.value = repository.settings.value.defaultEnabledConnectors
        _pendingJumpToLastUserTurn.value = false
        _emptyStateDismissed.value = false
        onSyncForegroundFlag()
    }

    fun openRhoAgent() {
        repository.agentStore.ensureRhoAgentConversation()
        savedScrollPositions.remove(Conversation.RHO_AGENT_ID)
        _activeConversationId.value = Conversation.RHO_AGENT_ID
        _pendingJumpToLastUserTurn.value = true
        repository.agentStore.clearUnreadProactiveCount()
        ReplyNotificationHelper.cancelForConversation(appContext, Conversation.RHO_AGENT_ID)
        onSyncForegroundFlag()
    }

    fun openConversation(conversationId: String) {
        if (conversationId == Conversation.RHO_AGENT_ID) {
            openRhoAgent()
            return
        }
        // Keep other conversations streaming in the background while switching views.
        savedScrollPositions.remove(conversationId)
        _activeConversationId.value = conversationId
        _pendingJumpToLastUserTurn.value = true
        ReplyNotificationHelper.cancelForConversation(appContext, conversationId)
        onSyncForegroundFlag()
    }

    fun findConversation(conversationId: String): Conversation? =
        repository.conversations.value.firstOrNull { it.id == conversationId }

    fun openConversationFromNotification(conversationId: String) {
        onNavigateToChat()
        ReplyNotificationHelper.cancelForConversation(appContext, conversationId)
        if (conversationId == Conversation.RHO_AGENT_ID) {
            openRhoAgent()
            return
        }
        if (conversationId != _activeConversationId.value &&
            repository.conversations.value.any { it.id == conversationId }
        ) {
            savedScrollPositions.remove(conversationId)
            _activeConversationId.value = conversationId
            _pendingJumpToLastUserTurn.value = true
            onSyncForegroundFlag()
        }
    }

    fun renameConversation(conversationId: String, newTitle: String) {
        if (conversationId == Conversation.RHO_AGENT_ID) return
        val target = repository.conversations.value.firstOrNull { it.id == conversationId } ?: return
        val cleaned = newTitle.trim()
        if (cleaned.isEmpty()) return
        repository.conversationStore.upsertConversation(target.copy(title = cleaned, isTitleCustom = true))
    }

    fun deleteConversation(conversationId: String, onBeforeDelete: (String) -> Unit) {
        if (conversationId == Conversation.RHO_AGENT_ID) return
        onBeforeDelete(conversationId)
        if (_activeConversationId.value == conversationId) {
            _activeConversationId.value = null
        }
        repository.conversationStore.deleteConversation(conversationId)
        onBumpStorageRevision()
        if (_activeConversationId.value == null) {
            _activeConversationId.value = repository.conversations.value.firstOrNull { !it.isRhoAgent }?.id
        }
        onSyncForegroundFlag()
    }

    fun onNewUserMessageDispatched(
        conversationId: String,
        userMessageId: String,
        isNewConversation: Boolean,
    ) {
        // Avoid hijacking navigation if the user already switched to another conversation during async IO.
        val shouldActivateNew = isNewConversation && _activeConversationId.value == null
        val isActive = shouldActivateNew || _activeConversationId.value == conversationId
        if (shouldActivateNew) {
            _activeConversationId.value = conversationId
        }
        if (isActive) {
            _pendingJumpToLastUserTurn.value = false
            _scrollToUserMessageId.value = userMessageId
        }
    }

    fun clearScrollStateForConversation(conversationId: String, scrollToUserMsgId: String? = null) {
        savedScrollPositions.remove(conversationId)
        _pendingJumpToLastUserTurn.value = false
        if (scrollToUserMsgId != null) {
            _scrollToUserMessageId.value = scrollToUserMsgId
        }
    }

    fun setScrollToUserMessageId(userMessageId: String) {
        _scrollToUserMessageId.value = userMessageId
    }

    fun syncAfterBackupApplied(mode: BackupImportMode) {
        val currentId = _activeConversationId.value
        val convs = repository.conversations.value
        if (currentId != null && convs.none { it.id == currentId }) {
            _activeConversationId.value = convs.firstOrNull()?.id
        } else if (currentId == null && mode == BackupImportMode.REPLACE) {
            _activeConversationId.value = convs.firstOrNull()?.id
        }
        _draftEnabledTools.value = repository.settings.value.defaultEnabledTools
        _draftEnabledConnectors.value = repository.settings.value.defaultEnabledConnectors
    }
}
