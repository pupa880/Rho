package app.rho.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.rho.core.data.AgentMemorySnapshot
import app.rho.core.data.CompactionMode
import app.rho.core.data.ConversationStorageItem
import app.rho.core.data.InjectedSystemPromptSection
import app.rho.core.data.ModelTestResult
import app.rho.core.data.OrphanPruneResult
import app.rho.core.data.RhoRepository
import app.rho.core.data.StagedBackup
import app.rho.core.data.StorageUsageSnapshot
import app.rho.core.model.AgentSecretMeta
import app.rho.core.model.AgentSettings
import app.rho.core.model.AgentTask
import app.rho.core.model.AgentTaskRunLog
import app.rho.core.model.AppSettings
import app.rho.core.model.Attachment
import app.rho.core.model.BackupImportMode
import app.rho.core.model.BackupImportSummary
import app.rho.core.model.BuiltInToolId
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
import app.rho.core.model.ModelCapabilities
import app.rho.core.model.ModelConfig
import app.rho.core.model.ModelPricing
import app.rho.core.model.ProviderConfig
import app.rho.core.model.QuickJsConfig
import app.rho.core.model.ReasoningEffort
import app.rho.core.model.ThemeMode
import app.rho.core.model.UsageEvent
import app.rho.core.model.WebFetchResponse
import app.rho.core.model.WebPreviewNetworkPolicy
import app.rho.core.model.WebProviderConfig
import app.rho.core.model.WebProviderPricing
import app.rho.core.model.WebSearchResponse
import app.rho.core.model.WorkspaceConfig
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
import app.rho.core.protocol.connectors.coolapk.CoolapkAccessChallenge
import app.rho.core.protocol.connectors.device.DeviceOsPermission
import app.rho.core.protocol.connectors.device.ScheduledReminder
import app.rho.core.protocol.llm.DiscoveredModel
import app.rho.core.protocol.workspace.WorkspaceFileInfo
import app.rho.core.protocol.workspace.WorkspaceUsageStats
import app.rho.platform.AndroidAttachmentHelper
import app.rho.platform.AttachmentImportResult
import app.rho.ui.audio.AudioTrackSource
import app.rho.ui.screens.agent.RhoAgentSetupResult
import app.rho.ui.screens.chat.ComposerRestoreRequest
import app.rho.ui.screens.chat.DrawerConversationItem
import app.rho.ui.screens.chat.PinnedAgentDrawerState
import app.rho.ui.screens.chat.QueuedChatMessage
import app.rho.ui.vm.AgentUiController
import app.rho.ui.vm.ChatSessionController
import app.rho.ui.vm.ChatStreamingBridge
import app.rho.ui.vm.ConnectorUiController
import app.rho.ui.vm.SettingsAndStorageController
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File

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

    private val chatSession = ChatSessionController(
        appContext = appContext,
        repository = repository,
        scope = viewModelScope,
        onNavigateToChat = ::navigateToChat,
        onNavigateBack = { navigateBack() },
        onSyncForegroundFlag = ::syncRhoAgentForegroundFlag,
        onBumpStorageRevision = ::bumpStorageRevision,
    )

    private val chatStreaming: ChatStreamingBridge = ChatStreamingBridge(
        appContext = appContext,
        repository = repository,
        scope = viewModelScope,
        attachmentHelper = attachmentHelper,
        session = chatSession,
        onStatusBanner = ::showStatusBanner,
        tryAutoCompactAgentBeforeSend = { baseConv, provider, model, onCompacted ->
            agentController.tryLaunchAutoCompactBeforeSend(baseConv, provider, model, onCompacted)
        },
    )

    private val agentController: AgentUiController = AgentUiController(
        appContext = appContext,
        repository = repository,
        scope = viewModelScope,
        activeConversation = chatSession.activeConversation,
        activeConversationId = chatSession.activeConversationId,
        streamingMessageIds = chatStreaming.streamingMessageIds,
        isConversationStreaming = chatStreaming::isConversationStreaming,
        selectedProviderAndModel = chatSession::selectedProviderAndModel,
        onStatusBanner = ::showStatusBanner,
        onSendMessage = chatStreaming::sendMessage,
    )

    private val connectorController = ConnectorUiController(
        repository = repository,
        scope = viewModelScope,
        getActiveConversation = { chatSession.activeConversation.value },
        getDraftEnabledConnectors = { chatSession.draftEnabledConnectors.value },
        setDraftEnabledConnectors = chatSession::updateDraftEnabledConnectors,
    )

    private val settingsStorage = SettingsAndStorageController(
        appContext = appContext,
        repository = repository,
        scope = viewModelScope,
        attachmentHelper = attachmentHelper,
        activeConversationId = chatSession.activeConversationId,
        onStatusBanner = ::showStatusBanner,
        onBumpStorageRevision = ::bumpStorageRevision,
        onFinishOnboardingScreen = { _screenStack.value = listOf(RhoScreen.Chat) },
        onBeforeReplaceBackup = chatStreaming::stopAllAndClearQueues,
        onAfterBackupApplied = chatSession::syncAfterBackupApplied,
    )

    // Repository & controller exposed state
    val modelCacheReady = repository.modelRegistry.cacheReady
    val providers: StateFlow<List<ProviderConfig>> = repository.providers
    val webProviders: StateFlow<List<WebProviderConfig>> = repository.webProviders
    val connectorConfigs: StateFlow<Map<ConnectorId, ConnectorConfig>> = connectorController.connectorConfigs
    val connectorCacheStats: StateFlow<ConnectorCacheStats> = connectorController.connectorCacheStats
    val coolapkVerificationRequested = connectorController.coolapkVerificationRequested
    val devicePendingPrompt = connectorController.devicePendingPrompt
    val mcpServers: StateFlow<List<McpServerConfig>> = connectorController.mcpServers
    val conversations: StateFlow<List<Conversation>> = repository.conversations
    val settings: StateFlow<AppSettings> = repository.settings
    val usageEvents: StateFlow<List<UsageEvent>> = repository.usageEvents
    val agentSettings: StateFlow<AgentSettings> = agentController.agentSettings
    val agentTasks: StateFlow<List<AgentTask>> = agentController.agentTasks
    val agentTaskRunLogs: StateFlow<List<AgentTaskRunLog>> = agentController.agentTaskRunLogs
    val isCompactingAgent: StateFlow<Boolean> = agentController.isCompactingAgent
    val runningAgentTaskIds: StateFlow<Set<String>> = agentController.runningAgentTaskIds
    val isRunningCheckIn: StateFlow<Boolean> = agentController.isRunningCheckIn
    val activeConversationId: StateFlow<String?> = chatSession.activeConversationId
    val conversationCount: StateFlow<Int> = chatSession.conversationCount
    val rhoAgentConversation: StateFlow<Conversation?> = agentController.rhoAgentConversation
    val activeConversation: StateFlow<Conversation?> = chatSession.activeConversation
    val firstRunAgentConversation: StateFlow<Conversation?> = agentController.firstRunAgentConversation
    val biliAutoRefreshEnabled: StateFlow<Boolean> = connectorController.biliAutoRefreshEnabled
    val draftReasoningEffort: StateFlow<ReasoningEffort> = chatSession.draftReasoningEffort
    val draftEnabledTools: StateFlow<Set<BuiltInToolId>> = chatSession.draftEnabledTools
    val draftEnabledConnectors: StateFlow<Set<ConnectorId>> = chatSession.draftEnabledConnectors
    val activeEnabledConnectors: StateFlow<Set<ConnectorId>> = chatSession.activeEnabledConnectors
    val registryRefreshing: StateFlow<Boolean> = settingsStorage.registryRefreshing
    val updateChecking: StateFlow<Boolean> = settingsStorage.updateChecking
    val updateCheckError: StateFlow<String?> = settingsStorage.updateCheckError
    val scrollToUserMessageId: StateFlow<String?> = chatSession.scrollToUserMessageId
    val scrollToItemKey: StateFlow<String?> = chatSession.scrollToItemKey
    val pendingJumpToLastUserTurn: StateFlow<Boolean> = chatSession.pendingJumpToLastUserTurn
    val pendingQuotedText: StateFlow<String?> = chatSession.pendingQuotedText
    val emptyStateDismissed: StateFlow<Boolean> = chatSession.emptyStateDismissed
    val activeQueuedMessages: StateFlow<List<QueuedChatMessage>> = chatStreaming.activeQueuedMessages
    val activeComposerRestore: StateFlow<ComposerRestoreRequest?> = chatStreaming.activeComposerRestore
    val streamingMessageIds: StateFlow<Map<String, String>> = chatStreaming.streamingMessageIds
    val streamingMessageId: StateFlow<String?> = chatStreaming.streamingMessageId
    val drawerConversations: StateFlow<List<DrawerConversationItem>> = chatStreaming.drawerConversations
    val pinnedAgentState: StateFlow<PinnedAgentDrawerState> = agentController.pinnedAgentState

    init {
        syncRhoAgentForegroundFlag()
        connectorController.initBiliAutoRefresh()
        settingsStorage.initStartupChecks()
    }

    override fun onCleared() {
        chatStreaming.onCleared()
        super.onCleared()
    }

    // Navigation, foreground lifecycle & status banner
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
        val isAgent = chatSession.activeConversationId.value == Conversation.RHO_AGENT_ID
        repository.isRhoAgentActiveInForeground = onChat && isAgent
        if (onChat && isAgent) repository.clearUnreadProactiveCount()
    }

    fun onForegroundResumed() {
        syncRhoAgentForegroundFlag()
        if (_screenStack.value.lastOrNull() == RhoScreen.Chat) {
            chatSession.activeConversationId.value?.let { ReplyNotificationHelper.cancelForConversation(appContext, it) }
        }
    }

    fun showStatusBanner(message: String) {
        _statusBanner.value = message
    }

    fun clearStatusBanner() {
        _statusBanner.value = null
    }

    // Connectors, Coolapk, Device & MCP
    fun beginCoolapkVerification() = connectorController.beginCoolapkVerification()
    fun dismissCoolapkVerificationRequest() = connectorController.dismissCoolapkVerificationRequest()
    fun finishCoolapkVerification() = connectorController.finishCoolapkVerification()
    fun resolveDevicePrompt(promptId: String, accepted: Boolean, alwaysAllow: Boolean = false) = connectorController.resolveDevicePrompt(promptId, accepted, alwaysAllow)
    fun setDeviceApprovalScopeAllowed(scope: String, allowed: Boolean) = connectorController.setDeviceApprovalScopeAllowed(scope, allowed)
    fun clearAutoApprovedDeviceScopes() = connectorController.clearAutoApprovedDeviceScopes()
    suspend fun loadDeviceReminders(): List<ScheduledReminder> = connectorController.loadDeviceReminders()
    suspend fun cancelDeviceReminder(id: String): Result<Boolean> = connectorController.cancelDeviceReminder(id)
    fun devicePermissionStatuses() = connectorController.devicePermissionStatuses()
    fun isDevicePermissionGranted(permission: DeviceOsPermission) = connectorController.isDevicePermissionGranted(permission)
    fun openExactAlarmSettings() = connectorController.openExactAlarmSettings()
    fun openAppPermissionSettings() = connectorController.openAppPermissionSettings()
    fun toggleConnector(connectorId: ConnectorId) = connectorController.toggleConnector(connectorId)
    fun setConnectorEnabled(connectorId: ConnectorId, enabled: Boolean) = connectorController.setConnectorEnabled(connectorId, enabled)
    fun permissionsForConnector(connectorId: ConnectorId): List<ConnectorPermission> = connectorController.permissionsForConnector(connectorId)
    fun connectorHowItWorksText(connectorId: ConnectorId): String = connectorController.connectorHowItWorksText(connectorId)
    fun toggleConnectorPermission(connectorId: ConnectorId, permissionId: String) = connectorController.toggleConnectorPermission(connectorId, permissionId)
    fun setConnectorPermissions(connectorId: ConnectorId, permissionIds: Collection<String>, enabled: Boolean) = connectorController.setConnectorPermissions(connectorId, permissionIds, enabled)
    fun biliAutoRefreshEnabled(): Boolean = connectorController.biliAutoRefreshEnabled()
    suspend fun generateBiliQrLogin(): Result<BiliQrLoginSession> = connectorController.generateBiliQrLogin()
    suspend fun pollBiliQrLogin(qrcodeKey: String): BiliQrPollResult = connectorController.pollBiliQrLogin(qrcodeKey)
    suspend fun loginBiliByPassword(username: String, password: String, captcha: BiliGeetestResult? = null): BiliPasswordLoginOutcome = connectorController.loginBiliByPassword(username, password, captcha)
    suspend fun sendBiliSmsCode(cid: Int, tel: String, captcha: BiliGeetestResult? = null): BiliSendSmsOutcome = connectorController.sendBiliSmsCode(cid, tel, captcha)
    suspend fun loginBiliBySms(cid: Int, tel: String, smsCode: String, captchaKey: String): BiliSmsLoginOutcome = connectorController.loginBiliBySms(cid, tel, smsCode, captchaKey)
    suspend fun preCaptureBiliGeetest(): Result<BiliGeetestChallenge> = connectorController.preCaptureBiliGeetest()
    suspend fun sendBiliRiskSmsCode(session: BiliRiskVerifySession, captcha: BiliGeetestResult): Result<String> = connectorController.sendBiliRiskSmsCode(session, captcha)
    suspend fun verifyBiliRiskSmsAndLogin(session: BiliRiskVerifySession, smsCode: String, captchaKey: String): Result<BiliCredential> = connectorController.verifyBiliRiskSmsAndLogin(session, smsCode, captchaKey)
    suspend fun saveBiliCredential(credential: BiliCredential): Result<BiliNavInfo> = connectorController.saveBiliCredential(credential)
    suspend fun saveDoubanCookie(cookie: String): Result<String> = connectorController.saveDoubanCookie(cookie)
    suspend fun saveHupuCookie(cookie: String): Result<String> = connectorController.saveHupuCookie(cookie)
    suspend fun saveWeiboCookie(cookie: String): Result<String> = connectorController.saveWeiboCookie(cookie)
    suspend fun saveZhihuCookie(cookie: String): Result<String> = connectorController.saveZhihuCookie(cookie)
    suspend fun saveTiebaCookie(cookie: String): Result<String> = connectorController.saveTiebaCookie(cookie)
    suspend fun saveCoolapkCookie(cookie: String): Result<String> = connectorController.saveCoolapkCookie(cookie)
    suspend fun prepareCoolapkVerification(): Result<CoolapkAccessChallenge?> = connectorController.prepareCoolapkVerification()
    suspend fun completeCoolapkVerification(challenge: CoolapkAccessChallenge, validate: String): Result<Unit> = connectorController.completeCoolapkVerification(challenge, validate)
    suspend fun loadMcpSecret(serverId: String): McpServerSecret? = connectorController.loadMcpSecret(serverId)
    fun saveMcpServer(config: McpServerConfig, secret: McpServerSecret?) = connectorController.saveMcpServer(config, secret)
    fun deleteMcpServer(serverId: String) = connectorController.deleteMcpServer(serverId)
    fun toggleMcpServer(serverId: String, enabled: Boolean) = connectorController.toggleMcpServer(serverId, enabled)
    fun toggleMcpTool(serverId: String, toolName: String, enabled: Boolean) = connectorController.toggleMcpTool(serverId, toolName, enabled)
    suspend fun testMcpServer(server: McpServerConfig, secret: McpServerSecret?): Result<List<McpToolInfo>> = connectorController.testMcpServer(server, secret)
    fun logoutConnector(connectorId: ConnectorId) = connectorController.logoutConnector(connectorId)
    fun setConnectorCacheEnabled(enabled: Boolean) = connectorController.setConnectorCacheEnabled(enabled)
    suspend fun refreshConnectorCacheStats() = connectorController.refreshConnectorCacheStats()
    suspend fun clearConnectorCache() = connectorController.clearConnectorCache()

    // Chat session, UI coordination & streaming
    fun quoteTextFromViewer(text: String) = chatSession.quoteTextFromViewer(text)
    fun acknowledgePendingQuotedText() = chatSession.acknowledgePendingQuotedText()
    fun acknowledgeUserScroll(expectedId: String) = chatSession.acknowledgeUserScroll(expectedId)
    fun acknowledgeItemScroll(expectedKey: String) = chatSession.acknowledgeItemScroll(expectedKey)
    fun locateAudioTrack(track: AudioTrackSource) = chatSession.locateAudioTrack(track)
    fun acknowledgeJumpToLastUserTurn() = chatSession.acknowledgeJumpToLastUserTurn()
    fun dismissEmptyState() = chatSession.dismissEmptyState()
    fun saveScrollPosition(conversationId: String, firstVisibleItemIndex: Int, firstVisibleItemScrollOffset: Int) = chatSession.saveScrollPosition(conversationId, firstVisibleItemIndex, firstVisibleItemScrollOffset)
    fun getSavedScrollPosition(conversationId: String?): Pair<Int, Int>? = chatSession.getSavedScrollPosition(conversationId)
    fun selectedProviderAndModel(): Pair<ProviderConfig, ModelConfig>? = chatSession.selectedProviderAndModel()
    fun selectModel(provider: ProviderConfig, model: ModelConfig) = chatSession.selectModel(provider, model)
    fun selectReasoningEffort(effort: ReasoningEffort) = chatSession.selectReasoningEffort(effort)
    fun toggleTool(toolId: BuiltInToolId) = chatSession.toggleTool(toolId)
    fun startNewConversation() = chatSession.startNewConversation()
    fun openRhoAgent() = chatSession.openRhoAgent()
    fun openConversation(conversationId: String) = chatSession.openConversation(conversationId)
    fun findConversation(conversationId: String): Conversation? = chatSession.findConversation(conversationId)
    fun streamingMessageIdFor(conversationId: String): String? = chatStreaming.streamingMessageIdFor(conversationId)
    fun openConversationFromNotification(conversationId: String) = chatSession.openConversationFromNotification(conversationId)
    fun renameConversation(conversationId: String, newTitle: String) = chatSession.renameConversation(conversationId, newTitle)
    fun deleteConversation(conversationId: String) = chatSession.deleteConversation(conversationId, chatStreaming::onConversationDeleted)
    fun sendMessage(blocks: List<ContentBlock>, attachments: List<Attachment>) = chatStreaming.sendMessage(blocks, attachments)
    fun removeQueuedMessage(queuedId: String) = chatStreaming.removeQueuedMessage(queuedId)
    fun sendQueuedMessagesNow() = chatStreaming.sendQueuedMessagesNow()
    fun acknowledgeComposerRestore(conversationId: String, requestId: String) = chatStreaming.acknowledgeComposerRestore(conversationId, requestId)
    fun editAndResendMessage(messageId: String, blocks: List<ContentBlock>, attachments: List<Attachment>) = chatStreaming.editAndResendMessage(messageId, blocks, attachments)
    fun retryFromUserMessage(userMessageId: String) = chatStreaming.retryFromUserMessage(userMessageId)
    fun regenerateAssistantMessage(assistantMessageId: String) = chatStreaming.regenerateAssistantMessage(assistantMessageId)
    fun retryCurrentRound(assistantMessageId: String) = chatStreaming.retryCurrentRound(assistantMessageId)
    fun switchBranch(targetMessageId: String) = chatStreaming.switchBranch(targetMessageId)
    fun stopStreaming() = chatStreaming.stopStreaming()

    // Rho Agent
    suspend fun agentPromptPreviewSections(): List<InjectedSystemPromptSection> = agentController.agentPromptPreviewSections()
    fun shouldSuggestAgentCompaction(conv: Conversation?, selectedModel: ModelConfig?): Boolean = agentController.shouldSuggestAgentCompaction(conv, selectedModel)
    fun compactRhoAgent(mode: CompactionMode = CompactionMode.FULL_MEMORY) = agentController.compactRhoAgent(mode)
    fun foldRhoAgentContextOnly() = agentController.foldRhoAgentContextOnly()
    fun continueProactiveMessage() = agentController.continueProactiveMessage()
    suspend fun loadAgentMemorySnapshot(): AgentMemorySnapshot = agentController.loadAgentMemorySnapshot()
    suspend fun saveAgentCoreMemory(userProfile: String, longTermMemory: String) = agentController.saveAgentCoreMemory(userProfile, longTermMemory)
    suspend fun readAgentDailyLog(fileName: String): String = agentController.readAgentDailyLog(fileName)
    suspend fun deleteAgentDailyLog(fileName: String): Boolean = agentController.deleteAgentDailyLog(fileName)
    fun updateAgentSettings(transform: (AgentSettings) -> AgentSettings) = agentController.updateAgentSettings(transform)
    fun completeRhoAgentSetup(result: RhoAgentSetupResult) = agentController.completeRhoAgentSetup(result)
    fun markRhoAgentSetupSkipped() = agentController.markRhoAgentSetupSkipped()
    fun updateRhoAgentConversation(transform: (Conversation) -> Conversation) = agentController.updateRhoAgentConversation(transform)
    fun saveAgentSecret(name: String, secretValue: String?, allowedHosts: List<String>): Result<AgentSecretMeta> = agentController.saveAgentSecret(name, secretValue, allowedHosts)
    fun deleteAgentSecret(name: String) = agentController.deleteAgentSecret(name)
    fun saveAgentTask(task: AgentTask) = agentController.saveAgentTask(task)
    fun toggleAgentTaskEnabled(taskId: String, enabled: Boolean) = agentController.toggleAgentTaskEnabled(taskId, enabled)
    fun deleteAgentTask(taskId: String) = agentController.deleteAgentTask(taskId)
    fun runAgentTaskNow(taskId: String) = agentController.runAgentTaskNow(taskId)
    fun runAgentCheckInNow() = agentController.runAgentCheckInNow()
    fun isIgnoringBatteryOptimizations(): Boolean = agentController.isIgnoringBatteryOptimizations()
    fun openBatteryOptimizationSettings() = agentController.openBatteryOptimizationSettings()
    fun canScheduleExactAlarms(): Boolean = agentController.canScheduleExactAlarms()

    // Settings, providers, updates, backup, pricing & storage
    fun finishOnboarding() = settingsStorage.finishOnboarding()
    fun setThemeMode(mode: ThemeMode) = settingsStorage.setThemeMode(mode)
    fun setWidgetVisualizationEnabled(enabled: Boolean) = settingsStorage.setWidgetVisualizationEnabled(enabled)
    fun setWebPreviewNetworkPolicy(policy: WebPreviewNetworkPolicy) = settingsStorage.setWebPreviewNetworkPolicy(policy)
    fun setSystemPrompt(prompt: String) = settingsStorage.setSystemPrompt(prompt)
    fun systemPromptPreviewSections(): List<InjectedSystemPromptSection> = settingsStorage.systemPromptPreviewSections()
    fun updateQuickJsConfig(config: QuickJsConfig) = settingsStorage.updateQuickJsConfig(config)
    fun updateCurlConfig(config: CurlConfig) = settingsStorage.updateCurlConfig(config)
    fun updateWorkspaceConfig(config: WorkspaceConfig) = settingsStorage.updateWorkspaceConfig(config)
    fun activeWebProvider(): WebProviderConfig? = settingsStorage.activeWebProvider()
    fun selectWebProvider(providerId: String?) = settingsStorage.selectWebProvider(providerId)
    fun saveWebProvider(config: WebProviderConfig, setActive: Boolean? = null) = settingsStorage.saveWebProvider(config, setActive)
    fun deleteWebProvider(id: String) = settingsStorage.deleteWebProvider(id)
    suspend fun testWebSearch(config: WebProviderConfig): Result<WebSearchResponse> = settingsStorage.testWebSearch(config)
    suspend fun testWebFetch(config: WebProviderConfig): Result<WebFetchResponse> = settingsStorage.testWebFetch(config)
    fun effectiveSupportsTools(provider: ProviderConfig, model: ModelConfig): Boolean = settingsStorage.effectiveSupportsTools(provider, model)
    fun saveProvider(provider: ProviderConfig) = settingsStorage.saveProvider(provider)
    fun deleteProvider(providerId: String) = settingsStorage.deleteProvider(providerId)
    fun lookupCapabilities(modelId: String, providerBaseUrl: String? = null, providerName: String? = null): ModelCapabilities? = settingsStorage.lookupCapabilities(modelId, providerBaseUrl, providerName)
    suspend fun fetchModels(provider: ProviderConfig): Result<List<DiscoveredModel>> = settingsStorage.fetchModels(provider)
    suspend fun testModel(provider: ProviderConfig, modelId: String): Result<ModelTestResult> = settingsStorage.testModel(provider, modelId)
    fun refreshModelRegistry() = settingsStorage.refreshModelRegistry()
    fun checkAppUpdate(silent: Boolean = false) = settingsStorage.checkAppUpdate(silent)
    fun markUpdatePromptShown(version: String) = settingsStorage.markUpdatePromptShown(version)
    fun setAutoCheckUpdatesEnabled(enabled: Boolean) = settingsStorage.setAutoCheckUpdatesEnabled(enabled)
    fun clearUpdateCheckError() = settingsStorage.clearUpdateCheckError()
    suspend fun exportBackupToUri(uri: Uri): Result<String> = settingsStorage.exportBackupToUri(uri)
    suspend fun parseBackupFromUri(uri: Uri): Result<StagedBackup> = settingsStorage.parseBackupFromUri(uri)
    fun discardPendingBackup(staged: StagedBackup?) = settingsStorage.discardPendingBackup(staged)
    suspend fun applyImportedBackup(staged: StagedBackup, mode: BackupImportMode): BackupImportSummary = settingsStorage.applyImportedBackup(staged, mode)
    fun resolveModelPricing(provider: ProviderConfig, model: ModelConfig): ModelPricing? = settingsStorage.resolveModelPricing(provider, model)
    fun resolveMessageModelPricing(provider: ProviderConfig?, modelId: String?): ModelPricing? = settingsStorage.resolveMessageModelPricing(provider, modelId)
    fun resolveWebProviderPricing(provider: WebProviderConfig): WebProviderPricing? = settingsStorage.resolveWebProviderPricing(provider)
    fun updateModelPricing(providerId: String, modelId: String, pricing: ModelPricing?) = settingsStorage.updateModelPricing(providerId, modelId, pricing)
    fun updateWebProviderPricing(webProviderId: String, pricing: WebProviderPricing?) = settingsStorage.updateWebProviderPricing(webProviderId, pricing)
    fun updateUsageDisplaySettings(convertToCny: Boolean, usdToCnyRate: Double) = settingsStorage.updateUsageDisplaySettings(convertToCny, usdToCnyRate)
    fun clearUsageLedger() = settingsStorage.clearUsageLedger()
    suspend fun importAttachment(uri: Uri, deleteTempCacheFile: Boolean = false): AttachmentImportResult = settingsStorage.importAttachment(uri, deleteTempCacheFile)
    fun workspaceDirFor(conversationId: String?): File = settingsStorage.workspaceDirFor(conversationId)
    suspend fun listActiveWorkspaceFiles(): Pair<List<WorkspaceFileInfo>, WorkspaceUsageStats> = settingsStorage.listActiveWorkspaceFiles()
    suspend fun importFileToActiveWorkspace(uri: Uri): AttachmentImportResult = settingsStorage.importFileToActiveWorkspace(uri)
    suspend fun deleteActiveWorkspaceFile(relativePath: String): Boolean = settingsStorage.deleteActiveWorkspaceFile(relativePath)
    suspend fun scanStorageUsage(): StorageUsageSnapshot = settingsStorage.scanStorageUsage()
    suspend fun loadConversationStorageDetail(conversationId: String): Triple<ConversationStorageItem, List<WorkspaceFileInfo>, WorkspaceUsageStats> = settingsStorage.loadConversationStorageDetail(conversationId)
    suspend fun importFileToWorkspace(conversationId: String, uri: Uri): AttachmentImportResult = settingsStorage.importFileToWorkspace(conversationId, uri)
    suspend fun deleteWorkspaceFile(conversationId: String, relativePath: String): Boolean = settingsStorage.deleteWorkspaceFile(conversationId, relativePath)
    suspend fun clearConversationWorkspace(conversationId: String): Int = settingsStorage.clearConversationWorkspace(conversationId)
    suspend fun clearConversationToolImages(conversationId: String) = settingsStorage.clearConversationToolImages(conversationId)
    suspend fun pruneOrphanStorage(): OrphanPruneResult = settingsStorage.pruneOrphanStorage()
    suspend fun clearAppCaches(): Long = settingsStorage.clearAppCaches()
}
