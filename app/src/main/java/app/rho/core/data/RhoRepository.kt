package app.rho.core.data

import app.rho.core.model.AgentSecretMeta
import app.rho.core.model.AgentSettings
import app.rho.core.model.AgentTask
import app.rho.core.model.AgentTaskRunLog
import app.rho.core.model.AppReleaseInfo
import app.rho.core.model.AppSettings
import app.rho.core.model.AppUpdateCheckResult
import app.rho.core.model.Attachment
import app.rho.core.model.BackupExportStats
import app.rho.core.model.BackupImportMode
import app.rho.core.model.BackupImportSummary
import app.rho.core.model.BuiltInToolId
import app.rho.core.model.ChatMessage
import app.rho.core.model.ConnectorCacheStats
import app.rho.core.model.ConnectorConfig
import app.rho.core.model.ConnectorId
import app.rho.core.model.ConnectorPermission
import app.rho.core.model.Conversation
import app.rho.core.model.McpServerConfig
import app.rho.core.model.McpServerSecret
import app.rho.core.model.McpToolInfo
import app.rho.core.model.Modality
import app.rho.core.model.ModelCapabilities
import app.rho.core.model.ModelConfig
import app.rho.core.model.ModelPricing
import app.rho.core.model.ProviderConfig
import app.rho.core.model.RhoBackupData
import app.rho.core.model.TokenUsage
import app.rho.core.model.ToolImageRef
import app.rho.core.model.UsageEvent
import app.rho.core.model.UsageEventKind
import app.rho.core.model.WebFetchResponse
import app.rho.core.model.WebProviderConfig
import app.rho.core.model.WebProviderPricing
import app.rho.core.model.WebSearchResponse
import app.rho.core.protocol.cli.ConnectorExecutionContext
import app.rho.core.protocol.cli.VirtualCliRouter
import app.rho.core.protocol.connectors.bili.BiliCookieRefreshOutcome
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
import app.rho.core.protocol.connectors.device.DeviceDriver
import app.rho.core.protocol.connectors.device.DeviceOsPermission
import app.rho.core.protocol.connectors.device.DevicePermissionStatus
import app.rho.core.protocol.connectors.device.ScheduledReminder
import app.rho.core.protocol.connectors.web.WebToolClient
import app.rho.core.protocol.llm.DiscoveredModel
import app.rho.core.protocol.llm.LlmHttpClientFactory
import app.rho.core.protocol.llm.LlmStreamEvent
import app.rho.core.protocol.llm.ToolCallInvocation
import app.rho.core.protocol.llm.ToolImageAttachment
import app.rho.core.protocol.tools.ImageCompressor
import app.rho.core.protocol.tools.ImageReader
import app.rho.core.protocol.tools.ImageToolDriver
import app.rho.core.protocol.tools.PdfToolDriver
import app.rho.core.protocol.tools.TtsToolDriver
import app.rho.core.protocol.update.GitHubReleaseClient
import app.rho.core.protocol.workspace.WorkspaceFileInfo
import app.rho.core.protocol.workspace.WorkspaceFs
import app.rho.core.protocol.workspace.WorkspaceUsageStats
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.OkHttpClient
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/**
 * Central application repository facade delegating to domain coordinators for providers/settings,
 * connectors/MCP/device, conversations/storage, agent data, usage ledger, prompts, and backups.
 */
