package app.rho.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.rho.BuildConfig
import app.rho.core.data.AgentMemorySnapshot
import app.rho.core.data.AgentCompactionService
import app.rho.core.data.AutoCompactionReason
import app.rho.core.data.CompactionMode
import app.rho.core.data.ConversationStorageItem
import app.rho.core.data.ModelTestResult
import app.rho.core.data.OrphanPruneResult
import app.rho.core.data.InjectedSystemPromptSection
import app.rho.core.data.RhoRepository
import app.rho.core.data.StagedBackup
import app.rho.core.data.StorageUsageSnapshot
import app.rho.core.model.AgentSettings
import app.rho.core.model.AgentTask
import app.rho.core.model.AgentTaskRunLog
import app.rho.core.model.AppSettings
import app.rho.core.model.Attachment
import app.rho.core.model.BackupImportMode
import app.rho.core.model.BackupImportSummary
import app.rho.core.model.BuiltInToolId
import app.rho.core.model.ChatMessage
import app.rho.core.model.ConnectorCacheStats
import app.rho.core.model.ConnectorConfig
import app.rho.core.model.ConnectorId
import app.rho.core.model.ConnectorPermission
import app.rho.core.model.ContentBlock
import app.rho.core.model.Conversation
import app.rho.core.model.CurlConfig
import app.rho.core.model.McpServerConfig
import app.rho.core.model.McpServerSecret
import app.rho.core.model.McpToolInfo
import app.rho.core.model.MessageRole
import app.rho.core.model.ModelCapabilities
import app.rho.core.model.ModelConfig
import app.rho.core.model.ModelPricing
import app.rho.core.model.ProviderConfig
import app.rho.core.model.QuickJsConfig
import app.rho.core.model.ReasoningEffort
import app.rho.core.model.RhoBackupData
import app.rho.core.model.ThemeMode
import app.rho.core.model.WebPreviewNetworkPolicy
import app.rho.core.model.UsageEvent
import app.rho.core.model.WebFetchResponse
import app.rho.core.model.WebProviderConfig
import app.rho.core.model.WebProviderPricing
import app.rho.core.model.WorkspaceConfig
import app.rho.core.model.WebSearchResponse
import app.rho.core.protocol.connectors.bili.BiliCredential
import app.rho.core.protocol.connectors.bili.BiliGeetestChallenge
import app.rho.core.protocol.connectors.bili.BiliGeetestResult
import app.rho.core.protocol.connectors.bili.BiliNavInfo
import app.rho.core.protocol.connectors.bili.BiliPasswordLoginOutcome
import app.rho.core.protocol.connectors.bili.BiliQrLoginSession
import app.rho.core.protocol.connectors.bili.BiliQrPollResult
import app.rho.core.protocol.connectors.bili.BiliRiskVerifySession
import app.rho.core.protocol.connectors.bili.BiliSendSmsOutcome
import app.rho.core.protocol.connectors.bili.BiliSmsLoginOutcome
import app.rho.core.protocol.llm.DiscoveredModel
import app.rho.core.protocol.workspace.WorkspaceFileInfo
import app.rho.core.protocol.workspace.WorkspaceUsageStats
import coil3.SingletonImageLoader
import app.rho.platform.AgentWorkScheduler
import app.rho.platform.AndroidAttachmentHelper
import app.rho.platform.AttachmentImportResult
import app.rho.ui.screens.chat.ComposerRestoreRequest
import app.rho.ui.screens.chat.DrawerConversationItem
import app.rho.ui.screens.chat.PinnedAgentDrawerState
import app.rho.ui.screens.chat.QueuedChatMessage
import app.rho.ui.screens.chat.mergeQueuedMessages
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class RhoViewModel(application: Application, private val repository: RhoRepository) : AndroidViewModel(application) {
    private val appContext = application.applicationContext

    val modelCacheReady = repository.modelRegistry.cacheReady
    val providers: StateFlow<List<ProviderConfig>> = repository.providers
    val webProviders: StateFlow<List<WebProviderConfig>> = repository.webProviders
    val connectorConfigs: StateFlow<Map<ConnectorId, ConnectorConfig>> = repository.connectorConfigs
    val connectorCacheStats: StateFlow<ConnectorCacheStats> = repository.connectorCacheStats
    private val _storageRevision = MutableStateFlow(0L)
    val storageRevision: StateFlow<Long> = _storageRevision.asStateFlow()
    private fun bumpStorageRevision() {
        _storageRevision.update { it + 1L }
    }
    val coolapkVerificationRequested = repository.coolapkVerificationRequested
    fun beginCoolapkVerification() = repository.beginCoolapkVerification()
    fun dismissCoolapkVerificationRequest() = repository.dismissCoolapkVerificationRequest()
    fun finishCoolapkVerification() = repository.finishCoolapkVerification()
    val devicePendingPrompt = repository.devicePendingPrompt
    fun resolveDevicePrompt(promptId: String, accepted: Boolean, alwaysAllow: Boolean = false) =
        repository.resolveDevicePrompt(promptId, accepted, alwaysAllow)

    fun setDeviceApprovalScopeAllowed(scope: String, allowed: Boolean) =
        repository.setDeviceApprovalScopeAllowed(scope, allowed)

    fun clearAutoApprovedDeviceScopes() = repository.clearAutoApprovedDeviceScopes()

    suspend fun loadDeviceReminders(): List<app.rho.core.protocol.connectors.device.ScheduledReminder> =
        withContext(Dispatchers.IO) { repository.listDeviceReminders() }

    suspend fun cancelDeviceReminder(id: String): Result<Boolean> =
        withContext(Dispatchers.IO) { repository.cancelDeviceReminder(id) }
    fun devicePermissionStatuses() = repository.devicePermissionStatuses()
    fun isDevicePermissionGranted(permission: app.rho.core.protocol.connectors.device.DeviceOsPermission) = repository.isDevicePermissionGranted(permission)
    fun openExactAlarmSettings() = repository.openExactAlarmSettings()
    fun openAppPermissionSettings() = repository.openAppPermissionSettings()
    val mcpServers: StateFlow<List<McpServerConfig>> = repository.mcpServers
    val conversations: StateFlow<List<Conversation>> = repository.conversations
    val settings: StateFlow<AppSettings> = repository.settings
    val usageEvents: StateFlow<List<UsageEvent>> = repository.usageEvents
    val agentSettings: StateFlow<AgentSettings> = repository.agentSettings
    val agentTasks: StateFlow<List<AgentTask>> = repository.agentTasks
    val agentTaskRunLogs: StateFlow<List<AgentTaskRunLog>> = repository.agentTaskRunLogs

    private val _isCompactingAgent = MutableStateFlow(false)
    val isCompactingAgent: StateFlow<Boolean> = _isCompactingAgent.asStateFlow()

    private val _runningAgentTaskIds = MutableStateFlow<Set<String>>(emptySet())
    val runningAgentTaskIds: StateFlow<Set<String>> = _runningAgentTaskIds.asStateFlow()

    private val _isRunningCheckIn = MutableStateFlow(false)
    val isRunningCheckIn: StateFlow<Boolean> = _isRunningCheckIn.asStateFlow()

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

    private val _activeConversationId = MutableStateFlow<String?>(repository.conversations.value.firstOrNull()?.id)
    val activeConversationId: StateFlow<String?> = _activeConversationId.asStateFlow()

    val conversationCount: StateFlow<Int> = repository.conversations
        .map { it.size }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, repository.conversations.value.size)

    val rhoAgentConversation: StateFlow<Conversation?> = repository.conversations
        .map { list -> list.firstOrNull { it.isRhoAgent } }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, repository.conversations.value.firstOrNull { it.isRhoAgent })

    val activeConversation: StateFlow<Conversation?> = combine(
        repository.conversations,
        _activeConversationId,
    ) { list, id ->
        if (id == null) null else list.firstOrNull { it.id == id }
    }.distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, repository.conversations.value.firstOrNull())

    val firstRunAgentConversation: StateFlow<Conversation?> = combine(
        activeConversation,
        repository.agentSettings.map { it.setupCompleted }.distinctUntilChanged(),
    ) { conv, setupCompleted ->
        if (!setupCompleted && conv != null && conv.isRhoAgent && conv.nodes.isEmpty()) conv else null
    }.distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _biliAutoRefreshEnabled = MutableStateFlow(false)
    val biliAutoRefreshEnabled: StateFlow<Boolean> = _biliAutoRefreshEnabled.asStateFlow()

    /** Kept only in memory while on the blank draft screen so repeated "New chat" taps never add empty items. */
    private val _draftReasoningEffort = MutableStateFlow(ReasoningEffort.AUTO)
    val draftReasoningEffort: StateFlow<ReasoningEffort> = _draftReasoningEffort.asStateFlow()

    /** Inherited from [AppSettings.defaultEnabledTools] for new conversations. */
    private val _draftEnabledTools = MutableStateFlow(repository.settings.value.defaultEnabledTools)
    val draftEnabledTools: StateFlow<Set<BuiltInToolId>> = _draftEnabledTools.asStateFlow()

    /** Inherited from [AppSettings.defaultEnabledConnectors] for new conversations. */
    private val _draftEnabledConnectors = MutableStateFlow(repository.settings.value.defaultEnabledConnectors)
    val draftEnabledConnectors: StateFlow<Set<ConnectorId>> = _draftEnabledConnectors.asStateFlow()

    val activeEnabledConnectors: StateFlow<Set<ConnectorId>> = combine(
        activeConversation.map { it?.enabledConnectors }.distinctUntilChanged(),
        _draftEnabledConnectors,
    ) { convConnectors, draftConnectors ->
        convConnectors ?: draftConnectors
    }.distinctUntilChanged()
        .stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            activeConversation.value?.enabledConnectors ?: _draftEnabledConnectors.value,
        )

    private val _registryRefreshing = MutableStateFlow(false)
    val registryRefreshing: StateFlow<Boolean> = _registryRefreshing.asStateFlow()

    private val _updateChecking = MutableStateFlow(false)
    val updateChecking: StateFlow<Boolean> = _updateChecking.asStateFlow()

    private var activeUpdateCheckSilent: Boolean = true

    private val _updateCheckError = MutableStateFlow<String?>(null)
    val updateCheckError: StateFlow<String?> = _updateCheckError.asStateFlow()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    private val _scrollToUserMessageId = MutableStateFlow<String?>(null)
    val scrollToUserMessageId: StateFlow<String?> = _scrollToUserMessageId.asStateFlow()

    private val _scrollToItemKey = MutableStateFlow<String?>(null)
    val scrollToItemKey: StateFlow<String?> = _scrollToItemKey.asStateFlow()

    /** Set when entering an existing conversation from cold start or the drawer so it snaps to the last user turn at top. */
    private val _pendingJumpToLastUserTurn = MutableStateFlow(_activeConversationId.value != null)
    val pendingJumpToLastUserTurn: StateFlow<Boolean> = _pendingJumpToLastUserTurn.asStateFlow()

    /** One-shot quoted text returned from [RhoScreen.CodeViewer] back to [RhoScreen.Chat]. */
    private val _pendingQuotedText = MutableStateFlow<String?>(null)
    val pendingQuotedText: StateFlow<String?> = _pendingQuotedText.asStateFlow()

    /** Hides the empty-chat logo/hint after the user taps the input box; resets only on New Conversation. */
    private val _emptyStateDismissed = MutableStateFlow(false)
    val emptyStateDismissed: StateFlow<Boolean> = _emptyStateDismissed.asStateFlow()

    /** In-memory queued follow-up messages keyed by conversation ID while that conversation is streaming. */
    private val _queuedMessagesByConv = MutableStateFlow<Map<String, List<QueuedChatMessage>>>(emptyMap())
    val activeQueuedMessages: StateFlow<List<QueuedChatMessage>> = combine(
        _queuedMessagesByConv,
        _activeConversationId,
    ) { map, convId ->
        if (convId == null) emptyList() else map[convId].orEmpty()
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Pending composer restore payloads (from queue removal, manual stop, or stream error) keyed by conversation ID. */
    private val _pendingComposerRestores = MutableStateFlow<Map<String, ComposerRestoreRequest>>(emptyMap())
    val activeComposerRestore: StateFlow<ComposerRestoreRequest?> = combine(
        _pendingComposerRestores,
        _activeConversationId,
    ) { map, convId ->
        if (convId == null) null else map[convId]
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** In-memory scroll positions preserved across screen navigation (e.g. HTML preview -> back). */
    private val savedScrollPositions = mutableMapOf<String, Pair<Int, Int>>()

    /** Guards against duplicate sends while draft attachments are promoted on Dispatchers.IO. */
    private val pendingAttachmentSendConvIds = mutableSetOf<String>()
    private var pendingNewConversationAttachmentSend = false

    private val attachmentHelper = AndroidAttachmentHelper(appContext, repository)

    private val streamController = ChatStreamController(
        repository = repository,
        scope = viewModelScope,
        encodeAttachmentToDataUrl = attachmentHelper::encodeImageToDataUrl,
        resolveAttachmentText = attachmentHelper::resolveTextContent,
        hasQueuedMessages = { convId -> !_queuedMessagesByConv.value[convId].isNullOrEmpty() },
        onStatusBanner = { _statusBanner.value = it },
        onActiveStreamCountChanged = { count ->
            RhoStreamService.syncActiveStreams(appContext, count)
        },
        onStreamFinished = ::handleStreamFinished,
    )
    val streamingMessageIds: StateFlow<Map<String, String>> = streamController.streamingMessageIds
    val streamingMessageId: StateFlow<String?> = combine(
        streamController.streamingMessageIds,
        _activeConversationId,
    ) { map, convId ->
        if (convId == null) null else map[convId]
    }.distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /**
     * Lightweight, distinct-filtered drawer summary stream so background conversation streaming
     * tokens never trigger foreground ChatScreen recompositions unless titles, order, or streaming
     * badges actually change.
     */
    val drawerConversations: StateFlow<List<DrawerConversationItem>> = combine(
        repository.conversations,
        streamController.streamingMessageIds,
    ) { list, streaming ->
        list.filterNot { it.isRhoAgent }.map { conv ->
            DrawerConversationItem(
                id = conv.id,
                title = conv.title,
                isStreaming = streaming.containsKey(conv.id),
                updatedAt = conv.updatedAt,
            )
        }
    }.distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val pinnedAgentState: StateFlow<PinnedAgentDrawerState> = combine(
        streamController.streamingMessageIds,
        repository.agentTasks,
        repository.agentSettings,
    ) { streaming, tasks, cfg ->
        PinnedAgentDrawerState(
            isStreaming = streaming.containsKey(Conversation.RHO_AGENT_ID),
            activeTaskCount = tasks.count { it.enabled },
            unreadProactiveCount = cfg.unreadProactiveCount,
        )
    }.distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, PinnedAgentDrawerState())

    init {
        syncRhoAgentForegroundFlag()
        viewModelScope.launch(Dispatchers.IO) {
            val canAutoRefresh = repository.getBiliCredential()?.canAutoRefresh == true
            _biliAutoRefreshEnabled.value = canAutoRefresh
            if (canAutoRefresh) {
                repository.refreshBiliCookieIfNeeded(force = false)
                _biliAutoRefreshEnabled.value = repository.getBiliCredential()?.canAutoRefresh == true
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            repository.modelRegistry.ensureCacheLoaded()
            if (repository.shouldAutoRefreshModelRegistry()) {
                repository.refreshModelRegistry()
            }
        }
        viewModelScope.launch {
            if (repository.shouldAutoCheckAppUpdate()) {
                checkAppUpdate(silent = true)
            }
        }
    }

    override fun onCleared() {
        streamController.stopAllStreams()
        RhoStreamService.syncActiveStreams(appContext, 0)
        super.onCleared()
    }

    fun currentScreen(): RhoScreen = _screenStack.value.lastOrNull() ?: RhoScreen.Chat

    fun navigateTo(screen: RhoScreen) {
        val current = _screenStack.value
        if (current.lastOrNull() == screen) return
        val existingIdx = current.indexOfLast { it == screen }
        _screenStack.value = if (existingIdx >= 0) {
            // Pop back to existing instance so cross-linked settings never create circular stacks.
            current.take(existingIdx + 1)
        } else {
            current + screen
        }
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
        val isAgent = _activeConversationId.value == Conversation.RHO_AGENT_ID
        repository.isRhoAgentActiveInForeground = onChat && isAgent
        if (onChat && isAgent) {
            repository.clearUnreadProactiveCount()
        }
    }

    fun onForegroundResumed() {
        syncRhoAgentForegroundFlag()
        if (_screenStack.value.lastOrNull() == RhoScreen.Chat) {
            _activeConversationId.value?.let { convId ->
                ReplyNotificationHelper.cancelForConversation(appContext, convId)
            }
        }
    }

    fun finishOnboarding() {
        repository.updateSettings { it.copy(onboardingCompleted = true) }
        _screenStack.value = listOf(RhoScreen.Chat)
    }

    fun setThemeMode(mode: ThemeMode) {
        repository.updateSettings { it.copy(themeMode = mode) }
    }

    fun setWidgetVisualizationEnabled(enabled: Boolean) {
        repository.updateSettings { it.copy(widgetVisualizationEnabled = enabled) }
    }

    fun setWebPreviewNetworkPolicy(policy: WebPreviewNetworkPolicy) {
        repository.updateSettings { it.copy(webPreviewNetworkPolicy = policy) }
    }

    fun setSystemPrompt(prompt: String) {
        repository.updateSettings { it.copy(systemPrompt = prompt) }
    }

    fun systemPromptPreviewSections(): List<InjectedSystemPromptSection> {
        val current = repository.settings.value
        return repository.buildInjectedSystemPromptSections(
            enabledTools = current.defaultEnabledTools,
            enabledConnectors = current.defaultEnabledConnectors,
            includeToolsPrompts = true,
        )
    }

    suspend fun agentPromptPreviewSections(): List<InjectedSystemPromptSection> = withContext(Dispatchers.IO) {
        val conv = repository.ensureRhoAgentConversation()
        repository.buildInjectedSystemPromptSections(
            enabledTools = conv.enabledTools + BuiltInToolId.WORKSPACE,
            enabledConnectors = conv.enabledConnectors,
            includeToolsPrompts = true,
            isRhoAgent = true,
        )
    }

    fun quoteTextFromViewer(text: String) {
        val cleaned = text.trim { it.isWhitespace() || it == '\u00A0' || it == '\u3000' }
        if (cleaned.isNotEmpty()) {
            _pendingQuotedText.value = cleaned
        }
        navigateBack()
    }

    fun acknowledgePendingQuotedText() {
        _pendingQuotedText.value = null
    }

    fun showStatusBanner(message: String) {
        _statusBanner.value = message
    }

    fun clearStatusBanner() {
        _statusBanner.value = null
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

    fun locateAudioTrack(track: app.rho.ui.audio.AudioTrackSource) {
        navigateToChat()
        val targetConvId = track.conversationId
        val targetItemKey = track.itemKey
        if (targetConvId != null && targetConvId != _activeConversationId.value) {
            if (conversations.value.none { it.id == targetConvId }) return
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
        repository.findModel(conv?.selectedProviderId, conv?.selectedModelId)?.let { return it }

        val s = settings.value
        repository.findModel(s.lastProviderId, s.lastModelId)?.let { return it }

        val fallbackProvider = providers.value.firstOrNull { it.enabled && it.models.isNotEmpty() } ?: return null
        return fallbackProvider to fallbackProvider.models.first()
    }

    fun selectModel(provider: ProviderConfig, model: ModelConfig) {
        repository.updateSettings {
            it.copy(lastProviderId = provider.id, lastModelId = model.id)
        }
        val conv = activeConversation.value
        if (conv != null) {
            repository.upsertConversation(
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
            repository.upsertConversation(conv.copy(reasoningEffort = effort))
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
            repository.upsertConversation(conv.copy(enabledTools = next))
            return
        }
        val current = conv?.enabledTools ?: _draftEnabledTools.value
        val next = if (toolId in current) current - toolId else current + toolId
        repository.updateSettings { it.copy(defaultEnabledTools = next) }
        if (conv != null) {
            repository.upsertConversation(conv.copy(enabledTools = next))
        } else {
            _draftEnabledTools.value = next
        }
    }

    fun toggleConnector(connectorId: ConnectorId) {
        val conv = activeConversation.value
        val current = conv?.enabledConnectors ?: _draftEnabledConnectors.value
        setConnectorEnabled(connectorId, connectorId !in current)
    }

    fun setConnectorEnabled(connectorId: ConnectorId, enabled: Boolean) {
        val conv = activeConversation.value
        if (conv?.isRhoAgent == true) {
            val next = if (enabled) conv.enabledConnectors + connectorId else conv.enabledConnectors - connectorId
            if (next != conv.enabledConnectors) {
                repository.upsertConversation(conv.copy(enabledConnectors = next))
            }
            return
        }
        val current = conv?.enabledConnectors ?: _draftEnabledConnectors.value
        val next = if (enabled) current + connectorId else current - connectorId
        repository.updateSettings { settings ->
            val nextDefault = if (enabled) {
                settings.defaultEnabledConnectors + connectorId
            } else {
                settings.defaultEnabledConnectors - connectorId
            }
            settings.copy(defaultEnabledConnectors = nextDefault)
        }
        if (conv != null) {
            if (next != conv.enabledConnectors) {
                repository.upsertConversation(conv.copy(enabledConnectors = next))
            }
        } else {
            _draftEnabledConnectors.value = next
        }
    }

    fun permissionsForConnector(connectorId: ConnectorId): List<ConnectorPermission> =
        repository.permissionsForConnector(connectorId)

    fun connectorHowItWorksText(connectorId: ConnectorId): String =
        repository.connectorHowItWorksText(connectorId)

    fun toggleConnectorPermission(connectorId: ConnectorId, permissionId: String) {
        repository.toggleConnectorPermission(connectorId, permissionId)
    }

    fun setConnectorPermissions(connectorId: ConnectorId, permissionIds: Collection<String>, enabled: Boolean) {
        repository.setConnectorPermissions(connectorId, permissionIds, enabled)
    }

    fun biliAutoRefreshEnabled(): Boolean =
        repository.getBiliCredential()?.canAutoRefresh == true

    suspend fun generateBiliQrLogin(): Result<BiliQrLoginSession> =
        repository.generateBiliQrLogin()

    suspend fun pollBiliQrLogin(qrcodeKey: String): BiliQrPollResult =
        repository.pollBiliQrLogin(qrcodeKey)

    suspend fun loginBiliByPassword(
        username: String,
        password: String,
        captcha: BiliGeetestResult? = null,
    ): BiliPasswordLoginOutcome =
        repository.loginBiliByPassword(username, password, captcha)

    suspend fun sendBiliSmsCode(
        cid: Int,
        tel: String,
        captcha: BiliGeetestResult? = null,
    ): BiliSendSmsOutcome =
        repository.sendBiliSmsCode(cid, tel, captcha)

    suspend fun loginBiliBySms(
        cid: Int,
        tel: String,
        smsCode: String,
        captchaKey: String,
    ): BiliSmsLoginOutcome =
        repository.loginBiliBySms(cid, tel, smsCode, captchaKey)

    suspend fun preCaptureBiliGeetest(): Result<BiliGeetestChallenge> =
        repository.preCaptureBiliGeetest()

    suspend fun sendBiliRiskSmsCode(
        session: BiliRiskVerifySession,
        captcha: BiliGeetestResult,
    ): Result<String> =
        repository.sendBiliRiskSmsCode(session, captcha)

    suspend fun verifyBiliRiskSmsAndLogin(
        session: BiliRiskVerifySession,
        smsCode: String,
        captchaKey: String,
    ): Result<BiliCredential> =
        repository.verifyBiliRiskSmsAndLogin(session, smsCode, captchaKey)

    private suspend fun <T> saveConnectorLogin(
        connectorId: ConnectorId,
        action: suspend () -> Result<T>,
    ): Result<T> {
        val wasLoggedIn = connectorConfigs.value[connectorId]?.isLoggedIn == true
        return action().onSuccess {
            if (!wasLoggedIn) {
                setConnectorEnabled(connectorId, true)
            }
        }
    }

    suspend fun saveBiliCredential(credential: BiliCredential): Result<BiliNavInfo> =
        saveConnectorLogin(ConnectorId.BILIBILI) { repository.saveBiliCredential(credential) }
            .onSuccess { _biliAutoRefreshEnabled.value = credential.canAutoRefresh }

    suspend fun saveDoubanCookie(cookie: String): Result<String> =
        saveConnectorLogin(ConnectorId.DOUBAN) { repository.saveDoubanCookie(cookie) }

    suspend fun saveHupuCookie(cookie: String): Result<String> =
        saveConnectorLogin(ConnectorId.HUPU) { repository.saveHupuCookie(cookie) }

    suspend fun saveWeiboCookie(cookie: String): Result<String> =
        saveConnectorLogin(ConnectorId.WEIBO) { repository.saveWeiboCookie(cookie) }

    suspend fun saveZhihuCookie(cookie: String): Result<String> =
        saveConnectorLogin(ConnectorId.ZHIHU) { repository.saveZhihuCookie(cookie) }

    suspend fun saveTiebaCookie(cookie: String): Result<String> =
        saveConnectorLogin(ConnectorId.TIEBA) { repository.saveTiebaCookie(cookie) }

    suspend fun saveCoolapkCookie(cookie: String): Result<String> =
        saveConnectorLogin(ConnectorId.COOLAPK) { repository.saveCoolapkCookie(cookie) }

    suspend fun prepareCoolapkVerification(): Result<app.rho.core.protocol.connectors.coolapk.CoolapkAccessChallenge?> = repository.prepareCoolapkVerification()
    suspend fun completeCoolapkVerification(challenge: app.rho.core.protocol.connectors.coolapk.CoolapkAccessChallenge, validate: String): Result<Unit> =
        repository.completeCoolapkVerification(challenge, validate)

    suspend fun loadMcpSecret(serverId: String): McpServerSecret? =
        withContext(Dispatchers.IO) { repository.mcpSecretFor(serverId) }

    fun saveMcpServer(config: McpServerConfig, secret: McpServerSecret?) {
        repository.saveMcpServer(config, secret)
    }

    fun deleteMcpServer(serverId: String) {
        repository.deleteMcpServer(serverId)
    }

    fun toggleMcpServer(serverId: String, enabled: Boolean) {
        repository.toggleMcpServer(serverId, enabled)
    }

    fun toggleMcpTool(serverId: String, toolName: String, enabled: Boolean) {
        repository.toggleMcpTool(serverId, toolName, enabled)
    }

    suspend fun testMcpServer(server: McpServerConfig, secret: McpServerSecret?): Result<List<McpToolInfo>> =
        repository.testMcpServer(server, secret)

    fun logoutConnector(connectorId: ConnectorId) {
        repository.logoutConnector(connectorId)
        if (connectorId == ConnectorId.BILIBILI) {
            _biliAutoRefreshEnabled.value = false
        }
    }

    fun setConnectorCacheEnabled(enabled: Boolean) {
        repository.setConnectorCacheEnabled(enabled)
    }

    suspend fun refreshConnectorCacheStats() {
        repository.refreshConnectorCacheStats()
    }

    suspend fun clearConnectorCache() {
        repository.clearConnectorCache()
    }

    fun updateQuickJsConfig(config: QuickJsConfig) {
        repository.updateSettings { it.copy(quickJsConfig = config.normalized()) }
    }

    fun updateCurlConfig(config: CurlConfig) {
        repository.updateSettings { it.copy(curlConfig = config.normalized()) }
    }

    fun updateWorkspaceConfig(config: WorkspaceConfig) {
        repository.updateSettings { it.copy(workspaceConfig = config.normalized()) }
    }

    fun activeWebProvider(): WebProviderConfig? = repository.activeWebProvider()

    fun selectWebProvider(providerId: String?) {
        repository.setActiveWebProvider(providerId)
    }

    fun saveWebProvider(config: WebProviderConfig, setActive: Boolean? = null) {
        repository.upsertWebProvider(config, activate = setActive)
    }

    fun deleteWebProvider(id: String) {
        repository.deleteWebProvider(id)
    }

    suspend fun testWebSearch(config: WebProviderConfig): Result<WebSearchResponse> =
        repository.testWebSearch(config)

    suspend fun testWebFetch(config: WebProviderConfig): Result<WebFetchResponse> =
        repository.testWebFetch(config)

    fun effectiveSupportsTools(provider: ProviderConfig, model: ModelConfig): Boolean =
        repository.effectiveSupportsTools(provider, model)

    fun startNewConversation() {
        // Keep any existing background conversation streams running untouched.
        _activeConversationId.value = null
        _draftReasoningEffort.value = ReasoningEffort.AUTO
        _draftEnabledTools.value = settings.value.defaultEnabledTools
        _draftEnabledConnectors.value = settings.value.defaultEnabledConnectors
        _pendingJumpToLastUserTurn.value = false
        _emptyStateDismissed.value = false
        syncRhoAgentForegroundFlag()
    }

    fun openRhoAgent() {
        repository.ensureRhoAgentConversation()
        savedScrollPositions.remove(Conversation.RHO_AGENT_ID)
        _activeConversationId.value = Conversation.RHO_AGENT_ID
        _pendingJumpToLastUserTurn.value = true
        repository.clearUnreadProactiveCount()
        ReplyNotificationHelper.cancelForConversation(appContext, Conversation.RHO_AGENT_ID)
        syncRhoAgentForegroundFlag()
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
        syncRhoAgentForegroundFlag()
    }

    fun findConversation(conversationId: String): Conversation? =
        repository.conversations.value.firstOrNull { it.id == conversationId }

    fun streamingMessageIdFor(conversationId: String): String? =
        streamController.streamingMessageIds.value[conversationId]

    fun openConversationFromNotification(conversationId: String) {
        navigateToChat()
        ReplyNotificationHelper.cancelForConversation(appContext, conversationId)
        if (conversationId == Conversation.RHO_AGENT_ID) {
            openRhoAgent()
            return
        }
        if (conversationId != _activeConversationId.value &&
            conversations.value.any { it.id == conversationId }
        ) {
            savedScrollPositions.remove(conversationId)
            _activeConversationId.value = conversationId
            _pendingJumpToLastUserTurn.value = true
            syncRhoAgentForegroundFlag()
        }
    }

    fun renameConversation(conversationId: String, newTitle: String) {
        if (conversationId == Conversation.RHO_AGENT_ID) return
        val target = conversations.value.firstOrNull { it.id == conversationId } ?: return
        val cleaned = newTitle.trim()
        if (cleaned.isEmpty()) return
        repository.upsertConversation(target.copy(title = cleaned, isTitleCustom = true))
    }

    fun deleteConversation(conversationId: String) {
        if (conversationId == Conversation.RHO_AGENT_ID) return
        streamController.stopStreaming(conversationId)
        _queuedMessagesByConv.update { it - conversationId }
        _pendingComposerRestores.update { it - conversationId }
        if (_activeConversationId.value == conversationId) {
            _activeConversationId.value = null
        }
        repository.deleteConversation(conversationId)
        bumpStorageRevision()
        if (_activeConversationId.value == null) {
            _activeConversationId.value = repository.conversations.value.firstOrNull { !it.isRhoAgent }?.id
        }
        syncRhoAgentForegroundFlag()
    }

    fun shouldSuggestAgentCompaction(conv: Conversation?, selectedModel: ModelConfig?): Boolean {
        val contextWindow = selectedModel?.capabilities?.contextWindow
            ?: selectedModel?.id?.let { lookupCapabilities(it)?.contextWindow }
        return AgentCompactionService.shouldSuggestCompaction(
            conversation = conv,
            contextWindow = contextWindow,
            settings = repository.agentSettings.value,
        )
    }

    fun compactRhoAgent(mode: CompactionMode = CompactionMode.FULL_MEMORY) {
        if (_isCompactingAgent.value) return
        if (streamController.isConversationStreaming(Conversation.RHO_AGENT_ID)) {
            _statusBanner.value = "请等待当前回复完成后再整理"
            return
        }
        viewModelScope.launch {
            _isCompactingAgent.value = true
            try {
                val pair = selectedProviderAndModel()
                val res = withContext(Dispatchers.IO) {
                    repository.compactRhoAgentConversation(
                        providerOverride = pair?.first,
                        modelOverride = pair?.second,
                        mode = mode,
                    )
                }
                _statusBanner.value = res.fold(
                    onSuccess = { outcome ->
                        if (mode == CompactionMode.CONTEXT_ONLY) {
                            "已折叠 ${outcome.checkpoint.compactedTurnCount} 轮对话上下文（未修改长期记忆）"
                        } else {
                            val parts = buildList {
                                add("已归档 ${outcome.checkpoint.compactedTurnCount} 轮对话并开启新上下文")
                                if (outcome.userProfileUpdated) add("已更新 USER.md")
                                if (outcome.longTermMemoryUpdated) add("已更新 MEMORY.md")
                            }
                            parts.joinToString(" · ")
                        }
                    },
                    onFailure = {
                        val prefix = if (mode == CompactionMode.CONTEXT_ONLY) "折叠上下文失败" else "整理记忆失败"
                        "$prefix：${it.message ?: "请稍后重试"}"
                    },
                )
            } finally {
                _isCompactingAgent.value = false
            }
        }
    }

    fun foldRhoAgentContextOnly() {
        compactRhoAgent(CompactionMode.CONTEXT_ONLY)
    }

    fun continueProactiveMessage() {
        if (_activeConversationId.value != Conversation.RHO_AGENT_ID) return
        sendMessage(
            blocks = listOf(ContentBlock.TextBlock(text = "请基于上面的进度继续完成未完成的任务")),
            attachments = emptyList(),
        )
    }

    suspend fun loadAgentMemorySnapshot(): AgentMemorySnapshot = withContext(Dispatchers.IO) {
        repository.agentMemoryStore.readSnapshot()
    }

    suspend fun saveAgentCoreMemory(userProfile: String, longTermMemory: String) = withContext(Dispatchers.IO) {
        repository.agentMemoryStore.writeUserProfile(userProfile)
        repository.agentMemoryStore.writeLongTermMemory(longTermMemory)
    }

    suspend fun readAgentDailyLog(fileName: String): String = withContext(Dispatchers.IO) {
        repository.agentMemoryStore.readDailyLog(fileName)
    }

    suspend fun deleteAgentDailyLog(fileName: String): Boolean = withContext(Dispatchers.IO) {
        repository.agentMemoryStore.deleteDailyLog(fileName)
    }

    fun updateAgentSettings(transform: (AgentSettings) -> AgentSettings) {
        repository.updateAgentSettings(transform)
    }

    fun completeRhoAgentSetup(result: app.rho.ui.screens.agent.RhoAgentSetupResult) {
        val conv = repository.ensureRhoAgentConversation()
        repository.upsertConversation(
            conv.copy(
                selectedProviderId = result.providerId,
                selectedModelId = result.modelId,
                reasoningEffort = result.reasoningEffort,
                enabledTools = result.enabledTools + BuiltInToolId.WORKSPACE,
                enabledConnectors = result.enabledConnectors,
                updatedAt = System.currentTimeMillis(),
            ),
            persist = true,
        )
        repository.updateAgentSettings {
            it.copy(
                setupCompleted = true,
                checkInEnabled = result.checkInEnabled,
            )
        }
    }

    fun markRhoAgentSetupSkipped() {
        repository.updateAgentSettings { it.copy(setupCompleted = true) }
    }

    fun updateRhoAgentConversation(transform: (Conversation) -> Conversation) {
        val conv = repository.ensureRhoAgentConversation()
        val next = transform(conv).let {
            it.copy(
                id = Conversation.RHO_AGENT_ID,
                title = Conversation.RHO_AGENT_TITLE,
                isTitleCustom = true,
                enabledTools = it.enabledTools + BuiltInToolId.WORKSPACE,
                updatedAt = System.currentTimeMillis(),
            )
        }
        repository.upsertConversation(next, persist = true)
    }

    fun saveAgentSecret(name: String, secretValue: String?, allowedHosts: List<String>): Result<app.rho.core.model.AgentSecretMeta> =
        repository.saveAgentSecret(name, secretValue, allowedHosts)

    fun deleteAgentSecret(name: String) {
        repository.deleteAgentSecret(name)
    }

    fun saveAgentTask(task: AgentTask) {
        repository.upsertAgentTask(task)
    }

    fun toggleAgentTaskEnabled(taskId: String, enabled: Boolean) {
        val existing = repository.agentTasks.value.firstOrNull { it.id == taskId } ?: return
        val now = System.currentTimeMillis()
        val nextRun = if (enabled) {
            app.rho.core.model.AgentScheduleCalculator.computeInitialNextRunMs(existing.schedule, now)
        } else {
            null
        }
        repository.upsertAgentTask(
            existing.copy(
                enabled = enabled,
                pausedReason = if (enabled) null else "已手动暂停",
                consecutiveFailures = if (enabled) 0 else existing.consecutiveFailures,
                nextRunAtMs = nextRun,
                updatedAt = now,
            )
        )
    }

    fun deleteAgentTask(taskId: String) {
        repository.deleteAgentTask(taskId)
    }

    fun runAgentTaskNow(taskId: String) {
        if (taskId in _runningAgentTaskIds.value) return
        viewModelScope.launch {
            _runningAgentTaskIds.update { it + taskId }
            try {
                val outcome = withContext(Dispatchers.IO) {
                    repository.agentTaskExecutor.executeTask(taskId, manualTrigger = true)
                }
                _statusBanner.value = outcome.summary
            } finally {
                _runningAgentTaskIds.update { it - taskId }
            }
        }
    }

    fun runAgentCheckInNow() {
        if (_isRunningCheckIn.value) return
        viewModelScope.launch {
            _isRunningCheckIn.value = true
            try {
                val outcome = withContext(Dispatchers.IO) {
                    repository.agentTaskExecutor.executeCheckIn(manualTrigger = true)
                }
                _statusBanner.value = outcome.summary
            } finally {
                _isRunningCheckIn.value = false
            }
        }
    }

    fun isIgnoringBatteryOptimizations(): Boolean =
        AgentWorkScheduler.isIgnoringBatteryOptimizations(appContext)

    fun openBatteryOptimizationSettings() =
        AgentWorkScheduler.openBatteryOptimizationSettings(appContext)

    fun canScheduleExactAlarms(): Boolean =
        AgentWorkScheduler.canScheduleExactAlarms(appContext)

    fun saveProvider(provider: ProviderConfig) {
        repository.upsertProvider(provider)
        if (settings.value.lastProviderId == null && provider.models.isNotEmpty()) {
            repository.updateSettings {
                it.copy(lastProviderId = provider.id, lastModelId = provider.models.first().id)
            }
        }
    }

    fun deleteProvider(providerId: String) {
        repository.deleteProvider(providerId)
    }

    fun lookupCapabilities(
        modelId: String,
        providerBaseUrl: String? = null,
        providerName: String? = null,
    ): ModelCapabilities? = repository.lookupCapabilities(modelId, providerBaseUrl, providerName)

    suspend fun fetchModels(provider: ProviderConfig): Result<List<DiscoveredModel>> =
        repository.fetchModels(provider)

    suspend fun testModel(provider: ProviderConfig, modelId: String): Result<ModelTestResult> {
        val cleanedId = modelId.trim()
        if (cleanedId.isEmpty()) {
            return Result.failure(IllegalArgumentException("请先指定要测试的模型 ID"))
        }
        val model = provider.models.firstOrNull { it.id == cleanedId }
            ?: ModelConfig(
                id = cleanedId,
                capabilities = lookupCapabilities(cleanedId, provider.baseUrl, provider.name) ?: ModelCapabilities(),
            )
        return repository.testModel(provider, model)
    }

    fun refreshModelRegistry() {
        if (_registryRefreshing.value) return
        viewModelScope.launch {
            _registryRefreshing.value = true
            try {
                val res = repository.refreshModelRegistry()
                _statusBanner.value = res.fold(
                    onSuccess = { "已更新模型能力库（$it 条记录）" },
                    onFailure = { "更新失败：${it.message}" },
                )
            } finally {
                _registryRefreshing.value = false
            }
        }
    }

    fun checkAppUpdate(silent: Boolean = false) {
        if (_updateChecking.value) {
            if (!silent) {
                activeUpdateCheckSilent = false
                _updateCheckError.value = null
            }
            return
        }
        activeUpdateCheckSilent = silent
        viewModelScope.launch {
            _updateChecking.value = true
            if (!silent) {
                _updateCheckError.value = null
            }
            try {
                val res = repository.checkAppUpdate(BuildConfig.VERSION_NAME)
                if (!activeUpdateCheckSilent) {
                    res.fold(
                        onSuccess = { check ->
                            _statusBanner.value = if (check.hasUpdate) {
                                "发现新版本 v${check.latestRelease.versionName}"
                            } else {
                                "当前已是最新版本（v${BuildConfig.VERSION_NAME}）"
                            }
                        },
                        onFailure = { err ->
                            _updateCheckError.value = err.message ?: "检查更新失败，请稍后重试"
                        },
                    )
                }
            } finally {
                _updateChecking.value = false
            }
        }
    }

    fun markUpdatePromptShown(version: String) = repository.markUpdatePromptShown(version)

    fun setAutoCheckUpdatesEnabled(enabled: Boolean) {
        repository.setAutoCheckUpdatesEnabled(enabled)
    }

    fun clearUpdateCheckError() {
        _updateCheckError.value = null
    }

    fun sendMessage(blocks: List<ContentBlock>, attachments: List<Attachment>) {
        if (blocks.isEmpty() && attachments.isEmpty()) return
        ReplyNotificationHelper.onRequestNotificationPermission?.invoke()

        val existing = activeConversation.value
        if (existing != null && streamController.isConversationStreaming(existing.id)) {
            val queuedItem = QueuedChatMessage(blocks = blocks, attachments = attachments)
            _queuedMessagesByConv.update { current ->
                val list = current[existing.id].orEmpty() + queuedItem
                current + (existing.id to list)
            }
            // Guard against a narrow race where the stream finished right before enqueuing.
            if (!streamController.isConversationStreaming(existing.id)) {
                handleStreamFinished(existing.id, StreamFinishReason.COMPLETED)
            }
            return
        }

        val pair = selectedProviderAndModel()
        if (pair == null) {
            _statusBanner.value = "请先配置提供商和模型"
            return
        }
        val (provider, model) = pair

        val baseConv = (existing ?: Conversation(
            reasoningEffort = _draftReasoningEffort.value,
            enabledTools = _draftEnabledTools.value,
            enabledConnectors = _draftEnabledConnectors.value,
        )).copy(
            selectedProviderId = provider.id,
            selectedModelId = model.id,
        )
        val contextWindow = model.capabilities.contextWindow ?: lookupCapabilities(model.id)?.contextWindow
        val autoReason = if (baseConv.isRhoAgent && !_isCompactingAgent.value) {
            AgentCompactionService.resolveAutoCompactBeforeSend(
                conversation = baseConv,
                contextWindow = contextWindow,
                settings = repository.agentSettings.value,
            )
        } else {
            null
        }
        if (autoReason != null) {
            viewModelScope.launch {
                _isCompactingAgent.value = true
                _statusBanner.value = when (autoReason) {
                    AutoCompactionReason.IDLE_GAP -> "距上次对话已闲置，正在自动折叠上下文并继续发送…"
                    AutoCompactionReason.TOKEN_LIMIT -> "上下文接近上限，正在自动折叠上下文并继续发送…"
                }
                try {
                    withContext(Dispatchers.IO) {
                        repository.compactRhoAgentConversation(
                            providerOverride = provider,
                            modelOverride = model,
                            mode = CompactionMode.CONTEXT_ONLY,
                        )
                    }
                } finally {
                    _isCompactingAgent.value = false
                }
                val refreshed = repository.ensureRhoAgentConversation().copy(
                    selectedProviderId = provider.id,
                    selectedModelId = model.id,
                )
                sendPreparedMessage(refreshed, blocks, attachments, provider, model, isNewConversation = false)
            }
            return
        }
        sendPreparedMessage(baseConv, blocks, attachments, provider, model, isNewConversation = existing == null)
    }

    fun removeQueuedMessage(queuedId: String) {
        val convId = _activeConversationId.value ?: return
        var removed: QueuedChatMessage? = null
        _queuedMessagesByConv.update { current ->
            val list = current[convId].orEmpty()
            val idx = list.indexOfFirst { it.id == queuedId }
            if (idx < 0) return@update current
            removed = list[idx]
            val next = list.toMutableList().apply { removeAt(idx) }
            if (next.isEmpty()) current - convId else current + (convId to next)
        }
        val target = removed ?: return
        requestComposerRestore(
            conversationId = convId,
            blocks = target.blocks,
            attachments = target.attachments,
            focusInput = true,
        )
    }

    fun sendQueuedMessagesNow() {
        val convId = _activeConversationId.value ?: return
        val queued = popQueuedMessages(convId)
        if (queued.isEmpty()) return
        val (mergedBlocks, mergedAttachments) = mergeQueuedMessages(queued)
        if (mergedBlocks.isEmpty() && mergedAttachments.isEmpty()) return
        streamController.stopStreaming(convId)
        sendMessageForConversation(convId, mergedBlocks, mergedAttachments)
    }

    fun acknowledgeComposerRestore(conversationId: String, requestId: String) {
        _pendingComposerRestores.update { current ->
            if (current[conversationId]?.id == requestId) current - conversationId else current
        }
    }

    private fun handleStreamFinished(conversationId: String, reason: StreamFinishReason) {
        val queued = popQueuedMessages(conversationId)
        if (queued.isNotEmpty()) {
            val (mergedBlocks, mergedAttachments) = mergeQueuedMessages(queued)
            if (mergedBlocks.isNotEmpty() || mergedAttachments.isNotEmpty()) {
                when (reason) {
                    StreamFinishReason.COMPLETED -> {
                        sendMessageForConversation(conversationId, mergedBlocks, mergedAttachments)
                        return
                    }
                    StreamFinishReason.ERROR -> {
                        requestComposerRestore(
                            conversationId = conversationId,
                            blocks = mergedBlocks,
                            attachments = mergedAttachments,
                            focusInput = false,
                        )
                    }
                }
            }
        }
        val conversation = repository.conversations.value.firstOrNull { it.id == conversationId }
        ReplyNotificationHelper.notifyIfBackground(
            context = appContext,
            conversationId = conversationId,
            conversation = conversation,
            reason = reason,
        )
    }

    private fun sendMessageForConversation(
        conversationId: String,
        blocks: List<ContentBlock>,
        attachments: List<Attachment>,
    ) {
        val conv = repository.conversations.value.firstOrNull { it.id == conversationId } ?: return
        val pair = resolveProviderAndModelFor(conv)
        if (pair == null) {
            if (_activeConversationId.value == conversationId) {
                _statusBanner.value = "请先配置提供商和模型"
            }
            requestComposerRestore(conversationId, blocks, attachments, focusInput = false)
            return
        }
        val (provider, model) = pair
        val preparedConv = conv.copy(
            selectedProviderId = provider.id,
            selectedModelId = model.id,
        )
        sendPreparedMessage(preparedConv, blocks, attachments, provider, model, isNewConversation = false)
    }

    private fun resolveProviderAndModelFor(conv: Conversation): Pair<ProviderConfig, ModelConfig>? {
        repository.findModel(conv.selectedProviderId, conv.selectedModelId)?.let { return it }
        val s = settings.value
        repository.findModel(s.lastProviderId, s.lastModelId)?.let { return it }
        val fallbackProvider = providers.value.firstOrNull { it.enabled && it.models.isNotEmpty() } ?: return null
        return fallbackProvider to fallbackProvider.models.first()
    }

    private fun sendPreparedMessage(
        baseConv: Conversation,
        blocks: List<ContentBlock>,
        attachments: List<Attachment>,
        provider: ProviderConfig,
        model: ModelConfig,
        isNewConversation: Boolean,
    ) {
        val hasDraftFiles = attachments.any { it.uri.contains("/_draft/") }
        if (hasDraftFiles) {
            if (isNewConversation) {
                if (pendingNewConversationAttachmentSend) return
                pendingNewConversationAttachmentSend = true
            } else {
                if (!pendingAttachmentSendConvIds.add(baseConv.id)) return
            }
            viewModelScope.launch {
                try {
                    val promoted = withContext(Dispatchers.IO) {
                        repository.promoteDraftAttachments(baseConv.id, attachments)
                    }
                    val latestConv = if (isNewConversation) {
                        baseConv
                    } else {
                        // Do not resurrect a conversation that was deleted while promoting draft files.
                        repository.conversations.value.firstOrNull { it.id == baseConv.id }?.copy(
                            selectedProviderId = provider.id,
                            selectedModelId = model.id,
                        ) ?: return@launch
                    }
                    dispatchNewUserMessage(latestConv, blocks, promoted, provider, model, isNewConversation)
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    _statusBanner.value = "附件处理失败：${e.message ?: "请重试"}"
                } finally {
                    if (isNewConversation) {
                        pendingNewConversationAttachmentSend = false
                    } else {
                        pendingAttachmentSendConvIds.remove(baseConv.id)
                    }
                }
            }
        } else {
            dispatchNewUserMessage(baseConv, blocks, attachments, provider, model, isNewConversation)
        }
    }

    private fun popQueuedMessages(conversationId: String): List<QueuedChatMessage> {
        var popped: List<QueuedChatMessage> = emptyList()
        _queuedMessagesByConv.update { current ->
            val list = current[conversationId]
            if (list.isNullOrEmpty()) return@update current
            popped = list
            current - conversationId
        }
        return popped
    }

    private fun restoreAllQueuedToComposer(conversationId: String, focusInput: Boolean) {
        val queued = popQueuedMessages(conversationId)
        if (queued.isEmpty()) return
        val (mergedBlocks, mergedAttachments) = mergeQueuedMessages(queued)
        if (mergedBlocks.isEmpty() && mergedAttachments.isEmpty()) return
        requestComposerRestore(conversationId, mergedBlocks, mergedAttachments, focusInput)
    }

    private fun requestComposerRestore(
        conversationId: String,
        blocks: List<ContentBlock>,
        attachments: List<Attachment>,
        focusInput: Boolean,
    ) {
        _pendingComposerRestores.update { current ->
            val existing = current[conversationId]
            val merged = if (existing == null) {
                ComposerRestoreRequest(
                    conversationId = conversationId,
                    blocks = blocks,
                    attachments = attachments,
                    focusInput = focusInput,
                )
            } else {
                val (combinedBlocks, combinedAttachments) = mergeQueuedMessages(
                    listOf(
                        QueuedChatMessage(blocks = existing.blocks, attachments = existing.attachments),
                        QueuedChatMessage(blocks = blocks, attachments = attachments),
                    )
                )
                ComposerRestoreRequest(
                    conversationId = conversationId,
                    blocks = combinedBlocks,
                    attachments = combinedAttachments,
                    focusInput = existing.focusInput || focusInput,
                )
            }
            current + (conversationId to merged)
        }
    }

    private fun dispatchNewUserMessage(
        baseConv: Conversation,
        blocks: List<ContentBlock>,
        attachments: List<Attachment>,
        provider: ProviderConfig,
        model: ModelConfig,
        isNewConversation: Boolean = false,
    ) {
        val parentId = baseConv.activeMessages().lastOrNull()?.id
        val userMsg = ChatMessage(
            parentId = parentId,
            role = MessageRole.USER,
            blocks = blocks,
            attachments = attachments,
        )
        val updatedConv = baseConv
            .appendMessage(userMsg)
            .copy(updatedAt = System.currentTimeMillis())
        // Avoid hijacking navigation if the user already switched to another conversation during async IO.
        val shouldActivateNew = isNewConversation && _activeConversationId.value == null
        val isActive = shouldActivateNew || _activeConversationId.value == updatedConv.id
        if (shouldActivateNew) {
            _activeConversationId.value = updatedConv.id
        }
        if (isActive) {
            _pendingJumpToLastUserTurn.value = false
            _scrollToUserMessageId.value = userMsg.id
        }
        // Update in-memory state first so UI and launchStream see the user message;
        // launchStream persists user message + assistant placeholder together in one disk write.
        repository.upsertConversation(updatedConv, persist = false)
        streamController.launchStream(
            requestConv = updatedConv,
            requestMessages = updatedConv.pathTo(userMsg.id),
            replyParentId = userMsg.id,
            provider = provider,
            model = model,
        )
    }

    fun editAndResendMessage(
        messageId: String,
        blocks: List<ContentBlock>,
        attachments: List<Attachment>,
    ) {
        if (blocks.isEmpty() && attachments.isEmpty()) return
        val conv = activeConversation.value ?: return
        if (conv.isRhoAgent) return
        val target = conv.nodes[messageId] ?: return

        val pair = selectedProviderAndModel()
        if (pair == null) {
            _statusBanner.value = "请先配置提供商和模型"
            return
        }
        val (provider, model) = pair

        val convId = conv.id
        streamController.stopStreaming(convId)
        restoreAllQueuedToComposer(convId, focusInput = false)
        // Re-read the conversation AFTER stopStreaming so we keep the interrupted assistant's finalized state.
        val postStopConv = repository.conversations.value.firstOrNull { it.id == convId } ?: return
        val hasDraftFiles = attachments.any { it.uri.contains("/_draft/") }
        if (hasDraftFiles) {
            if (!pendingAttachmentSendConvIds.add(convId)) return
            viewModelScope.launch {
                try {
                    val promoted = withContext(Dispatchers.IO) {
                        repository.promoteDraftAttachments(convId, attachments)
                    }
                    val latestConv = repository.conversations.value.firstOrNull { it.id == convId } ?: return@launch
                    dispatchEditedUserMessage(latestConv, target.parentId, blocks, promoted, provider, model)
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    _statusBanner.value = "附件处理失败：${e.message ?: "请重试"}"
                } finally {
                    pendingAttachmentSendConvIds.remove(convId)
                }
            }
        } else {
            dispatchEditedUserMessage(postStopConv, target.parentId, blocks, attachments, provider, model)
        }
    }

    private fun dispatchEditedUserMessage(
        conv: Conversation,
        parentId: String?,
        blocks: List<ContentBlock>,
        attachments: List<Attachment>,
        provider: ProviderConfig,
        model: ModelConfig,
    ) {
        val updatedUserMsg = ChatMessage(
            parentId = parentId,
            role = MessageRole.USER,
            blocks = blocks,
            attachments = attachments,
        )
        val updatedConv = conv
            .appendMessage(updatedUserMsg)
            .copy(
                selectedProviderId = provider.id,
                selectedModelId = model.id,
                updatedAt = System.currentTimeMillis(),
            )
        savedScrollPositions.remove(updatedConv.id)
        _pendingJumpToLastUserTurn.value = false
        // Update in-memory state; launchStream persists both the edited user node and assistant placeholder together.
        repository.upsertConversation(updatedConv, persist = false)
        _scrollToUserMessageId.value = updatedUserMsg.id
        streamController.launchStream(
            requestConv = updatedConv,
            requestMessages = updatedConv.pathTo(updatedUserMsg.id),
            replyParentId = updatedUserMsg.id,
            provider = provider,
            model = model,
        )
    }

    fun retryFromUserMessage(userMessageId: String) {
        val conv = activeConversation.value ?: return
        if (conv.isRhoAgent) return
        val userMsg = conv.nodes[userMessageId] ?: return
        if (userMsg.role != MessageRole.USER) return
        editAndResendMessage(
            messageId = userMsg.id,
            blocks = userMsg.blocks,
            attachments = userMsg.attachments,
        )
    }

    fun regenerateAssistantMessage(assistantMessageId: String) {
        val conv = activeConversation.value ?: return
        if (conv.isRhoAgent) return
        val target = conv.nodes[assistantMessageId] ?: return
        launchReplyFromParent(conv, replyParentId = target.parentId)
    }

    private fun launchReplyFromParent(
        conv: Conversation,
        replyParentId: String?,
        scrollToUserMsgId: String? = null,
    ) {
        val pair = selectedProviderAndModel()
        if (pair == null) {
            _statusBanner.value = "请先配置提供商和模型"
            return
        }
        val (provider, model) = pair

        streamController.stopStreaming(conv.id)
        restoreAllQueuedToComposer(conv.id, focusInput = false)
        val requestMessages = conv.pathTo(replyParentId)
        val preparedConv = conv.copy(
            selectedProviderId = provider.id,
            selectedModelId = model.id,
            updatedAt = System.currentTimeMillis(),
        )
        savedScrollPositions.remove(preparedConv.id)
        _pendingJumpToLastUserTurn.value = false
        if (scrollToUserMsgId != null) {
            _scrollToUserMessageId.value = scrollToUserMsgId
        }
        streamController.launchStream(
            requestConv = preparedConv,
            requestMessages = requestMessages,
            replyParentId = replyParentId,
            provider = provider,
            model = model,
        )
    }

    fun retryCurrentRound(assistantMessageId: String) {
        val conv = activeConversation.value ?: return
        val target = conv.nodes[assistantMessageId] ?: return
        val replyParentId = target.parentId

        val pair = selectedProviderAndModel()
        if (pair == null) {
            _statusBanner.value = "请先配置提供商和模型"
            return
        }
        val (provider, model) = pair

        val requestMessages = conv.pathTo(replyParentId)
        val preparedConv = conv.copy(
            selectedProviderId = provider.id,
            selectedModelId = model.id,
            updatedAt = System.currentTimeMillis(),
        )
        savedScrollPositions.remove(preparedConv.id)
        _pendingJumpToLastUserTurn.value = false
        streamController.retryCurrentRound(
            requestConv = preparedConv,
            requestMessages = requestMessages,
            targetMessage = target,
            provider = provider,
            model = model,
        )
    }

    fun switchBranch(targetMessageId: String) {
        val conv = activeConversation.value ?: return
        if (streamController.isConversationStreaming(conv.id)) return
        if (!conv.nodes.containsKey(targetMessageId)) return
        savedScrollPositions.remove(conv.id)
        _pendingJumpToLastUserTurn.value = false
        repository.upsertConversation(conv.switchBranch(targetMessageId))
    }

    fun stopStreaming() {
        val convId = _activeConversationId.value ?: return
        streamController.stopStreaming(convId)
        restoreAllQueuedToComposer(convId, focusInput = false)
    }

    suspend fun exportBackupToUri(uri: Uri): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val stats = appContext.contentResolver.openOutputStream(uri, "wt")?.use { out ->
                repository.exportBackupArchive(out)
            } ?: error("无法打开目标文件进行写入")
            val name = attachmentHelper.queryDisplayName(uri) ?: "备份文件"
            buildString {
                append("已导出至「$name」（${stats.conversationCount} 条会话")
                if (stats.mediaFileCount > 0) append("、${stats.mediaFileCount} 个附件")
                append("）")
                if (stats.skippedExternalCount > 0) {
                    append("，另有 ${stats.skippedExternalCount} 个旧外部链接未打包")
                }
            }
        }
    }

    suspend fun parseBackupFromUri(uri: Uri): Result<StagedBackup> = withContext(Dispatchers.IO) {
        val stageDir = File(appContext.cacheDir, "backup_import_stage")
        runCatching {
            appContext.contentResolver.openInputStream(uri)?.use { input ->
                repository.stageImportBackup(input, stageDir).getOrThrow()
            } ?: error("无法读取所选文件")
        }
    }

    fun discardPendingBackup(staged: StagedBackup?) {
        if (staged?.stageDir == null) return
        viewModelScope.launch(Dispatchers.IO) {
            repository.discardStagedBackup(staged)
        }
    }

    suspend fun applyImportedBackup(
        staged: StagedBackup,
        mode: BackupImportMode,
    ): BackupImportSummary = withContext(Dispatchers.IO) {
        if (mode == BackupImportMode.REPLACE) {
            streamController.stopAllStreams()
            _queuedMessagesByConv.value = emptyMap()
            _pendingComposerRestores.value = emptyMap()
        }
        val summary = repository.applyStagedBackup(staged, mode)
        val currentId = _activeConversationId.value
        val convs = repository.conversations.value
        if (currentId != null && convs.none { it.id == currentId }) {
            _activeConversationId.value = convs.firstOrNull()?.id
        } else if (currentId == null && mode == BackupImportMode.REPLACE) {
            _activeConversationId.value = convs.firstOrNull()?.id
        }
        _draftEnabledTools.value = repository.settings.value.defaultEnabledTools
        _draftEnabledConnectors.value = repository.settings.value.defaultEnabledConnectors
        summary
    }

    fun resolveModelPricing(provider: ProviderConfig, model: ModelConfig): ModelPricing? =
        repository.resolveModelPricing(provider, model)

    fun resolveMessageModelPricing(provider: ProviderConfig?, modelId: String?): ModelPricing? =
        repository.resolveMessageModelPricing(provider, modelId)

    fun resolveWebProviderPricing(provider: WebProviderConfig): WebProviderPricing? =
        repository.resolveWebProviderPricing(provider)

    fun updateModelPricing(providerId: String, modelId: String, pricing: ModelPricing?) {
        repository.updateModelPricing(providerId, modelId, pricing)
    }

    fun updateWebProviderPricing(webProviderId: String, pricing: WebProviderPricing?) {
        repository.updateWebProviderPricing(webProviderId, pricing)
    }

    fun updateUsageDisplaySettings(convertToCny: Boolean, usdToCnyRate: Double) {
        repository.updateUsageDisplaySettings(convertToCny, usdToCnyRate)
    }

    fun clearUsageLedger() {
        repository.clearUsageLedger()
    }

    suspend fun importAttachment(
        uri: Uri,
        deleteTempCacheFile: Boolean = false,
    ): AttachmentImportResult = attachmentHelper.importFromUri(
        uri = uri,
        // Keep unsent composer attachments in _draft until send/edit commits them to a conversation.
        conversationId = null,
        deleteSourceCacheFile = deleteTempCacheFile,
    )

    fun workspaceDirFor(conversationId: String?): java.io.File =
        repository.workspaceDirFor(conversationId)

    suspend fun listActiveWorkspaceFiles(): Pair<List<app.rho.core.protocol.workspace.WorkspaceFileInfo>, app.rho.core.protocol.workspace.WorkspaceUsageStats> =
        withContext(Dispatchers.IO) {
            val convId = _activeConversationId.value
            repository.listWorkspaceFiles(convId) to repository.workspaceUsage(convId)
        }

    suspend fun importFileToActiveWorkspace(uri: Uri): AttachmentImportResult =
        attachmentHelper.importFromUri(
            uri = uri,
            conversationId = _activeConversationId.value,
            deleteSourceCacheFile = false,
        ).also {
            if (it is AttachmentImportResult.Success) bumpStorageRevision()
        }

    suspend fun deleteActiveWorkspaceFile(relativePath: String): Boolean =
        withContext(Dispatchers.IO) {
            repository.deleteWorkspaceFile(_activeConversationId.value, relativePath).also { deleted ->
                if (deleted) bumpStorageRevision()
            }
        }

    suspend fun scanStorageUsage(): StorageUsageSnapshot = withContext(Dispatchers.IO) {
        repository.scanStorageUsage(appCacheDir = appContext.cacheDir)
    }

    suspend fun loadConversationStorageDetail(
        conversationId: String,
    ): Triple<ConversationStorageItem, List<WorkspaceFileInfo>, WorkspaceUsageStats> =
        withContext(Dispatchers.IO) {
            val item = repository.scanConversationStorage(conversationId)
            val files = repository.listWorkspaceFiles(conversationId)
            val usage = repository.workspaceUsage(conversationId)
            Triple(item, files, usage)
        }

    suspend fun importFileToWorkspace(conversationId: String, uri: Uri): AttachmentImportResult =
        attachmentHelper.importFromUri(
            uri = uri,
            conversationId = conversationId,
            deleteSourceCacheFile = false,
        ).also {
            if (it is AttachmentImportResult.Success) bumpStorageRevision()
        }

    suspend fun deleteWorkspaceFile(conversationId: String, relativePath: String): Boolean =
        withContext(Dispatchers.IO) {
            repository.deleteWorkspaceFile(conversationId, relativePath).also { deleted ->
                if (deleted) bumpStorageRevision()
            }
        }

    suspend fun clearConversationWorkspace(conversationId: String): Int =
        withContext(Dispatchers.IO) {
            repository.clearConversationWorkspace(conversationId).also {
                bumpStorageRevision()
            }
        }

    suspend fun clearConversationToolImages(conversationId: String) =
        withContext(Dispatchers.IO) {
            repository.clearConversationToolImages(conversationId)
            bumpStorageRevision()
        }

    suspend fun pruneOrphanStorage(): OrphanPruneResult =
        withContext(Dispatchers.IO) {
            repository.pruneOrphanStorageDirs().also {
                bumpStorageRevision()
            }
        }

    suspend fun clearAppCaches(): Long = withContext(Dispatchers.IO) {
        val before = repository.scanStorageUsage(appCacheDir = appContext.cacheDir).cacheBytes
        try {
            SingletonImageLoader.get(appContext).diskCache?.clear()
        } catch (_: Throwable) {
            // Best-effort Coil disk cache clear.
        }
        deleteChildrenQuietly(File(appContext.cacheDir, "image_cache"))
        deleteChildrenQuietly(File(appContext.cacheDir, "widget_snapshots"))
        deleteChildrenQuietly(File(appContext.cacheDir, "camera"))
        try {
            repository.clearConnectorCache()
        } catch (_: Throwable) {
            // Best-effort connector cache clear.
        }
        bumpStorageRevision()
        val after = repository.scanStorageUsage(appCacheDir = appContext.cacheDir).cacheBytes
        (before - after).coerceAtLeast(0L)
    }

    private fun deleteChildrenQuietly(dir: File) {
        if (!dir.isDirectory) return
        dir.listFiles()?.forEach { child ->
            try {
                child.deleteRecursively()
            } catch (_: Throwable) {
                // Ignore individual cache delete failures.
            }
        }
    }
}