class RhoRepository(
    private val dataDir: File,
    httpClient: OkHttpClient = LlmHttpClientFactory.create(),
    private val credentialStore: ConnectorCredentialStore = InMemoryConnectorCredentialStore(),
    persistDispatcher: CoroutineDispatcher? = null,
    imageCompressor: ImageCompressor? = null,
    private val imageDriver: ImageToolDriver? = null,
    private val pdfDriver: PdfToolDriver? = null,
    private val ttsDriver: TtsToolDriver? = null,
    private val deviceDriver: DeviceDriver? = null,
    private val cacheDir: File = File(dataDir, "connector_cache"),
    deferModelCache: Boolean = false,
    releaseClient: GitHubReleaseClient? = null,
) {
    private val store = JsonStore(dataDir)
    private val persistence = PersistenceScheduler(persistDispatcher)
    private val standardHttpClient: OkHttpClient = LlmHttpClientFactory.createStandard(httpClient)

    private val providerCoordinator = ProviderSettingsCoordinator(
        dataDir = dataDir,
        store = store,
        persistence = persistence,
        httpClient = httpClient,
        standardHttpClient = standardHttpClient,
        deferModelCache = deferModelCache,
        releaseClient = releaseClient,
    )

    private val connectorCommandCache = PersistentConnectorCache(
        cacheDir = cacheDir,
        ioDispatcher = persistDispatcher ?: Dispatchers.IO,
    )

    private val connectorAuthCoordinator = ConnectorAuthCoordinator(
        store = store,
        persistence = persistence,
        credentialStore = credentialStore,
        connectorCommandCache = connectorCommandCache,
        standardHttpClient = standardHttpClient,
        defaultUserAgentProvider = { providerCoordinator.settings.value.defaultUserAgent },
    )

    private val connectorCoordinator = ConnectorCoordinator(
        store = store,
        persistence = persistence,
        credentialStore = credentialStore,
        authCoordinator = connectorAuthCoordinator,
        connectorCommandCache = connectorCommandCache,
        standardHttpClient = standardHttpClient,
        deviceDriver = deviceDriver,
        pdfDriver = pdfDriver,
        imageDriver = imageDriver,
        ttsDriver = ttsDriver,
        settingsProvider = { providerCoordinator.settings.value },
        updateSettings = providerCoordinator::updateSettings,
    )

    private val conversationCoordinator = ConversationStorageCoordinator(
        dataDir = dataDir,
        cacheDir = cacheDir,
        store = store,
        persistence = persistence,
        pdfDriver = pdfDriver,
        settingsProvider = { providerCoordinator.settings.value },
    )

    private val usageCoordinator = UsageCoordinator(
        store = store,
        persistence = persistence,
        modelRegistry = providerCoordinator.modelRegistry,
        settingsProvider = { providerCoordinator.settings.value },
        updateSettings = providerCoordinator::updateSettings,
        conversationsProvider = { conversationCoordinator.conversations.value },
        providersProvider = { providerCoordinator.providers.value },
        activeWebProvider = providerCoordinator::activeWebProvider,
    )

    /** Optional hook invoked whenever agent tasks or check-in settings change so Android schedulers resync. */
    @Volatile
    var onAgentScheduleChanged: (() -> Unit)? = null

    /** Set by foreground UI to avoid incrementing unread proactive badge when user is already viewing rho agent. */
    @Volatile
    var isRhoAgentActiveInForeground: Boolean = false

    private val agentCoordinator = AgentDataCoordinator(
        store = store,
        persistence = persistence,
        credentialStore = credentialStore,
        workspaceStorage = conversationCoordinator.workspaceStorage,
        adapterFor = providerCoordinator::adapterFor,
        deviceInteractionGate = connectorCoordinator.deviceInteractionGate,
        settingsProvider = { providerCoordinator.settings.value },
        providersProvider = { providerCoordinator.providers.value },
        conversationsProvider = { conversationCoordinator.conversations.value },
        upsertConversation = conversationCoordinator::upsertConversation,
        findModel = providerCoordinator::findModel,
        recordLlmUsage = usageCoordinator::recordLlmUsage,
        dryRunProbeExecutor = { script, stateJson -> agentTaskExecutor.dryRunProbe(script, stateJson) },
        onScheduleChanged = { onAgentScheduleChanged?.invoke() },
        isRhoAgentActiveInForeground = { isRhoAgentActiveInForeground },
    )

    private val promptComposer = SystemPromptComposer(
        cliRouter = connectorCoordinator.cliRouter,
        connectorContextFor = connectorCoordinator::connectorContextFor,
        activeWebProvider = providerCoordinator::activeWebProvider,
        settingsProvider = { providerCoordinator.settings.value },
        agentMemoryStore = agentCoordinator.agentMemoryStore,
        agentTasksProvider = { agentCoordinator.agentTasks.value },
        agentSettingsProvider = { agentCoordinator.agentSettings.value },
    )

    private val backupCoordinator = BackupCoordinator(
        credentialStore = credentialStore,
        providerCoordinator = providerCoordinator,
        connectorAuthCoordinator = connectorAuthCoordinator,
        conversationCoordinator = conversationCoordinator,
        agentCoordinator = agentCoordinator,
        onAgentScheduleChanged = { onAgentScheduleChanged?.invoke() },
    )

    private val imageReader = ImageReader(
        standardHttpClient,
        compressor = imageCompressor,
        imageDriver = imageDriver,
    )

    private val toolExecutor = BuiltInToolExecutor(
        webToolClient = providerCoordinator.webToolClient,
        cliRouter = connectorCoordinator.cliRouter,
        imageReader = imageReader,
        toolImageStorage = conversationCoordinator.toolImageStorage,
        imageCompressor = imageCompressor,
    )

    val modelRegistry: ModelRegistry = providerCoordinator.modelRegistry
    val coolapkVerificationRequested = connectorAuthCoordinator.coolapkVerificationRequested
    val mcpServers: StateFlow<List<McpServerConfig>> = connectorCoordinator.mcpServers
    val devicePendingPrompt = connectorCoordinator.devicePendingPrompt
    val workspaceStorage: SessionWorkspaceStorage = conversationCoordinator.workspaceStorage
    val agentMemoryStore: AgentMemoryStore = agentCoordinator.agentMemoryStore
    val agentCompactionService: AgentCompactionService = agentCoordinator.agentCompactionService
    val agentTaskExecutor: AgentTaskExecutor = AgentTaskExecutor(repository = this)
    val connectorCacheStats: StateFlow<ConnectorCacheStats> = connectorCoordinator.connectorCacheStats
    val cliRouter: VirtualCliRouter = connectorCoordinator.cliRouter
    val providers: StateFlow<List<ProviderConfig>> = providerCoordinator.providers
    val webProviders: StateFlow<List<WebProviderConfig>> = providerCoordinator.webProviders
    val connectorConfigs: StateFlow<Map<ConnectorId, ConnectorConfig>> = connectorAuthCoordinator.connectorConfigs
    val conversations: StateFlow<List<Conversation>> = conversationCoordinator.conversations
    val settings: StateFlow<AppSettings> = providerCoordinator.settings
    val usageEvents: StateFlow<List<UsageEvent>> = usageCoordinator.usageEvents
    val agentSettings: StateFlow<AgentSettings> = agentCoordinator.agentSettings
    val agentTasks: StateFlow<List<AgentTask>> = agentCoordinator.agentTasks
    val agentTaskRunLogs: StateFlow<List<AgentTaskRunLog>> = agentCoordinator.agentTaskRunLogs

    init {
        conversationCoordinator.persistInitialNormalizationIfNeeded()
        providerCoordinator.migrateWorkspaceDefaultIfNeeded()
        usageCoordinator.backfillUsageIfNeeded()
    }

    /** Waits until all queued async persistence writes have completed (useful for tests/shutdown). */
    suspend fun flushPersistence() = persistence.flush(::flushConversationsIfDirty)

    /** Schedules an async save if throttled conversation updates haven't been flushed yet (e.g. onStop). */
    fun flushConversationsIfDirty() = conversationCoordinator.flushConversationsIfDirty()

    // Providers, Web Providers & Settings
    fun upsertProvider(provider: ProviderConfig) = providerCoordinator.upsertProvider(provider)
    fun deleteProvider(providerId: String) = providerCoordinator.deleteProvider(providerId)
    fun upsertWebProvider(config: WebProviderConfig, activate: Boolean? = null) = providerCoordinator.upsertWebProvider(config, activate)
    fun deleteWebProvider(id: String) = providerCoordinator.deleteWebProvider(id)
    fun setActiveWebProvider(id: String?) = providerCoordinator.setActiveWebProvider(id)
    fun activeWebProvider(): WebProviderConfig? = providerCoordinator.activeWebProvider()
    suspend fun testWebSearch(config: WebProviderConfig, query: String = "DeepSeek API"): Result<WebSearchResponse> = providerCoordinator.testWebSearch(config, query)
    suspend fun testWebFetch(config: WebProviderConfig, url: String = "https://example.com"): Result<WebFetchResponse> = providerCoordinator.testWebFetch(config, url)
    internal fun webToolClientForAgent(): WebToolClient = providerCoordinator.webToolClient
    fun effectiveSupportsTools(provider: ProviderConfig, model: ModelConfig): Boolean = providerCoordinator.effectiveSupportsTools(provider, model)
    fun updateSettings(transform: (AppSettings) -> AppSettings) = providerCoordinator.updateSettings(transform)
    fun lookupCapabilities(modelId: String, providerBaseUrl: String? = null, providerName: String? = null): ModelCapabilities? = providerCoordinator.lookupCapabilities(modelId, providerBaseUrl, providerName)
    suspend fun fetchModels(provider: ProviderConfig): Result<List<DiscoveredModel>> = providerCoordinator.fetchModels(provider)
    suspend fun testModel(provider: ProviderConfig, model: ModelConfig, timeoutMs: Long = 30_000L): Result<ModelTestResult> = providerCoordinator.testModel(provider, model, timeoutMs)
    fun shouldAutoRefreshModelRegistry(): Boolean = providerCoordinator.shouldAutoRefreshModelRegistry()
    suspend fun refreshModelRegistry(): Result<Int> = providerCoordinator.refreshModelRegistry()
    fun shouldAutoCheckAppUpdate(nowMs: Long = System.currentTimeMillis()): Boolean = providerCoordinator.shouldAutoCheckAppUpdate(nowMs)
    suspend fun checkAppUpdate(currentVersion: String, nowMs: Long = System.currentTimeMillis()): Result<AppUpdateCheckResult> = providerCoordinator.checkAppUpdate(currentVersion, nowMs)
    fun markUpdatePromptShown(version: String) = providerCoordinator.markUpdatePromptShown(version)
    fun setAutoCheckUpdatesEnabled(enabled: Boolean) = providerCoordinator.setAutoCheckUpdatesEnabled(enabled)
    fun availableAppUpdate(currentVersion: String): AppReleaseInfo? = providerCoordinator.availableAppUpdate(currentVersion)
    fun findModel(providerId: String?, modelId: String?): Pair<ProviderConfig, ModelConfig>? = providerCoordinator.findModel(providerId, modelId)

    // Tool Execution & LLM Streaming
    suspend fun executeBuiltInTool(
        invocation: ToolCallInvocation,
        enabledTools: Set<BuiltInToolId> = emptySet(),
        enabledConnectors: Set<ConnectorId> = emptySet(),
        conversationId: String? = null,
        conversationTitle: String? = null,
        onProgress: ((String) -> Unit)? = null,
    ): ExecutedToolResult = toolExecutor.execute(
        ToolExecutionRequest(
            invocation = invocation,
            activeWebProvider = activeWebProvider(),
            defaultUserAgent = settings.value.defaultUserAgent,
            enabledTools = enabledTools,
            enabledConnectors = enabledConnectors,
            connectorContextFor = ::connectorContextFor,
            quickJsConfig = settings.value.quickJsConfig,
            curlConfig = settings.value.curlConfig,
            conversationId = conversationId,
            workspaceFs = if (BuiltInToolId.WORKSPACE in enabledTools) workspaceStorage.workspaceFsFor(conversationId) else null,
            agentCliRuntime = if (conversationId == Conversation.RHO_AGENT_ID) agentCoordinator.agentCliRuntime else null,
            secretResolver = if (conversationId == Conversation.RHO_AGENT_ID) ::resolveAgentSecret else null,
            onProgress = onProgress,
            onWebUsageRecorded = { kind, webProvider, source ->
                recordWebUsage(kind, webProvider, conversationId, conversationTitle, source)
            },
        ),
    )

    fun streamReply(
        conversation: Conversation,
        provider: ProviderConfig,
        model: ModelConfig,
        messages: List<ChatMessage> = conversation.activeMessages(),
        options: StreamReplyOptions = StreamReplyOptions(),
    ): Flow<LlmStreamEvent> = providerCoordinator.streamReply(
        conversation = conversation,
        provider = provider,
        model = model,
        messages = messages,
        options = options,
        defaultToolImageResolver = ::loadToolImageAttachment,
    )

    // Connectors, Device, MCP & Cache
    fun beginCoolapkVerification() = connectorAuthCoordinator.beginCoolapkVerification()
    fun dismissCoolapkVerificationRequest() = connectorAuthCoordinator.dismissCoolapkVerificationRequest()
    fun finishCoolapkVerification() = connectorAuthCoordinator.finishCoolapkVerification()
    fun resolveDevicePrompt(promptId: String, accepted: Boolean, alwaysAllow: Boolean = false) = connectorCoordinator.resolveDevicePrompt(promptId, accepted, alwaysAllow)
    fun setDeviceApprovalScopeAllowed(scope: String, allowed: Boolean) = connectorCoordinator.setDeviceApprovalScopeAllowed(scope, allowed)
    fun clearAutoApprovedDeviceScopes() = connectorCoordinator.clearAutoApprovedDeviceScopes()
    fun listDeviceReminders(): List<ScheduledReminder> = connectorCoordinator.listDeviceReminders()
    fun cancelDeviceReminder(id: String): Result<Boolean> = connectorCoordinator.cancelDeviceReminder(id)
    fun devicePermissionStatuses(): List<DevicePermissionStatus> = connectorCoordinator.devicePermissionStatuses()
    fun isDevicePermissionGranted(permission: DeviceOsPermission): Boolean = connectorCoordinator.isDevicePermissionGranted(permission)
    fun openExactAlarmSettings() = connectorCoordinator.openExactAlarmSettings()
    fun openAppPermissionSettings() = connectorCoordinator.openAppPermissionSettings()
    fun permissionsForConnector(id: ConnectorId): List<ConnectorPermission> = connectorCoordinator.permissionsForConnector(id)
    fun connectorHowItWorksText(id: ConnectorId): String = connectorCoordinator.connectorHowItWorksText(id)
    fun connectorContextFor(id: ConnectorId): ConnectorExecutionContext = connectorCoordinator.connectorContextFor(id)
    fun setConnectorCacheEnabled(enabled: Boolean) = connectorCoordinator.setConnectorCacheEnabled(enabled)
    suspend fun refreshConnectorCacheStats(): ConnectorCacheStats = connectorCoordinator.refreshConnectorCacheStats()
    suspend fun clearConnectorCache() = connectorCoordinator.clearConnectorCache()
    suspend fun invalidateConnectorCache(id: ConnectorId) = connectorCoordinator.invalidateConnectorCache(id)
    fun toggleConnectorPermission(id: ConnectorId, permissionId: String) = connectorCoordinator.toggleConnectorPermission(id, permissionId)
    fun setConnectorPermissions(id: ConnectorId, permissionIds: Collection<String>, enabled: Boolean) = connectorCoordinator.setConnectorPermissions(id, permissionIds, enabled)
    fun getBiliCredential(): BiliCredential? = connectorAuthCoordinator.getBiliCredential()
    suspend fun generateBiliQrLogin(): Result<BiliQrLoginSession> = connectorAuthCoordinator.generateBiliQrLogin()
    suspend fun pollBiliQrLogin(qrcodeKey: String): BiliQrPollResult = connectorAuthCoordinator.pollBiliQrLogin(qrcodeKey)
    suspend fun loginBiliByPassword(username: String, password: String, captcha: BiliGeetestResult? = null): BiliPasswordLoginOutcome = connectorAuthCoordinator.loginBiliByPassword(username, password, captcha)
    suspend fun sendBiliSmsCode(cid: Int, tel: String, captcha: BiliGeetestResult? = null): BiliSendSmsOutcome = connectorAuthCoordinator.sendBiliSmsCode(cid, tel, captcha)
    suspend fun loginBiliBySms(cid: Int, tel: String, smsCode: String, captchaKey: String): BiliSmsLoginOutcome = connectorAuthCoordinator.loginBiliBySms(cid, tel, smsCode, captchaKey)
    suspend fun preCaptureBiliGeetest(): Result<BiliGeetestChallenge> = connectorAuthCoordinator.preCaptureBiliGeetest()
    suspend fun sendBiliRiskSmsCode(session: BiliRiskVerifySession, captcha: BiliGeetestResult): Result<String> = connectorAuthCoordinator.sendBiliRiskSmsCode(session, captcha)
    suspend fun verifyBiliRiskSmsAndLogin(session: BiliRiskVerifySession, smsCode: String, captchaKey: String): Result<BiliCredential> = connectorAuthCoordinator.verifyBiliRiskSmsAndLogin(session, smsCode, captchaKey)
    suspend fun saveBiliCredential(credential: BiliCredential): Result<BiliNavInfo> = connectorAuthCoordinator.saveBiliCredential(credential)
    suspend fun refreshBiliCookieIfNeeded(force: Boolean = false): BiliCookieRefreshOutcome = connectorAuthCoordinator.refreshBiliCookieIfNeeded(force)
    suspend fun saveDoubanCookie(rawCookie: String): Result<String> = connectorAuthCoordinator.saveDoubanCookie(rawCookie)
    suspend fun saveHupuCookie(cookie: String): Result<String> = connectorAuthCoordinator.saveHupuCookie(cookie)
    suspend fun saveWeiboCookie(cookie: String): Result<String> = connectorAuthCoordinator.saveWeiboCookie(cookie)
    suspend fun saveZhihuCookie(cookie: String): Result<String> = connectorAuthCoordinator.saveZhihuCookie(cookie)
    suspend fun saveTiebaCookie(cookie: String): Result<String> = connectorAuthCoordinator.saveTiebaCookie(cookie)
    suspend fun saveCoolapkCookie(cookie: String): Result<String> = connectorAuthCoordinator.saveCoolapkCookie(cookie)
    suspend fun prepareCoolapkVerification(): Result<CoolapkAccessChallenge?> = connectorAuthCoordinator.prepareCoolapkVerification()
    suspend fun completeCoolapkVerification(challenge: CoolapkAccessChallenge, validate: String): Result<Unit> = connectorAuthCoordinator.completeCoolapkVerification(challenge, validate)
    fun mcpSecretFor(serverId: String): McpServerSecret? = connectorCoordinator.mcpSecretFor(serverId)
    fun saveMcpServer(config: McpServerConfig, secret: McpServerSecret?) = connectorCoordinator.saveMcpServer(config, secret)
    fun deleteMcpServer(serverId: String) = connectorCoordinator.deleteMcpServer(serverId)
    fun toggleMcpServer(serverId: String, enabled: Boolean) = connectorCoordinator.toggleMcpServer(serverId, enabled)
    fun toggleMcpTool(serverId: String, toolName: String, enabled: Boolean) = connectorCoordinator.toggleMcpTool(serverId, toolName, enabled)
    suspend fun testMcpServer(server: McpServerConfig, secret: McpServerSecret?): Result<List<McpToolInfo>> = connectorCoordinator.testMcpServer(server, secret)
    fun logoutConnector(id: ConnectorId) = connectorAuthCoordinator.logoutConnector(id)

    // System Prompt Composition
    fun buildConnectorSystemPrompt(enabledConnectors: Set<ConnectorId>, workspaceEnabled: Boolean = false, httpEnabled: Boolean = false, webSubcommands: List<String> = emptyList(), agentCliEnabled: Boolean = false): String = promptComposer.buildConnectorSystemPrompt(enabledConnectors, workspaceEnabled, httpEnabled, webSubcommands, agentCliEnabled)
    fun buildInjectedSystemPromptSections(enabledTools: Set<BuiltInToolId>, enabledConnectors: Set<ConnectorId>, includeToolsPrompts: Boolean = true, isRhoAgent: Boolean = false): List<InjectedSystemPromptSection> = promptComposer.buildInjectedSystemPromptSections(enabledTools, enabledConnectors, includeToolsPrompts, isRhoAgent)
    fun composeEffectiveSystemPrompt(conversationSystemPrompt: String, enabledTools: Set<BuiltInToolId>, enabledConnectors: Set<ConnectorId>, includeToolsPrompts: Boolean = true, isRhoAgent: Boolean = false): String = promptComposer.composeEffectiveSystemPrompt(conversationSystemPrompt, enabledTools, enabledConnectors, includeToolsPrompts, isRhoAgent)
    fun computePromptFingerprint(effectiveSystemPrompt: String): String = promptComposer.computePromptFingerprint(effectiveSystemPrompt)

    // Rho Agent Data
    fun ensureRhoAgentConversation(): Conversation = agentCoordinator.ensureRhoAgentConversation()
    fun updateAgentSettings(transform: (AgentSettings) -> AgentSettings) = agentCoordinator.updateAgentSettings(transform)
    fun saveAgentSecret(rawName: String, secretValue: String?, allowedHosts: List<String>): Result<AgentSecretMeta> = agentCoordinator.saveAgentSecret(rawName, secretValue, allowedHosts)
    fun deleteAgentSecret(name: String) = agentCoordinator.deleteAgentSecret(name)
    fun resolveAgentSecret(name: String, targetHost: String): String? = agentCoordinator.resolveAgentSecret(name, targetHost)
    fun clearUnreadProactiveCount() = agentCoordinator.clearUnreadProactiveCount()
    fun upsertAgentTask(task: AgentTask): AgentTask = agentCoordinator.upsertAgentTask(task)
    fun deleteAgentTask(taskId: String): Boolean = agentCoordinator.deleteAgentTask(taskId)
    fun appendAgentTaskRunLog(log: AgentTaskRunLog) = agentCoordinator.appendAgentTaskRunLog(log)
    fun appendProactiveAgentMessage(message: ChatMessage) = agentCoordinator.appendProactiveAgentMessage(message)
    fun resolveAgentBackgroundModel(): Pair<ProviderConfig, ModelConfig>? = agentCoordinator.resolveAgentBackgroundModel()
    suspend fun compactRhoAgentConversation(providerOverride: ProviderConfig? = null, modelOverride: ModelConfig? = null, mode: CompactionMode = CompactionMode.FULL_MEMORY): Result<CompactionOutcome> = agentCoordinator.compactRhoAgentConversation(providerOverride, modelOverride, mode)

    // Conversations, Workspaces, Attachments & Storage
    fun upsertConversation(conversation: Conversation, persist: Boolean = true) = conversationCoordinator.upsertConversation(conversation, persist)
    fun deleteConversation(conversationId: String) = conversationCoordinator.deleteConversation(conversationId)
    fun loadToolImageAttachment(ref: ToolImageRef): ToolImageAttachment? = conversationCoordinator.loadToolImageAttachment(ref)
    fun workspaceDirFor(conversationId: String?): File = conversationCoordinator.workspaceDirFor(conversationId)
    fun workspaceFsFor(conversationId: String?): WorkspaceFs = conversationCoordinator.workspaceFsFor(conversationId)
    fun listWorkspaceFiles(conversationId: String?): List<WorkspaceFileInfo> = conversationCoordinator.listWorkspaceFiles(conversationId)
    fun workspaceUsage(conversationId: String?): WorkspaceUsageStats = conversationCoordinator.workspaceUsage(conversationId)
    fun deleteWorkspaceFile(conversationId: String?, relativePath: String): Boolean = conversationCoordinator.deleteWorkspaceFile(conversationId, relativePath)
    fun clearConversationWorkspace(conversationId: String): Int = conversationCoordinator.clearConversationWorkspace(conversationId)
    fun clearConversationToolImages(conversationId: String) = conversationCoordinator.clearConversationToolImages(conversationId)
    fun scanStorageUsage(appCacheDir: File? = null): StorageUsageSnapshot = conversationCoordinator.scanStorageUsage(appCacheDir)
    fun scanConversationStorage(conversationId: String): ConversationStorageItem = conversationCoordinator.scanConversationStorage(conversationId)
    fun pruneOrphanStorageDirs(): OrphanPruneResult = conversationCoordinator.pruneOrphanStorageDirs()
    fun probePdfPageCount(pdfFile: File): Int? = conversationCoordinator.probePdfPageCount(pdfFile)
    fun saveWorkspaceUploadBytes(scopeId: String?, bytes: ByteArray, modality: Modality, displayName: String, mimeType: String, width: Int? = null, height: Int? = null, lineCount: Int? = null, pageCount: Int? = null, durationMs: Long? = null): Attachment? = conversationCoordinator.saveWorkspaceUploadBytes(scopeId, bytes, modality, displayName, mimeType, width, height, lineCount, pageCount, durationMs)
    fun saveUserAttachmentBytes(scopeId: String?, bytes: ByteArray, modality: Modality, displayName: String, mimeType: String): Attachment? = conversationCoordinator.saveUserAttachmentBytes(scopeId, bytes, modality, displayName, mimeType)
    fun promoteDraftAttachments(conversationId: String, attachments: List<Attachment>): List<Attachment> = conversationCoordinator.promoteDraftAttachments(conversationId, attachments)
    fun readStoredAttachmentBytes(path: String): ByteArray? = conversationCoordinator.readStoredAttachmentBytes(path)
    fun readStoredAttachmentText(path: String): String? = conversationCoordinator.readStoredAttachmentText(path)

    // Backup & Restore
    fun exportBackupJson(): String = backupCoordinator.exportBackupJson()
    fun exportBackupArchive(outputStream: OutputStream): BackupExportStats = backupCoordinator.exportBackupArchive(outputStream)
    fun stageImportBackup(inputStream: InputStream, stageDir: File): Result<StagedBackup> = backupCoordinator.stageImportBackup(inputStream, stageDir)
    fun discardStagedBackup(staged: StagedBackup?) = backupCoordinator.discardStagedBackup(staged)
    fun applyStagedBackup(staged: StagedBackup, mode: BackupImportMode = BackupImportMode.MERGE): BackupImportSummary = backupCoordinator.applyStagedBackup(staged, mode)
    fun parseBackupJson(rawJson: String): Result<RhoBackupData> = backupCoordinator.parseBackupJson(rawJson)
    fun importBackup(backup: RhoBackupData, mode: BackupImportMode = BackupImportMode.MERGE): BackupImportSummary = backupCoordinator.importBackup(backup, mode)

    // Usage & Pricing
    fun resolveModelPricing(provider: ProviderConfig, model: ModelConfig): ModelPricing? = usageCoordinator.resolveModelPricing(provider, model)
    fun resolveMessageModelPricing(provider: ProviderConfig?, modelId: String?): ModelPricing? = usageCoordinator.resolveMessageModelPricing(provider, modelId)
    fun resolveWebProviderPricing(provider: WebProviderConfig): WebProviderPricing? = usageCoordinator.resolveWebProviderPricing(provider)
    fun recordLlmUsage(conversationId: String?, conversationTitle: String?, provider: ProviderConfig, model: ModelConfig, usage: TokenUsage, source: String = UsageEvent.SOURCE_CHAT) = usageCoordinator.recordLlmUsage(conversationId, conversationTitle, provider, model, usage, source)
    fun recordWebUsage(kind: UsageEventKind, provider: WebProviderConfig, conversationId: String?, conversationTitle: String?, source: String = UsageEvent.SOURCE_CHAT) = usageCoordinator.recordWebUsage(kind, provider, conversationId, conversationTitle, source)
    fun updateModelPricing(providerId: String, modelId: String, pricing: ModelPricing?) = providerCoordinator.updateModelPricing(providerId, modelId, pricing)
    fun updateWebProviderPricing(webProviderId: String, pricing: WebProviderPricing?) = providerCoordinator.updateWebProviderPricing(webProviderId, pricing)
    fun updateUsageDisplaySettings(convertToCny: Boolean, usdToCnyRate: Double) = providerCoordinator.updateUsageDisplaySettings(convertToCny, usdToCnyRate)
    fun clearUsageLedger() = usageCoordinator.clearUsageLedger()
}
