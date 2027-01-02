package app.rho.core.data

import app.rho.core.model.AgentBackgroundScope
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
import app.rho.core.model.ContentBlock
import app.rho.core.model.Conversation
import app.rho.core.model.LlmProtocolType
import app.rho.core.model.McpSecretsBundle
import app.rho.core.model.McpServerConfig
import app.rho.core.model.McpServerSecret
import app.rho.core.model.McpToolInfo
import app.rho.core.model.MessageRole
import app.rho.core.model.Modality
import app.rho.core.model.ModelCapabilities
import app.rho.core.model.ModelConfig
import app.rho.core.model.ModelPricing
import app.rho.core.model.ProviderConfig
import app.rho.core.model.RhoBackupData
import app.rho.core.model.TokenUsage
import app.rho.core.model.ToolDefinition
import app.rho.core.model.ToolImageRef
import app.rho.core.model.UsageEvent
import app.rho.core.model.UsageEventKind
import app.rho.core.model.WebFetchResponse
import app.rho.core.model.WebProviderConfig
import app.rho.core.model.WebProviderPricing
import app.rho.core.model.WebSearchResponse
import app.rho.core.protocol.agent.AgentCliRuntime
import app.rho.core.protocol.llm.AttachmentDataUrlResolver
import app.rho.core.protocol.llm.AttachmentTextResolver
import app.rho.core.protocol.llm.ToolImageResolver
import app.rho.core.protocol.connectors.bili.BiliApiClient
import app.rho.core.protocol.connectors.bili.BiliAppLoginClient
import app.rho.core.protocol.connectors.bili.BiliAuthClient
import app.rho.core.protocol.connectors.bili.BiliConnector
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
import app.rho.core.protocol.cli.ConnectorExecutionContext
import app.rho.core.protocol.llm.DiscoveredModel
import app.rho.core.protocol.connectors.douban.DoubanApiClient
import app.rho.core.protocol.connectors.douban.DoubanConnector
import app.rho.core.protocol.connectors.douban.DoubanCredential
import app.rho.core.protocol.connectors.hupu.HupuApiClient
import app.rho.core.protocol.connectors.hupu.HupuConnector
import app.rho.core.protocol.connectors.coolapk.CoolapkCredential
import app.rho.core.protocol.connectors.coolapk.CoolapkAccessChallenge
import app.rho.core.protocol.connectors.device.DeviceConnector
import app.rho.core.protocol.connectors.device.DeviceDriver
import app.rho.core.protocol.connectors.device.DeviceInteractionGate
import app.rho.core.protocol.connectors.device.DeviceOsPermission
import app.rho.core.protocol.connectors.device.DevicePermissionStatus
import app.rho.core.protocol.connectors.device.ScheduledReminder
import app.rho.core.protocol.connectors.device.UnavailableDeviceDriver
import app.rho.core.protocol.connectors.weibo.WeiboApiClient
import app.rho.core.protocol.connectors.weibo.WeiboConnector
import app.rho.core.protocol.connectors.ths.ThsApiClient
import app.rho.core.protocol.connectors.ths.ThsConnector
import app.rho.core.protocol.tools.ImageCompressor
import app.rho.core.protocol.tools.ImageReader
import app.rho.core.protocol.tools.ImageToolDriver
import app.rho.core.protocol.mcp.McpClient
import app.rho.core.protocol.mcp.McpConnector
import app.rho.core.protocol.update.GitHubReleaseClient
import app.rho.core.protocol.llm.LlmChatRequest
import app.rho.core.protocol.llm.LlmHttpClientFactory
import app.rho.core.protocol.llm.LlmProtocolAdapter
import app.rho.core.protocol.llm.LlmStreamEvent
import app.rho.core.protocol.llm.ModelsFetcher
import app.rho.core.protocol.llm.OpenAiChatAdapter
import app.rho.core.protocol.llm.OpenAiResponsesAdapter
import app.rho.shell.core.OkHttpTransport
import app.rho.core.protocol.tools.PdfToolDriver
import app.rho.core.protocol.agent.ProbeDryRunResult
import app.rho.core.protocol.agent.RhoAgentPrompt
import app.rho.core.protocol.llm.ToolCallExecutionResult
import app.rho.core.protocol.llm.ToolCallInvocation
import app.rho.core.protocol.llm.ToolImageAttachment
import app.rho.core.protocol.llm.ToolLoopExchange
import app.rho.core.protocol.cli.VirtualCliRouter
import app.rho.core.protocol.connectors.web.WebToolClient
import app.rho.core.protocol.workspace.WorkspaceFileInfo
import app.rho.core.protocol.workspace.WorkspaceFs
import app.rho.core.protocol.workspace.WorkspaceUsageStats
import app.rho.core.protocol.agent.buildRhoInfoSystemPromptSection
import app.rho.core.protocol.widget.buildWidgetSystemPromptSection
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

data class ModelTestResult(
    val modelId: String,
    val replyPreview: String,
    val durationMs: Long,
    val usage: TokenUsage? = null,
    val fellBackToStateless: Boolean = false,
)

data class ExecutedToolResult(
    val protocolResult: ToolCallExecutionResult,
    val isError: Boolean,
    val displayResult: String,
    val persistedImages: List<ToolImageRef> = emptyList(),
)

data class InjectedSystemPromptSection(
    val id: String,
    val title: String,
    val sourceHint: String,
    val enabled: Boolean,
    val content: String,
    val locked: Boolean = false,
)

data class StreamReplyOptions(
    val attachmentDataUrlResolver: AttachmentDataUrlResolver = { null },
    val attachmentTextResolver: AttachmentTextResolver = { null },
    val toolImageResolver: ToolImageResolver? = null,
    val tools: List<ToolDefinition> = emptyList(),
    val toolExchanges: List<ToolLoopExchange> = emptyList(),
    val systemPromptOverride: String? = null,
    val systemPromptFingerprint: String? = null,
    val previousResponseIdOverride: String? = null,
    val forceStateless: Boolean = false,
    val workspaceEnabled: Boolean = false,
    val readImageEnabled: Boolean = false,
)

/**
 * Central application repository coordinating persistence, protocol adapters, metadata lookup,
 * built-in tool execution, and connectivity probes.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RhoRepository(
    private val dataDir: File,
    httpClient: OkHttpClient = LlmHttpClientFactory.create(),
    private val credentialStore: ConnectorCredentialStore = InMemoryConnectorCredentialStore(),
    persistDispatcher: CoroutineDispatcher? = null,
    imageCompressor: ImageCompressor? = null,
    private val imageDriver: ImageToolDriver? = null,
    private val pdfDriver: PdfToolDriver? = null,
    private val deviceDriver: DeviceDriver? = null,
    private val cacheDir: File = File(dataDir, "connector_cache"),
    deferModelCache: Boolean = false,
    releaseClient: GitHubReleaseClient? = null,
) {
    private val store = JsonStore(dataDir)
    private val serializedPersistDispatcher: CoroutineDispatcher? = persistDispatcher?.limitedParallelism(1)
    private val persistScope: CoroutineScope? = serializedPersistDispatcher?.let { CoroutineScope(SupervisorJob() + it) }
    private val providersSavePending = AtomicBoolean(false)
    private val webProvidersSavePending = AtomicBoolean(false)
    private val connectorsSavePending = AtomicBoolean(false)
    private val mcpServersSavePending = AtomicBoolean(false)
    private val conversationsSavePending = AtomicBoolean(false)
    private val conversationsDirty = AtomicBoolean(false)
    private val settingsSavePending = AtomicBoolean(false)
    private val usageLedgerSavePending = AtomicBoolean(false)
    private val agentSettingsSavePending = AtomicBoolean(false)
    private val agentTasksSavePending = AtomicBoolean(false)
    private val agentRunLogsSavePending = AtomicBoolean(false)
    private val standardHttpClient: OkHttpClient = LlmHttpClientFactory.createStandard(httpClient)

    val modelRegistry = ModelRegistry(
        cacheFile = File(dataDir, "models_dev_cache.json"),
        deferCache = deferModelCache,
        httpClient = standardHttpClient,
    )
    private val modelsFetcher = ModelsFetcher(standardHttpClient)
    private val githubReleaseClient = releaseClient ?: GitHubReleaseClient(standardHttpClient)
    private val chatAdapter = OpenAiChatAdapter(httpClient)
    private val responsesAdapter = OpenAiResponsesAdapter(httpClient)
    private val webToolClient = WebToolClient(standardHttpClient)
    private val biliAuthClient = BiliAuthClient(standardHttpClient)
    private val biliAppLoginClient = BiliAppLoginClient(standardHttpClient)
    private val biliApiClient = BiliApiClient(standardHttpClient, authClient = biliAuthClient)
    private val biliConnector = BiliConnector(biliApiClient)
    private val doubanApiClient = DoubanApiClient(standardHttpClient)
    private val doubanConnector = DoubanConnector(doubanApiClient)
    private val hupuApiClient = HupuApiClient(standardHttpClient)
    private val hupuConnector = HupuConnector(hupuApiClient)
    private val weiboApiClient = WeiboApiClient(standardHttpClient)
    private val weiboConnector = WeiboConnector(weiboApiClient)
    private val thsConnector = ThsConnector(ThsApiClient(standardHttpClient))
    private val communityConnectors = CommunityConnectorServices(standardHttpClient, credentialStore) { _settings.value.defaultUserAgent }
    val coolapkVerificationRequested = communityConnectors.verificationGate.requested
    fun beginCoolapkVerification() = communityConnectors.verificationGate.begin()
    fun dismissCoolapkVerificationRequest() = communityConnectors.verificationGate.dismiss()
    fun finishCoolapkVerification() = communityConnectors.verificationGate.finish()
    private val mcpClient = McpClient(standardHttpClient)
    private val _mcpServers = MutableStateFlow(store.loadMcpServers())
    val mcpServers: StateFlow<List<McpServerConfig>> = _mcpServers.asStateFlow()
    private val mcpConnector = McpConnector(
        mcpClient = mcpClient,
        serversProvider = { _mcpServers.value },
        secretProvider = ::mcpSecretFor,
    )
    private val deviceInteractionGate = DeviceInteractionGate(
        isScopeAutoApproved = { scope -> scope in _settings.value.autoApprovedDeviceScopes },
        onScopeAutoApproved = { scope ->
            updateSettings { it.copy(autoApprovedDeviceScopes = it.autoApprovedDeviceScopes + scope) }
        },
    )
    private val activeDeviceDriver: DeviceDriver = deviceDriver ?: UnavailableDeviceDriver
    private val deviceConnector = DeviceConnector(
        driver = activeDeviceDriver,
        interactionGate = deviceInteractionGate,
    )
    val devicePendingPrompt = deviceInteractionGate.currentPrompt
    fun resolveDevicePrompt(promptId: String, accepted: Boolean, alwaysAllow: Boolean = false) =
        deviceInteractionGate.resolve(promptId, accepted, alwaysAllow)

    fun setDeviceApprovalScopeAllowed(scope: String, allowed: Boolean) {
        updateSettings { current ->
            val next = if (allowed) {
                current.autoApprovedDeviceScopes + scope
            } else {
                current.autoApprovedDeviceScopes - scope
            }
            current.copy(autoApprovedDeviceScopes = next)
        }
    }

    fun clearAutoApprovedDeviceScopes() {
        updateSettings { it.copy(autoApprovedDeviceScopes = emptySet()) }
    }

    fun listDeviceReminders(): List<ScheduledReminder> =
        activeDeviceDriver.listReminders().sortedBy { it.triggerAtEpochMs }

    fun cancelDeviceReminder(id: String): Result<Boolean> =
        activeDeviceDriver.cancelReminder(id)
    fun devicePermissionStatuses(): List<DevicePermissionStatus> = activeDeviceDriver.permissionStatuses()
    fun isDevicePermissionGranted(permission: DeviceOsPermission): Boolean = activeDeviceDriver.isGranted(permission)
    fun openExactAlarmSettings() = activeDeviceDriver.openExactAlarmSettings()
    fun openAppPermissionSettings() = activeDeviceDriver.openAppPermissionSettings()
    private val biliRefreshMutex = Mutex()
    private val imageReader = ImageReader(
        standardHttpClient,
        compressor = imageCompressor,
        imageDriver = imageDriver,
    )
    private val toolImagesDir = File(dataDir, "tool_images")
    private val userAttachmentsDir = File(dataDir, "attachments")
    private val workspacesDir = File(dataDir, "workspaces")
    private val toolImageStorage = ToolImageStorage(toolImagesDir)
    private val userAttachmentStorage = UserAttachmentStorage(userAttachmentsDir)
    val workspaceStorage = SessionWorkspaceStorage(
        rootDir = workspacesDir,
        configProvider = { _settings.value.workspaceConfig },
    )
    val agentMemoryStore = AgentMemoryStore(workspaceStorage)
    val agentCompactionService = AgentCompactionService(
        memoryStore = agentMemoryStore,
        adapterFor = ::adapterFor,
        defaultUserAgentProvider = { _settings.value.defaultUserAgent },
    )
    val agentTaskExecutor = AgentTaskExecutor(repository = this)

    /** Optional hook invoked whenever agent tasks or check-in settings change so Android schedulers resync. */
    @Volatile
    var onAgentScheduleChanged: (() -> Unit)? = null

    /** Set by foreground UI to avoid incrementing unread proactive badge when user is already viewing rho agent. */
    @Volatile
    var isRhoAgentActiveInForeground: Boolean = false

    private val agentCliRuntime = object : AgentCliRuntime {
        override fun listTasks(): List<AgentTask> = _agentTasks.value
        override fun getTask(id: String): AgentTask? = _agentTasks.value.firstOrNull { it.id == id }
        override fun createTask(task: AgentTask): AgentTask = upsertAgentTask(task)
        override fun updateTask(task: AgentTask): AgentTask = upsertAgentTask(task)
        override fun deleteTask(id: String): Boolean = deleteAgentTask(id)
        override fun getAgentSettings(): AgentSettings = _agentSettings.value
        override suspend fun dryRunProbe(script: String, stateJson: String?): ProbeDryRunResult =
            agentTaskExecutor.dryRunProbe(script, stateJson)

        override suspend fun requestBackgroundScopeApproval(
            taskName: String,
            scopes: Set<AgentBackgroundScope>,
        ): Boolean {
            if (scopes.isEmpty()) return true
            val scopeLabels = scopes.joinToString("、") { "${it.label}（单次上限 ${it.maxPerRun} 条）" }
            return deviceInteractionGate.requestActionApproval(
                title = "授权后台自动写入",
                summary = "允许任务「$taskName」在后台触发时无需再次弹窗直接执行：$scopeLabels",
                details = listOf(
                    "任务" to taskName,
                    "授权范围" to scopeLabels,
                    "安全限制" to "仅限新增，禁止删除/修改已有数据与跨应用跳转",
                ),
                confirmLabel = "允许授权",
            )
        }
    }
    private val connectorCommandCache = PersistentConnectorCache(
        cacheDir = cacheDir,
        ioDispatcher = persistDispatcher ?: Dispatchers.IO,
    )
    val connectorCacheStats: StateFlow<ConnectorCacheStats> = connectorCommandCache.stats
    val cliRouter = VirtualCliRouter(
        connectors = listOf(biliConnector, doubanConnector, hupuConnector, weiboConnector, thsConnector) + communityConnectors.connectors + listOf(mcpConnector, deviceConnector),
        commandCache = connectorCommandCache,
        cacheEnabledProvider = { _settings.value.connectorCacheEnabled },
        pdfDriver = pdfDriver,
        imageDriver = imageDriver,
        httpTransport = OkHttpTransport(standardHttpClient),
    )
    private val toolExecutor = BuiltInToolExecutor(
        webToolClient = webToolClient,
        cliRouter = cliRouter,
        imageReader = imageReader,
        toolImageStorage = toolImageStorage,
        imageCompressor = imageCompressor,
    )
    private val connectivityTester = ModelConnectivityTester()

    private val _providers = MutableStateFlow(store.loadProviders())
    val providers: StateFlow<List<ProviderConfig>> = _providers.asStateFlow()

    private val _webProviders = MutableStateFlow(store.loadWebProviders())
    val webProviders: StateFlow<List<WebProviderConfig>> = _webProviders.asStateFlow()

    private val _connectorConfigs = MutableStateFlow(loadNormalizedConnectorConfigs())
    val connectorConfigs: StateFlow<Map<ConnectorId, ConnectorConfig>> = _connectorConfigs.asStateFlow()

    private val initialConversationsResult = loadNormalizedConversations()
    private val _conversations = MutableStateFlow(initialConversationsResult.first)
    val conversations: StateFlow<List<Conversation>> = _conversations.asStateFlow()

    private val _settings = MutableStateFlow(store.loadSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private val _usageEvents = MutableStateFlow(store.loadUsageLedger())
    val usageEvents: StateFlow<List<UsageEvent>> = _usageEvents.asStateFlow()

    private val _agentSettings = MutableStateFlow(store.loadAgentSettings())
    val agentSettings: StateFlow<AgentSettings> = _agentSettings.asStateFlow()

    private val _agentTasks = MutableStateFlow(store.loadAgentTasks())
    val agentTasks: StateFlow<List<AgentTask>> = _agentTasks.asStateFlow()

    private val _agentTaskRunLogs = MutableStateFlow(store.loadAgentRunLogs())
    val agentTaskRunLogs: StateFlow<List<AgentTaskRunLog>> = _agentTaskRunLogs.asStateFlow()

    init {
        if (initialConversationsResult.second) {
            schedulePersist(conversationsSavePending) { store.saveConversations(_conversations.value) }
        }
        migrateWorkspaceDefaultIfNeeded()
        backfillUsageIfNeeded()
    }

    private fun migrateWorkspaceDefaultIfNeeded() {
        val current = _settings.value
        if (current.workspaceDefaultMigrated) return
        val nextTools = current.defaultEnabledTools + BuiltInToolId.WORKSPACE
        _settings.value = current.copy(
            defaultEnabledTools = nextTools,
            workspaceDefaultMigrated = true,
        )
        schedulePersist(settingsSavePending) { store.saveSettings(_settings.value) }
    }

    private fun loadNormalizedConversations(): Pair<List<Conversation>, Boolean> {
        val loaded = store.loadConversations()
            .filter { !it.isEmpty || it.isRhoAgent }
            .sortedByDescending { it.updatedAt }
        var changed = false
        val normalized = loaded.map { conv ->
            var convChanged = false
            val nextNodes = LinkedHashMap<String, ChatMessage>(conv.nodes.size)
            conv.nodes.forEach { (id, msg) ->
                val fixed = msg.finalizeStaleStreamingState()
                if (fixed !== msg) convChanged = true
                nextNodes[id] = fixed
            }
            var nextConv = if (convChanged) conv.copy(nodes = nextNodes) else conv
            if (nextConv.isRhoAgent) {
                val enforcedTools = nextConv.enabledTools + BuiltInToolId.WORKSPACE
                if (nextConv.title != Conversation.RHO_AGENT_TITLE ||
                    !nextConv.isTitleCustom ||
                    enforcedTools != nextConv.enabledTools
                ) {
                    nextConv = nextConv.copy(
                        title = Conversation.RHO_AGENT_TITLE,
                        isTitleCustom = true,
                        enabledTools = enforcedTools,
                    )
                    convChanged = true
                }
            }
            if (convChanged) changed = true
            nextConv
        }
        return normalized to changed
    }

    private fun adapterFor(protocol: LlmProtocolType): LlmProtocolAdapter = when (protocol) {
        LlmProtocolType.OPENAI_CHAT -> chatAdapter
        LlmProtocolType.OPENAI_RESPONSES -> responsesAdapter
    }

    private fun schedulePersist(pendingFlag: AtomicBoolean, writeAction: () -> Unit) {
        val scope = persistScope
        if (scope == null) {
            writeAction()
            return
        }
        if (pendingFlag.compareAndSet(false, true)) {
            scope.launch {
                pendingFlag.set(false)
                writeAction()
            }
        }
    }

    /** Waits until all queued async persistence writes have completed (useful for tests/shutdown). */
    suspend fun flushPersistence() {
        flushConversationsIfDirty()
        val dispatcher = serializedPersistDispatcher ?: return
        withContext(dispatcher) { }
    }

    /** Schedules an async save if throttled conversation updates haven't been flushed yet (e.g. onStop). */
    fun flushConversationsIfDirty() {
        if (conversationsDirty.compareAndSet(true, false)) {
            schedulePersist(conversationsSavePending) { store.saveConversations(_conversations.value) }
        }
    }

    fun upsertProvider(provider: ProviderConfig) {
        _providers.update { list ->
            val next = list.toMutableList()
            val idx = next.indexOfFirst { it.id == provider.id }
            if (idx >= 0) next[idx] = provider else next.add(provider)
            next
        }
        schedulePersist(providersSavePending) { store.saveProviders(_providers.value) }
    }

    fun deleteProvider(providerId: String) {
        _providers.update { list ->
            list.filterNot { it.id == providerId }
        }
        schedulePersist(providersSavePending) { store.saveProviders(_providers.value) }
    }

    fun upsertWebProvider(config: WebProviderConfig, activate: Boolean? = null) {
        _webProviders.update { list ->
            val next = list.toMutableList()
            val idx = next.indexOfFirst { it.id == config.id }
            if (idx >= 0) next[idx] = config else next.add(config)
            next
        }
        schedulePersist(webProvidersSavePending) { store.saveWebProviders(_webProviders.value) }

        val currentActive = _settings.value.activeWebProviderId
        when {
            activate == true && config.isConfigured -> {
                updateSettings { it.copy(activeWebProviderId = config.id) }
            }
            activate == false && currentActive == config.id -> {
                updateSettings { it.copy(activeWebProviderId = null) }
            }
            activate == null && currentActive == null && config.isConfigured -> {
                updateSettings { it.copy(activeWebProviderId = config.id) }
            }
            currentActive == config.id && !config.isConfigured -> {
                updateSettings { it.copy(activeWebProviderId = null) }
            }
        }
    }

    fun deleteWebProvider(id: String) {
        _webProviders.update { list ->
            list.filterNot { it.id == id }
        }
        schedulePersist(webProvidersSavePending) { store.saveWebProviders(_webProviders.value) }
        if (_settings.value.activeWebProviderId == id) {
            updateSettings { it.copy(activeWebProviderId = null) }
        }
    }

    fun setActiveWebProvider(id: String?) {
        if (id == null) {
            updateSettings { it.copy(activeWebProviderId = null) }
            return
        }
        val target = _webProviders.value.firstOrNull { it.id == id && it.isConfigured } ?: return
        updateSettings { it.copy(activeWebProviderId = target.id) }
    }

    fun activeWebProvider(): WebProviderConfig? {
        val id = _settings.value.activeWebProviderId ?: return null
        return _webProviders.value.firstOrNull { it.id == id && it.isConfigured }
    }

    suspend fun testWebSearch(
        config: WebProviderConfig,
        query: String = "DeepSeek API",
    ): Result<WebSearchResponse> = webToolClient.search(
        config = config,
        query = query,
        count = 3,
        defaultUserAgent = _settings.value.defaultUserAgent,
    )

    suspend fun testWebFetch(
        config: WebProviderConfig,
        url: String = "https://example.com",
    ): Result<WebFetchResponse> = webToolClient.fetch(
        config = config,
        targetUrl = url,
        defaultUserAgent = _settings.value.defaultUserAgent,
    )

    internal fun webToolClientForAgent(): WebToolClient = webToolClient

    suspend fun executeBuiltInTool(
        invocation: ToolCallInvocation,
        enabledTools: Set<BuiltInToolId> = emptySet(),
        enabledConnectors: Set<ConnectorId> = emptySet(),
        conversationId: String? = null,
        conversationTitle: String? = null,
        onProgress: ((String) -> Unit)? = null,
    ): ExecutedToolResult =
        toolExecutor.execute(
            invocation = invocation,
            activeWebProvider = activeWebProvider(),
            defaultUserAgent = _settings.value.defaultUserAgent,
            enabledTools = enabledTools,
            enabledConnectors = enabledConnectors,
            connectorContextFor = ::connectorContextFor,
            quickJsConfig = _settings.value.quickJsConfig,
            curlConfig = _settings.value.curlConfig,
            conversationId = conversationId,
            workspaceFs = if (BuiltInToolId.WORKSPACE in enabledTools) workspaceStorage.workspaceFsFor(conversationId) else null,
            agentCliRuntime = if (conversationId == Conversation.RHO_AGENT_ID) agentCliRuntime else null,
            secretResolver = if (conversationId == Conversation.RHO_AGENT_ID) ::resolveAgentSecret else null,
            onProgress = onProgress,
            onWebUsageRecorded = { kind, webProvider, source ->
                recordWebUsage(
                    kind = kind,
                    provider = webProvider,
                    conversationId = conversationId,
                    conversationTitle = conversationTitle,
                    source = source,
                )
            },
        )

    fun permissionsForConnector(id: ConnectorId): List<ConnectorPermission> =
        cliRouter.connectorFor(id)?.permissions.orEmpty()

    fun connectorHowItWorksText(id: ConnectorId): String =
        cliRouter.connectorFor(id)?.howItWorksText().orEmpty()

    fun connectorContextFor(id: ConnectorId): ConnectorExecutionContext {
        val cfg = _connectorConfigs.value[id] ?: ConnectorConfig(id = id)
        val perms = permissionsForConnector(id)
        val rawSecret = credentialStore.getSecret(id)
        val hasSecret = hasConnectorSecret(id, rawSecret)
        val loggedIn = cfg.isLoggedIn && hasSecret
        val accountScope = if (loggedIn && !rawSecret.isNullOrBlank()) {
            "auth:${shortHash(rawSecret)}"
        } else {
            "anon"
        }
        return ConnectorExecutionContext(
            isLoggedIn = loggedIn,
            grantedPermissions = cfg.effectivePermissions(perms),
            defaultUserAgent = _settings.value.defaultUserAgent,
            cookieProvider = {
                when (id) {
                    ConnectorId.BILIBILI -> BiliCredential.decode(credentialStore.getSecret(id))?.cookie
                    ConnectorId.DOUBAN -> DoubanCredential.decode(credentialStore.getSecret(id))?.let {
                        it.effectiveCookie ?: it.effectiveAccessToken
                    }
                    ConnectorId.HUPU -> credentialStore.getSecret(id)
                    ConnectorId.WEIBO -> credentialStore.getSecret(id)
                    ConnectorId.ZHIHU, ConnectorId.TIEBA, ConnectorId.COOLAPK -> communityConnectors.cookieFor(id)
                    ConnectorId.TONGHUASHUN, ConnectorId.MCP, ConnectorId.DEVICE -> null
                }
            },
            beforeExecute = if (id == ConnectorId.BILIBILI) {
                { refreshBiliCookieIfNeeded(force = false) }
            } else {
                null
            },
            accountScope = accountScope,
        )
    }

    fun setConnectorCacheEnabled(enabled: Boolean) {
        updateSettings { it.copy(connectorCacheEnabled = enabled) }
    }

    suspend fun refreshConnectorCacheStats(): ConnectorCacheStats =
        connectorCommandCache.refreshStats()

    suspend fun clearConnectorCache() {
        connectorCommandCache.clear()
    }

    suspend fun invalidateConnectorCache(id: ConnectorId) {
        connectorCommandCache.invalidateConnector(id)
    }

    fun buildConnectorSystemPrompt(
        enabledConnectors: Set<ConnectorId>,
        workspaceEnabled: Boolean = false,
        httpEnabled: Boolean = false,
        webSubcommands: List<String> = emptyList(),
        agentCliEnabled: Boolean = false,
    ): String =
        cliRouter.buildSystemPromptSection(
            enabledConnectors = enabledConnectors,
            workspaceEnabled = workspaceEnabled,
            httpEnabled = httpEnabled,
            httpConfig = _settings.value.curlConfig,
            webSubcommands = webSubcommands,
            agentCliEnabled = agentCliEnabled,
            contextFor = ::connectorContextFor,
        )

    /**
     * Returns the fixed read-only host-injected system prompt sections in injection order,
     * shared by both request assembly and the Settings read-only preview.
     */
    fun buildInjectedSystemPromptSections(
        enabledTools: Set<BuiltInToolId>,
        enabledConnectors: Set<ConnectorId>,
        includeToolsPrompts: Boolean = true,
        isRhoAgent: Boolean = false,
    ): List<InjectedSystemPromptSection> {
        val activeWeb = activeWebProvider()
        val workspaceEnabled = includeToolsPrompts && BuiltInToolId.WORKSPACE in enabledTools
        val httpEnabled = includeToolsPrompts && BuiltInToolId.CURL in enabledTools
        val webSubcommands = if (includeToolsPrompts && activeWeb != null && activeWeb.isConfigured) {
            buildList {
                if (BuiltInToolId.WEB_SEARCH in enabledTools && activeWeb.supportsSearch) add("search")
                if (BuiltInToolId.WEB_FETCH in enabledTools && activeWeb.supportsFetch) add("fetch")
                if (BuiltInToolId.WEB_IMAGE_SEARCH in enabledTools && activeWeb.supportsImageSearch) add("image")
            }
        } else {
            emptyList()
        }
        val connectorsEnabled = includeToolsPrompts && enabledConnectors.isNotEmpty()
        val agentCliEnabled = includeToolsPrompts && isRhoAgent
        val anyCliEnabled = workspaceEnabled || httpEnabled || webSubcommands.isNotEmpty() || connectorsEnabled || agentCliEnabled
        val cliContent = if (anyCliEnabled) {
            buildConnectorSystemPrompt(
                enabledConnectors = enabledConnectors,
                workspaceEnabled = workspaceEnabled,
                httpEnabled = httpEnabled,
                webSubcommands = webSubcommands,
                agentCliEnabled = agentCliEnabled,
            ).trim()
        } else {
            ""
        }

        val rhoInfoContent = buildRhoInfoSystemPromptSection().trim()
        val widgetEnabled = _settings.value.widgetVisualizationEnabled
        val widgetContent = buildWidgetSystemPromptSection().trim()

        val cliCapabilities = buildList {
            if (workspaceEnabled) add("工作区")
            if (agentCliEnabled) add("定时任务")
            if (webSubcommands.isNotEmpty()) add("联网")
            if (httpEnabled) add("xh")
            if (connectorsEnabled) {
                add(enabledConnectors.sortedBy { it.ordinal }.joinToString("、") { it.label })
            }
        }
        val cliTitle = if (cliCapabilities.isNotEmpty()) {
            "虚拟 CLI（${cliCapabilities.joinToString(" · ")}）"
        } else {
            "虚拟 CLI（run_command）"
        }
        val cliHint = if (anyCliEnabled) {
            "如需调整，请在工具开关中启停「会话工作区」「联网」「网络请求 (xh)」或对应连接器"
        } else {
            "未启用虚拟 CLI 能力；在工具开关中启用后自动注入"
        }
        return buildList {
            add(
                InjectedSystemPromptSection(
                    id = "rho_info",
                    title = "Rho 信息注入",
                    sourceHint = "默认开启且不可关闭，向模型说明 Rho 运行环境与渲染能力",
                    enabled = true,
                    content = rhoInfoContent,
                    locked = true,
                )
            )
            if (isRhoAgent) {
                val memSnapshot = agentMemoryStore.readSnapshot()
                val agentSection = RhoAgentPrompt.buildAgentSystemPromptSection(
                    userProfile = memSnapshot.userProfile,
                    longTermMemory = memSnapshot.longTermMemory,
                    tasks = _agentTasks.value,
                    secrets = _agentSettings.value.secrets,
                    customBasePrompt = _agentSettings.value.customBasePrompt,
                )
                add(
                    InjectedSystemPromptSection(
                        id = "rho_agent_memory",
                        title = "rho agent 基础模板、记忆与任务",
                        sourceHint = "仅在 rho agent 会话注入，包含基础模板（可在运行设置编辑）、USER.md、MEMORY.md 与活跃任务",
                        enabled = true,
                        content = agentSection,
                        locked = true,
                    )
                )
            }
            add(
                InjectedSystemPromptSection(
                    id = "connectors",
                    title = cliTitle,
                    sourceHint = cliHint,
                    enabled = anyCliEnabled && cliContent.isNotEmpty(),
                    content = cliContent,
                )
            )
            add(
                InjectedSystemPromptSection(
                    id = "widget",
                    title = "交互可视化（rho-widget）",
                    sourceHint = "如需移除，请关闭「设置 → 交互可视化」",
                    enabled = widgetEnabled && widgetContent.isNotEmpty(),
                    content = widgetContent,
                )
            )
        }
    }

    /** Composes the final system prompt with fixed host sections appended after the user prompt. */
    fun composeEffectiveSystemPrompt(
        conversationSystemPrompt: String,
        enabledTools: Set<BuiltInToolId>,
        enabledConnectors: Set<ConnectorId>,
        includeToolsPrompts: Boolean = true,
        isRhoAgent: Boolean = false,
    ): String {
        val userPrompt = conversationSystemPrompt.trim()
            .ifEmpty { _settings.value.systemPrompt.trim() }
        val injected = buildInjectedSystemPromptSections(
            enabledTools = enabledTools,
            enabledConnectors = enabledConnectors,
            includeToolsPrompts = includeToolsPrompts,
            isRhoAgent = isRhoAgent,
        )
            .filter { it.enabled && it.content.isNotEmpty() }
            .map { it.content }
        return (listOf(userPrompt) + injected)
            .filter { it.isNotEmpty() }
            .joinToString("\n\n")
    }

    fun computePromptFingerprint(effectiveSystemPrompt: String): String = shortHash(effectiveSystemPrompt)

    fun toggleConnectorPermission(id: ConnectorId, permissionId: String) {
        val available = permissionsForConnector(id)
        updateConnectorConfig(id) { current ->
            val effective = current.effectivePermissions(available)
            val next = if (permissionId in effective) effective - permissionId else effective + permissionId
            current.copy(
                enabledPermissions = next,
                updatedAt = System.currentTimeMillis(),
            )
        }
    }

    fun setConnectorPermissions(id: ConnectorId, permissionIds: Collection<String>, enabled: Boolean) {
        val available = permissionsForConnector(id)
        val allowedIds = available.map { it.id }.toSet()
        val targets = permissionIds.filter { it in allowedIds }.toSet()
        if (targets.isEmpty()) return
        updateConnectorConfig(id) { current ->
            val effective = current.effectivePermissions(available)
            val next = if (enabled) effective + targets else effective - targets
            current.copy(
                enabledPermissions = next,
                updatedAt = System.currentTimeMillis(),
            )
        }
    }

    fun getBiliCredential(): BiliCredential? =
        BiliCredential.decode(credentialStore.getSecret(ConnectorId.BILIBILI))

    suspend fun generateBiliQrLogin(): Result<BiliQrLoginSession> =
        biliAuthClient.generateWebQrCode(_settings.value.defaultUserAgent)

    suspend fun pollBiliQrLogin(qrcodeKey: String): BiliQrPollResult =
        biliAuthClient.pollWebQrCode(qrcodeKey, _settings.value.defaultUserAgent)

    suspend fun loginBiliByPassword(
        username: String,
        password: String,
        captcha: BiliGeetestResult? = null,
    ): BiliPasswordLoginOutcome =
        biliAppLoginClient.loginByPassword(username, password, captcha)

    suspend fun sendBiliSmsCode(
        cid: Int,
        tel: String,
        captcha: BiliGeetestResult? = null,
    ): BiliSendSmsOutcome =
        biliAppLoginClient.sendSmsCode(cid, tel, captcha)

    suspend fun loginBiliBySms(
        cid: Int,
        tel: String,
        smsCode: String,
        captchaKey: String,
    ): BiliSmsLoginOutcome =
        biliAppLoginClient.loginBySms(cid, tel, smsCode, captchaKey)

    suspend fun preCaptureBiliGeetest(): Result<BiliGeetestChallenge> =
        biliAppLoginClient.preCapture()

    suspend fun sendBiliRiskSmsCode(
        session: BiliRiskVerifySession,
        captcha: BiliGeetestResult,
    ): Result<String> =
        biliAppLoginClient.sendRiskSmsCode(session, captcha)

    suspend fun verifyBiliRiskSmsAndLogin(
        session: BiliRiskVerifySession,
        smsCode: String,
        captchaKey: String,
    ): Result<BiliCredential> =
        biliAppLoginClient.verifyRiskSmsAndLogin(session, smsCode, captchaKey)

    suspend fun saveBiliCredential(credential: BiliCredential): Result<BiliNavInfo> {
        val cleanedCookie = credential.cookie.trim()
        if (cleanedCookie.isEmpty()) {
            return Result.failure(IllegalArgumentException("Cookie 为空，请完成登录后再试"))
        }
        val navResult = biliApiClient.fetchNavInfo(cleanedCookie, _settings.value.defaultUserAgent)
        return navResult.map { nav ->
            if (!nav.isLogin) {
                throw IllegalStateException("未检测到有效的 B 站登录态，请确认已完成登录")
            }
            val now = System.currentTimeMillis()
            val normalized = credential.copy(
                cookie = cleanedCookie,
                lastRefreshCheckAt = credential.lastRefreshCheckAt.takeIf { it > 0L } ?: now,
                updatedAt = now,
            )
            credentialStore.saveSecret(ConnectorId.BILIBILI, normalized.encode())
            updateConnectorConfig(ConnectorId.BILIBILI) { current ->
                current.copy(
                    isLoggedIn = true,
                    accountLabel = nav.uname ?: nav.mid?.let { "UID $it" },
                    updatedAt = now,
                )
            }
            connectorCommandCache.invalidateConnector(ConnectorId.BILIBILI)
            nav
        }
    }

    suspend fun refreshBiliCookieIfNeeded(force: Boolean = false): BiliCookieRefreshOutcome {
        return biliRefreshMutex.withLock {
            val current = getBiliCredential() ?: return@withLock BiliCookieRefreshOutcome.AuthExpired
            val now = System.currentTimeMillis()
            if (!force && now - current.lastRefreshCheckAt < BILI_REFRESH_CHECK_INTERVAL_MS) {
                return@withLock BiliCookieRefreshOutcome.NotNeeded
            }
            val outcome = biliAuthClient.refreshCookie(current, _settings.value.defaultUserAgent)
            when (outcome) {
                is BiliCookieRefreshOutcome.Refreshed -> {
                    credentialStore.saveSecret(ConnectorId.BILIBILI, outcome.credential.encode())
                    updateConnectorConfig(ConnectorId.BILIBILI) { cfg ->
                        cfg.copy(isLoggedIn = true, updatedAt = outcome.credential.updatedAt)
                    }
                }
                BiliCookieRefreshOutcome.NotNeeded,
                BiliCookieRefreshOutcome.SkippedNoRefreshToken -> {
                    credentialStore.saveSecret(
                        ConnectorId.BILIBILI,
                        current.copy(lastRefreshCheckAt = now).encode(),
                    )
                }
                BiliCookieRefreshOutcome.AuthExpired -> {
                    credentialStore.clearSecret(ConnectorId.BILIBILI)
                    updateConnectorConfig(ConnectorId.BILIBILI) { cfg ->
                        cfg.copy(isLoggedIn = false, accountLabel = null, updatedAt = now)
                    }
                    connectorCommandCache.invalidateConnector(ConnectorId.BILIBILI)
                }
                is BiliCookieRefreshOutcome.Failed -> Unit
            }
            outcome
        }
    }

    suspend fun saveDoubanCookie(rawCookie: String): Result<String> = runCatching {
        val cleaned = rawCookie.trim()
        require(cleaned.isNotEmpty() && cleaned.contains("dbcl2=")) {
            "未检测到豆瓣登录态（dbcl2），请完成登录后再试"
        }
        val user = doubanApiClient.fetchMe(cleaned).getOrThrow()
        val label = user.name.ifBlank { user.id.ifBlank { "豆瓣账号" } }
        val cred = DoubanCredential(
            cookie = cleaned,
            userId = user.id.ifBlank { null },
            userName = user.name.ifBlank { null },
        )
        val now = System.currentTimeMillis()
        credentialStore.saveSecret(ConnectorId.DOUBAN, cred.encode())
        updateConnectorConfig(ConnectorId.DOUBAN) { current ->
            current.copy(isLoggedIn = true, accountLabel = label, updatedAt = now)
        }
        connectorCommandCache.invalidateConnector(ConnectorId.DOUBAN)
        label
    }

    suspend fun saveHupuCookie(cookie: String): Result<String> = runCatching {
        val cleaned = cookie.trim()
        require(cleaned.isNotEmpty()) { "Cookie 不能为空" }
        val user = hupuApiClient.fetchMyInfo(cleaned).getOrThrow()
        val label = user.nickname.ifBlank { "puid ${user.puid}" }
        val now = System.currentTimeMillis()
        credentialStore.saveSecret(ConnectorId.HUPU, cleaned)
        updateConnectorConfig(ConnectorId.HUPU) { current ->
            current.copy(isLoggedIn = true, accountLabel = label, updatedAt = now)
        }
        connectorCommandCache.invalidateConnector(ConnectorId.HUPU)
        label
    }

    suspend fun saveWeiboCookie(cookie: String): Result<String> = runCatching {
        val cleaned = cookie.trim()
        require(cleaned.isNotEmpty() && cleaned.contains("SUB=")) {
            "未检测到微博登录态（SUB），请完成登录后再试"
        }
        val user = weiboApiClient.fetchMe(cleaned).getOrThrow()
        val label = user.screenName.ifBlank { "uid ${user.id}" }
        val now = System.currentTimeMillis()
        credentialStore.saveSecret(ConnectorId.WEIBO, cleaned)
        updateConnectorConfig(ConnectorId.WEIBO) { current ->
            current.copy(isLoggedIn = true, accountLabel = label, updatedAt = now)
        }
        connectorCommandCache.invalidateConnector(ConnectorId.WEIBO)
        label
    }

    suspend fun saveZhihuCookie(cookie: String): Result<String> = saveReadConnectorCookie(ConnectorId.ZHIHU, cookie)
    suspend fun saveTiebaCookie(cookie: String): Result<String> = saveReadConnectorCookie(ConnectorId.TIEBA, cookie)
    suspend fun saveCoolapkCookie(cookie: String): Result<String> = saveReadConnectorCookie(ConnectorId.COOLAPK, cookie)
    suspend fun prepareCoolapkVerification(): Result<CoolapkAccessChallenge?> = communityConnectors.prepareVerification()
    suspend fun completeCoolapkVerification(challenge: CoolapkAccessChallenge, validate: String): Result<Unit> =
        communityConnectors.completeVerification(challenge, validate)

    private suspend fun saveReadConnectorCookie(id: ConnectorId, cookie: String): Result<String> = withContext(Dispatchers.IO) {
        try {
            val label = communityConnectors.saveCookie(id, cookie.trim())
            updateConnectorConfig(id) { it.copy(isLoggedIn = true, accountLabel = label, updatedAt = System.currentTimeMillis()) }
            connectorCommandCache.invalidateConnector(id)
            Result.success(label)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { Result.failure(e) }
    }

    fun mcpSecretFor(serverId: String): McpServerSecret? =
        McpSecretsBundle.decode(credentialStore.getSecret(ConnectorId.MCP)).servers[serverId]

    fun saveMcpServer(config: McpServerConfig, secret: McpServerSecret?) {
        mcpClient.invalidateCache(config.id)
        _mcpServers.update { list ->
            val idx = list.indexOfFirst { it.id == config.id }
            if (idx >= 0) list.toMutableList().apply { this[idx] = config } else list + config
        }
        val bundle = McpSecretsBundle.decode(credentialStore.getSecret(ConnectorId.MCP))
        val nextMap = LinkedHashMap(bundle.servers)
        if (secret != null && secret.hasAnySecret) {
            nextMap[config.id] = secret
        } else {
            nextMap.remove(config.id)
        }
        if (nextMap.isEmpty()) {
            credentialStore.clearSecret(ConnectorId.MCP)
        } else {
            credentialStore.saveSecret(ConnectorId.MCP, McpSecretsBundle(nextMap).encode())
        }
        schedulePersist(mcpServersSavePending) { store.saveMcpServers(_mcpServers.value) }
    }

    fun deleteMcpServer(serverId: String) {
        mcpClient.invalidateCache(serverId)
        _mcpServers.update { list -> list.filterNot { it.id == serverId } }
        val bundle = McpSecretsBundle.decode(credentialStore.getSecret(ConnectorId.MCP))
        if (serverId in bundle.servers) {
            val nextMap = LinkedHashMap(bundle.servers).apply { remove(serverId) }
            if (nextMap.isEmpty()) {
                credentialStore.clearSecret(ConnectorId.MCP)
            } else {
                credentialStore.saveSecret(ConnectorId.MCP, McpSecretsBundle(nextMap).encode())
            }
        }
        schedulePersist(mcpServersSavePending) { store.saveMcpServers(_mcpServers.value) }
    }

    fun toggleMcpServer(serverId: String, enabled: Boolean) {
        _mcpServers.update { list ->
            list.map { if (it.id == serverId) it.copy(enabled = enabled, updatedAt = System.currentTimeMillis()) else it }
        }
        schedulePersist(mcpServersSavePending) { store.saveMcpServers(_mcpServers.value) }
    }

    fun toggleMcpTool(serverId: String, toolName: String, enabled: Boolean) {
        _mcpServers.update { list ->
            list.map { server ->
                if (server.id != serverId) server
                else {
                    val nextDisabled = if (enabled) server.disabledTools - toolName else server.disabledTools + toolName
                    server.copy(disabledTools = nextDisabled, updatedAt = System.currentTimeMillis())
                }
            }
        }
        schedulePersist(mcpServersSavePending) { store.saveMcpServers(_mcpServers.value) }
    }

    suspend fun testMcpServer(server: McpServerConfig, secret: McpServerSecret?): Result<List<McpToolInfo>> =
        mcpClient.listTools(server, secret, forceRefresh = true)

    fun logoutConnector(id: ConnectorId) {
        if (id == ConnectorId.COOLAPK) communityConnectors.logoutCoolapk() else credentialStore.clearSecret(id)
        updateConnectorConfig(id) { current ->
            current.copy(
                isLoggedIn = false,
                accountLabel = null,
                updatedAt = System.currentTimeMillis(),
            )
        }
        val scope = persistScope
        if (scope != null) {
            scope.launch { connectorCommandCache.invalidateConnector(id) }
        } else {
            CoroutineScope(Dispatchers.IO).launch { connectorCommandCache.invalidateConnector(id) }
        }
    }

    private fun shortHash(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(16)
        for (i in 0 until minOf(8, bytes.size)) {
            val b = bytes[i].toInt() and 0xFF
            sb.append("0123456789abcdef"[b ushr 4])
            sb.append("0123456789abcdef"[b and 0xF])
        }
        return sb.toString()
    }

    private fun updateConnectorConfig(id: ConnectorId, transform: (ConnectorConfig) -> ConnectorConfig) {
        _connectorConfigs.update { currentMap ->
            val base = currentMap[id] ?: ConnectorConfig(id = id)
            val nextMap = LinkedHashMap(currentMap)
            nextMap[id] = transform(base)
            nextMap
        }
        schedulePersist(connectorsSavePending) { store.saveConnectors(_connectorConfigs.value.values.toList()) }
    }

    private fun hasConnectorSecret(id: ConnectorId, raw: String?): Boolean = when (id) {
        ConnectorId.BILIBILI -> BiliCredential.decode(raw) != null
        ConnectorId.DOUBAN -> DoubanCredential.decode(raw) != null
        ConnectorId.HUPU -> !raw.isNullOrBlank()
        ConnectorId.WEIBO -> !raw.isNullOrBlank()
        ConnectorId.ZHIHU, ConnectorId.TIEBA -> !raw.isNullOrBlank()
        ConnectorId.COOLAPK -> !CoolapkCredential.decode(raw)?.cookie.isNullOrBlank()
        ConnectorId.TONGHUASHUN -> false
        ConnectorId.MCP -> McpSecretsBundle.decode(raw).servers.isNotEmpty()
        ConnectorId.DEVICE -> false
    }

    private fun loadNormalizedConnectorConfigs(): Map<ConnectorId, ConnectorConfig> {
        val loaded = store.loadConnectors().associateBy { it.id }
        val result = LinkedHashMap<ConnectorId, ConnectorConfig>()
        for (id in ConnectorId.entries) {
            val existing = loaded[id] ?: ConnectorConfig(id = id)
            val raw = credentialStore.getSecret(id)
            val hasSecret = hasConnectorSecret(id, raw)
            result[id] = if (existing.isLoggedIn && !hasSecret) {
                existing.copy(isLoggedIn = false, accountLabel = null)
            } else {
                existing
            }
        }
        return result
    }

    fun effectiveSupportsTools(provider: ProviderConfig, model: ModelConfig): Boolean {
        model.capabilities.supportsTools?.let { return it }
        return lookupCapabilities(model.id, provider.baseUrl, provider.name)?.supportsTools == true
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        _settings.update { current -> transform(current) }
        schedulePersist(settingsSavePending) { store.saveSettings(_settings.value) }
    }

    /** Ensures the pinned `rho agent` conversation exists with independent persisted tools & forced Workspace. */
    fun ensureRhoAgentConversation(): Conversation {
        val existing = _conversations.value.firstOrNull { it.isRhoAgent }
        if (existing != null) {
            val normalized = existing.copy(
                title = Conversation.RHO_AGENT_TITLE,
                isTitleCustom = true,
                enabledTools = existing.enabledTools + BuiltInToolId.WORKSPACE,
            )
            if (normalized != existing) {
                upsertConversation(normalized, persist = true)
            }
            return normalized
        }
        val currentSettings = _settings.value
        val now = System.currentTimeMillis()
        val created = Conversation(
            id = Conversation.RHO_AGENT_ID,
            title = Conversation.RHO_AGENT_TITLE,
            isTitleCustom = true,
            selectedProviderId = currentSettings.lastProviderId,
            selectedModelId = currentSettings.lastModelId,
            enabledTools = currentSettings.defaultEnabledTools + BuiltInToolId.WORKSPACE,
            enabledConnectors = currentSettings.defaultEnabledConnectors,
            createdAt = now,
            updatedAt = now,
        )
        upsertConversation(created, persist = true)
        return created
    }

    fun updateAgentSettings(transform: (AgentSettings) -> AgentSettings) {
        _agentSettings.update { current -> transform(current).normalized() }
        schedulePersist(agentSettingsSavePending) { store.saveAgentSettings(_agentSettings.value) }
        onAgentScheduleChanged?.invoke()
    }

    fun saveAgentSecret(rawName: String, secretValue: String?, allowedHosts: List<String>): Result<AgentSecretMeta> = runCatching {
        val name = AgentSecretMeta.normalizeName(rawName)
        require(AgentSecretMeta.VALID_NAME_RE.matches(name)) { "密钥名称须以大写字母开头，仅含大写字母、数字与下划线" }
        val hosts = allowedHosts.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()
        require(hosts.isNotEmpty()) { "请至少指定一个允许发送该密钥的目标域名（如 api.openai.com）" }
        val storageKey = agentSecretKey(name)
        val cleanedSecret = secretValue?.trim().orEmpty()
        if (cleanedSecret.isNotEmpty()) {
            credentialStore.saveRawSecret(storageKey, cleanedSecret)
        } else {
            require(!credentialStore.getRawSecret(storageKey).isNullOrBlank()) { "请填写密钥值" }
        }
        val meta = AgentSecretMeta(name = name, allowedHosts = hosts, updatedAt = System.currentTimeMillis())
        updateAgentSettings { s ->
            val next = s.secrets.filterNot { it.name == name } + meta
            s.copy(secrets = next.sortedBy { it.name })
        }
        meta
    }

    fun deleteAgentSecret(name: String) {
        credentialStore.clearRawSecret(agentSecretKey(name))
        updateAgentSettings { s ->
            s.copy(secrets = s.secrets.filterNot { it.name == name })
        }
    }

    fun resolveAgentSecret(name: String, targetHost: String): String? {
        val meta = _agentSettings.value.secrets.firstOrNull { it.name == name } ?: return null
        if (!meta.matchesHost(targetHost)) return null
        return credentialStore.getRawSecret(agentSecretKey(name))?.takeIf { it.isNotBlank() }
    }

    private fun agentSecretKey(name: String): String = "agent_secret_$name"

    fun clearUnreadProactiveCount() {
        if (_agentSettings.value.unreadProactiveCount == 0) return
        _agentSettings.update { it.copy(unreadProactiveCount = 0) }
        schedulePersist(agentSettingsSavePending) { store.saveAgentSettings(_agentSettings.value) }
    }

    fun upsertAgentTask(task: AgentTask): AgentTask {
        _agentTasks.update { list ->
            val next = list.toMutableList()
            val idx = next.indexOfFirst { it.id == task.id }
            if (idx >= 0) next[idx] = task else next.add(0, task)
            next
        }
        schedulePersist(agentTasksSavePending) { store.saveAgentTasks(_agentTasks.value) }
        onAgentScheduleChanged?.invoke()
        return task
    }

    fun deleteAgentTask(taskId: String): Boolean {
        var removed = false
        _agentTasks.update { list ->
            val next = list.filterNot { it.id == taskId }
            removed = next.size != list.size
            next
        }
        if (removed) {
            schedulePersist(agentTasksSavePending) { store.saveAgentTasks(_agentTasks.value) }
            onAgentScheduleChanged?.invoke()
        }
        return removed
    }

    fun appendAgentTaskRunLog(log: AgentTaskRunLog) {
        _agentTaskRunLogs.update { list -> (listOf(log) + list).take(MAX_AGENT_RUN_LOGS) }
        schedulePersist(agentRunLogsSavePending) { store.saveAgentRunLogs(_agentTaskRunLogs.value) }
    }

    fun appendProactiveAgentMessage(message: ChatMessage) {
        val conv = ensureRhoAgentConversation()
        val now = System.currentTimeMillis()
        val updated = conv.appendMessage(message).copy(updatedAt = now)
        upsertConversation(updated, persist = true)
        if (!isRhoAgentActiveInForeground) {
            _agentSettings.update { it.copy(unreadProactiveCount = it.unreadProactiveCount + 1) }
            schedulePersist(agentSettingsSavePending) { store.saveAgentSettings(_agentSettings.value) }
        }
    }

    fun resolveAgentBackgroundModel(): Pair<ProviderConfig, ModelConfig>? {
        val agentCfg = _agentSettings.value
        findModel(agentCfg.backgroundProviderId, agentCfg.backgroundModelId)?.let { return it }
        val conv = _conversations.value.firstOrNull { it.isRhoAgent }
        findModel(conv?.selectedProviderId, conv?.selectedModelId)?.let { return it }
        val s = _settings.value
        findModel(s.lastProviderId, s.lastModelId)?.let { return it }
        val fallbackProvider = _providers.value.firstOrNull { it.enabled && it.models.isNotEmpty() } ?: return null
        return fallbackProvider to fallbackProvider.models.first()
    }

    suspend fun compactRhoAgentConversation(
        providerOverride: ProviderConfig? = null,
        modelOverride: ModelConfig? = null,
        mode: CompactionMode = CompactionMode.FULL_MEMORY,
    ): Result<CompactionOutcome> {
        val conv = ensureRhoAgentConversation()
        val pair = if (providerOverride != null && modelOverride != null) {
            providerOverride to modelOverride
        } else {
            resolveAgentBackgroundModel()
        } ?: return Result.failure(IllegalStateException("请先配置提供商和模型"))

        val outcome = agentCompactionService.compact(conv, pair.first, pair.second, mode = mode)
        return outcome.onSuccess { res ->
            res.usage?.let { usage ->
                recordLlmUsage(
                    conversationId = Conversation.RHO_AGENT_ID,
                    conversationTitle = Conversation.RHO_AGENT_TITLE,
                    provider = pair.first,
                    model = pair.second,
                    usage = usage,
                    source = UsageEvent.SOURCE_AGENT_COMPACT,
                )
            }
            val latest = ensureRhoAgentConversation()
            val parentId = latest.activeMessages().lastOrNull()?.id
            val checkpointMsg = ChatMessage(
                parentId = parentId,
                role = MessageRole.SYSTEM,
                blocks = listOf(ContentBlock.TextBlock(text = res.checkpoint.summary)),
                compactionMeta = res.checkpoint,
                createdAt = res.checkpoint.createdAt,
            )
            upsertConversation(
                latest.appendMessage(checkpointMsg).copy(updatedAt = System.currentTimeMillis()),
                persist = true,
            )
        }
    }

    fun upsertConversation(conversation: Conversation, persist: Boolean = true) {
        // Never persist empty placeholder conversations into the history list (except pinned rho agent).
        if (conversation.isEmpty && !conversation.isRhoAgent) return
        val withTitle = if (conversation.isRhoAgent) {
            conversation.copy(
                title = Conversation.RHO_AGENT_TITLE,
                isTitleCustom = true,
                enabledTools = conversation.enabledTools + BuiltInToolId.WORKSPACE,
            )
        } else if (!conversation.isTitleCustom && conversation.title == "新对话") {
            val firstUserMsg = conversation.activeMessages()
                .firstOrNull { it.role == MessageRole.USER }
            val autoTitle = firstUserMsg?.plainText
                ?.trim()
                ?.replace("\n", " ")
                ?.takeIf { it.isNotEmpty() }
                ?: firstUserMsg?.attachments
                    ?.firstOrNull { it.displayName.isNotBlank() }
                    ?.displayName
                    ?.trim()
                    ?.replace("\n", " ")
            if (!autoTitle.isNullOrEmpty()) {
                conversation.copy(title = autoTitle.take(28))
            } else {
                conversation
            }
        } else {
            conversation
        }
        _conversations.update { list ->
            val next = list.toMutableList()
            val idx = next.indexOfFirst { it.id == withTitle.id }
            if (idx >= 0) {
                next[idx] = withTitle
                val alreadyTopSorted = idx == 0 && (next.size <= 1 || withTitle.updatedAt >= next[1].updatedAt)
                if (alreadyTopSorted) next else next.sortedByDescending { it.updatedAt }
            } else {
                next.add(0, withTitle)
                val alreadyTopSorted = next.size <= 1 || withTitle.updatedAt >= next[1].updatedAt
                if (alreadyTopSorted) next else next.sortedByDescending { it.updatedAt }
            }
        }
        if (persist) {
            conversationsDirty.set(false)
            schedulePersist(conversationsSavePending) { store.saveConversations(_conversations.value) }
        } else {
            conversationsDirty.set(true)
        }
    }

    fun loadToolImageAttachment(ref: ToolImageRef): ToolImageAttachment? =
        toolImageStorage.loadAsAttachment(ref)

    fun workspaceDirFor(conversationId: String?): File =
        workspaceStorage.workspaceDirFor(conversationId)

    fun workspaceFsFor(conversationId: String?): WorkspaceFs =
        workspaceStorage.workspaceFsFor(conversationId)

    fun listWorkspaceFiles(conversationId: String?): List<WorkspaceFileInfo> =
        workspaceStorage.listFiles(conversationId)

    fun workspaceUsage(conversationId: String?): WorkspaceUsageStats =
        workspaceStorage.computeUsage(conversationId)

    fun deleteWorkspaceFile(conversationId: String?, relativePath: String): Boolean =
        runCatching { workspaceStorage.workspaceFsFor(conversationId).delete(relativePath, recursive = true, force = true) }
            .getOrDefault(false)

    fun clearConversationWorkspace(conversationId: String): Int {
        if (conversationId.isBlank()) return 0
        val count = workspaceStorage.computeUsage(conversationId).fileCount
        workspaceStorage.deleteConversationWorkspace(conversationId)
        return count
    }

    fun clearConversationToolImages(conversationId: String) {
        if (conversationId.isBlank()) return
        toolImageStorage.deleteConversationImages(conversationId)
    }

    fun scanStorageUsage(appCacheDir: File? = null): StorageUsageSnapshot =
        StorageUsageScanner.scan(
            dataDir = dataDir,
            appCacheDir = appCacheDir,
            connectorCacheDir = cacheDir,
            conversations = _conversations.value,
        )

    fun scanConversationStorage(conversationId: String): ConversationStorageItem =
        StorageUsageScanner.scanSingleConversation(
            dataDir = dataDir,
            conversationId = conversationId,
            conversation = _conversations.value.firstOrNull { it.id == conversationId },
        )

    fun pruneOrphanStorageDirs(): OrphanPruneResult =
        StorageUsageScanner.pruneOrphanStorageDirs(
            dataDir = dataDir,
            activeConversationIds = _conversations.value.mapTo(HashSet()) { it.id },
        )

    fun probePdfPageCount(pdfFile: File): Int? =
        runCatching { pdfDriver?.getInfo(pdfFile)?.pageCount }.getOrNull()

    fun saveWorkspaceUploadBytes(
        scopeId: String?,
        bytes: ByteArray,
        modality: Modality,
        displayName: String,
        mimeType: String,
        width: Int? = null,
        height: Int? = null,
        lineCount: Int? = null,
        pageCount: Int? = null,
        durationMs: Long? = null,
    ): Attachment? = workspaceStorage.saveUploadBytes(
        scopeId = scopeId,
        bytes = bytes,
        modality = modality,
        displayName = displayName,
        mimeType = mimeType,
        width = width,
        height = height,
        lineCount = lineCount,
        pageCount = pageCount,
        durationMs = durationMs,
    )

    fun saveUserAttachmentBytes(
        scopeId: String?,
        bytes: ByteArray,
        modality: Modality,
        displayName: String,
        mimeType: String,
    ): Attachment? = userAttachmentStorage.saveBytes(
        scopeId = scopeId,
        bytes = bytes,
        modality = modality,
        displayName = displayName,
        mimeType = mimeType,
    )

    fun promoteDraftAttachments(conversationId: String, attachments: List<Attachment>): List<Attachment> {
        val afterWorkspace = workspaceStorage.promoteDraftWorkspace(conversationId, attachments)
        return userAttachmentStorage.promoteDraftAttachments(conversationId, afterWorkspace)
    }

    fun readStoredAttachmentBytes(path: String): ByteArray? =
        userAttachmentStorage.readLocalBytes(path)

    fun readStoredAttachmentText(path: String): String? =
        userAttachmentStorage.readLocalText(path)

    fun deleteConversation(conversationId: String) {
        if (conversationId == Conversation.RHO_AGENT_ID) return
        _conversations.update { list ->
            list.filterNot { it.id == conversationId }
        }
        schedulePersist(conversationsSavePending) { store.saveConversations(_conversations.value) }
        persistScope?.launch {
            toolImageStorage.deleteConversationImages(conversationId)
            userAttachmentStorage.deleteConversationAttachments(conversationId)
            workspaceStorage.deleteConversationWorkspace(conversationId)
        } ?: run {
            toolImageStorage.deleteConversationImages(conversationId)
            userAttachmentStorage.deleteConversationAttachments(conversationId)
            workspaceStorage.deleteConversationWorkspace(conversationId)
        }
    }

    fun lookupCapabilities(
        modelId: String,
        providerBaseUrl: String? = null,
        providerName: String? = null,
    ): ModelCapabilities? = modelRegistry.lookup(modelId, providerBaseUrl, providerName)

    suspend fun fetchModels(provider: ProviderConfig): Result<List<DiscoveredModel>> =
        modelsFetcher.fetchModels(provider, _settings.value.defaultUserAgent)

    suspend fun testModel(
        provider: ProviderConfig,
        model: ModelConfig,
        timeoutMs: Long = 30_000L,
    ): Result<ModelTestResult> = connectivityTester.testModel(
        adapter = adapterFor(provider.protocol),
        provider = provider,
        model = model,
        defaultUserAgent = _settings.value.defaultUserAgent,
        timeoutMs = timeoutMs,
    )

    fun shouldAutoRefreshModelRegistry(): Boolean = modelRegistry.needsAutoRefresh()

    suspend fun refreshModelRegistry(): Result<Int> {
        val res = modelRegistry.refreshFromModelsDev(userAgent = _settings.value.defaultUserAgent)
        res.onSuccess {
            updateSettings { it.copy(registryUpdatedAt = System.currentTimeMillis()) }
        }
        return res
    }

    fun shouldAutoCheckAppUpdate(nowMs: Long = System.currentTimeMillis()): Boolean {
        val s = _settings.value
        if (!s.autoCheckUpdatesEnabled) return false
        return s.lastUpdateCheckAt <= 0L ||
            (nowMs - s.lastUpdateCheckAt) >= GitHubReleaseClient.DEFAULT_AUTO_CHECK_INTERVAL_MS
    }

    suspend fun checkAppUpdate(
        currentVersion: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Result<AppUpdateCheckResult> {
        val res = githubReleaseClient.checkLatestRelease(
            currentVersion = currentVersion,
            nowMs = nowMs,
        )
        res.onSuccess { checkResult ->
            updateSettings {
                it.copy(
                    lastUpdateCheckAt = checkResult.checkedAt,
                    cachedLatestRelease = checkResult.latestRelease,
                )
            }
        }
        return res
    }

    fun markUpdatePromptShown(version: String) {
        val current = _settings.value
        if (current.cachedLatestRelease?.versionName != version || current.lastPromptedUpdateVersion == version) return
        updateSettings { settings ->
            val release = settings.cachedLatestRelease
            val previous = settings.lastPromptedUpdateVersion
            if (release?.versionName == version && (previous == null || release.isNewerThan(previous))) {
                settings.copy(lastPromptedUpdateVersion = version)
            } else {
                settings
            }
        }
    }

    fun setAutoCheckUpdatesEnabled(enabled: Boolean) {
        updateSettings { it.copy(autoCheckUpdatesEnabled = enabled) }
    }

    fun availableAppUpdate(currentVersion: String): AppReleaseInfo? =
        _settings.value.cachedLatestRelease?.takeIf { it.isNewerThan(currentVersion) }

    fun findModel(providerId: String?, modelId: String?): Pair<ProviderConfig, ModelConfig>? {
        if (providerId == null || modelId == null) return null
        val provider = _providers.value.firstOrNull { it.id == providerId && it.enabled } ?: return null
        val model = provider.models.firstOrNull { it.id == modelId } ?: return null
        return provider to model
    }

    private fun buildBackupSnapshot(): RhoBackupData {
        val exportedConversations = buildList {
            addAll(_conversations.value.filter { !it.isEmpty || it.isRhoAgent })
            if (none { it.isRhoAgent } && agentMemoryStore.hasAnyMemoryFiles()) {
                add(
                    Conversation(
                        id = Conversation.RHO_AGENT_ID,
                        title = Conversation.RHO_AGENT_TITLE,
                        isTitleCustom = true,
                        enabledTools = _settings.value.defaultEnabledTools + BuiltInToolId.WORKSPACE,
                        enabledConnectors = _settings.value.defaultEnabledConnectors,
                    )
                )
            }
        }
        return RhoBackupData(
            version = RhoBackupData.CURRENT_VERSION,
            exportedAt = System.currentTimeMillis(),
            providers = _providers.value,
            webProviders = _webProviders.value,
            connectors = _connectorConfigs.value.values.map { cfg ->
                // Strip account login flags in portable export since cookies live in hardware Keystore.
                cfg.copy(isLoggedIn = false, accountLabel = null)
            },
            conversations = exportedConversations,
            settings = _settings.value.copy(
                lastUpdateCheckAt = 0L,
                cachedLatestRelease = null,
                lastPromptedUpdateVersion = null,
            ),
            agentSettings = _agentSettings.value,
            agentTasks = _agentTasks.value,
        )
    }

    fun exportBackupJson(): String =
        JsonStore.PrettyJson.encodeToString(RhoBackupData.serializer(), buildBackupSnapshot())

    fun exportBackupArchive(outputStream: OutputStream): BackupExportStats =
        BackupArchiveSupport.exportArchive(
            snapshot = buildBackupSnapshot(),
            outputStream = outputStream,
            workspacesRoot = workspacesDir,
        )

    fun stageImportBackup(inputStream: InputStream, stageDir: File): Result<StagedBackup> =
        BackupArchiveSupport.stageImport(
            inputStream = inputStream,
            stageDir = stageDir,
            parseJson = ::parseBackupJson,
        )

    fun discardStagedBackup(staged: StagedBackup?) {
        BackupArchiveSupport.discardStageDir(staged?.stageDir)
    }

    fun applyStagedBackup(
        staged: StagedBackup,
        mode: BackupImportMode = BackupImportMode.MERGE,
    ): BackupImportSummary {
        return try {
            val (rewritten, restoredMediaCount) = BackupArchiveSupport.commitStagedMedia(
                backup = staged.data,
                stageDir = staged.stageDir,
                attachmentsRoot = userAttachmentsDir,
                toolImagesRoot = toolImagesDir,
                workspacesRoot = workspacesDir,
            )
            val summary = importBackup(rewritten, mode)
            if (mode == BackupImportMode.REPLACE) {
                val keepIds = _conversations.value.map { it.id }.toSet()
                BackupArchiveSupport.pruneOrphanConversationDirs(
                    rootDir = userAttachmentsDir,
                    keepConversationIds = keepIds,
                    preserveDirName = UserAttachmentStorage.DRAFT_DIR,
                )
                BackupArchiveSupport.pruneOrphanConversationDirs(
                    rootDir = toolImagesDir,
                    keepConversationIds = keepIds,
                )
                BackupArchiveSupport.pruneOrphanConversationDirs(
                    rootDir = workspacesDir,
                    keepConversationIds = keepIds,
                    preserveDirName = SessionWorkspaceStorage.DRAFT_DIR,
                )
            }
            summary.copy(mediaFileCount = restoredMediaCount)
        } finally {
            BackupArchiveSupport.discardStageDir(staged.stageDir)
        }
    }

    fun parseBackupJson(rawJson: String): Result<RhoBackupData> = runCatching {
        val trimmed = rawJson.trim()
        require(trimmed.isNotEmpty()) { "备份文件为空" }
        val parsed = JsonStore.PrettyJson.decodeFromString(RhoBackupData.serializer(), trimmed)
        require(parsed.version >= 1) { "不支持的备份文件版本：${parsed.version}" }
        parsed
    }

    fun importBackup(
        backup: RhoBackupData,
        mode: BackupImportMode = BackupImportMode.MERGE,
    ): BackupImportSummary {
        val nextProviders = when (mode) {
            BackupImportMode.REPLACE -> backup.providers
            BackupImportMode.MERGE -> {
                val merged = LinkedHashMap<String, ProviderConfig>()
                _providers.value.forEach { merged[it.id] = it }
                backup.providers.forEach { merged[it.id] = it }
                merged.values.toList()
            }
        }
        val nextWebProviders = when (mode) {
            BackupImportMode.REPLACE -> backup.webProviders
            BackupImportMode.MERGE -> {
                val merged = LinkedHashMap<String, WebProviderConfig>()
                _webProviders.value.forEach { merged[it.id] = it }
                backup.webProviders.forEach { merged[it.id] = it }
                merged.values.toList()
            }
        }
        val incomingConnectors = backup.connectors.associateBy { it.id }
        val nextConnectors = LinkedHashMap<ConnectorId, ConnectorConfig>()
        for (id in ConnectorId.entries) {
            val local = _connectorConfigs.value[id] ?: ConnectorConfig(id = id)
            val imported = incomingConnectors[id]
            val hasLocalSecret = !credentialStore.getSecret(id).isNullOrBlank()
            val mergedPermissions = when {
                imported != null -> imported.enabledPermissions
                mode == BackupImportMode.REPLACE -> null
                else -> local.enabledPermissions
            }
            nextConnectors[id] = ConnectorConfig(
                id = id,
                enabledPermissions = mergedPermissions,
                isLoggedIn = local.isLoggedIn && hasLocalSecret,
                accountLabel = if (local.isLoggedIn && hasLocalSecret) local.accountLabel else null,
                updatedAt = System.currentTimeMillis(),
            )
        }
        val validImportedConvs = backup.conversations.filter { !it.isEmpty || it.isRhoAgent }
        val nextConversations = when (mode) {
            BackupImportMode.REPLACE -> validImportedConvs.sortedByDescending { it.updatedAt }
            BackupImportMode.MERGE -> {
                val merged = LinkedHashMap<String, Conversation>()
                _conversations.value.forEach { merged[it.id] = it }
                validImportedConvs.forEach { incoming ->
                    val existing = merged[incoming.id]
                    if (existing == null || incoming.updatedAt >= existing.updatedAt) {
                        merged[incoming.id] = incoming
                    }
                }
                merged.values.sortedByDescending { it.updatedAt }
            }
        }
        val nextAgentTasks = when (mode) {
            BackupImportMode.REPLACE -> backup.agentTasks
            BackupImportMode.MERGE -> {
                val merged = LinkedHashMap<String, AgentTask>()
                _agentTasks.value.forEach { merged[it.id] = it }
                backup.agentTasks.forEach { incoming ->
                    val existing = merged[incoming.id]
                    if (existing == null || incoming.updatedAt >= existing.updatedAt) {
                        merged[incoming.id] = incoming
                    }
                }
                merged.values.toList()
            }
        }
        val nextAgentSettings = when (mode) {
            BackupImportMode.REPLACE -> backup.agentSettings.normalized()
            BackupImportMode.MERGE -> if (backup.agentTasks.isNotEmpty() || backup.conversations.any { it.isRhoAgent }) {
                backup.agentSettings.normalized()
            } else {
                _agentSettings.value
            }
        }
        val localSettings = _settings.value
        val validWebIds = nextWebProviders.filter { it.isConfigured }.map { it.id }.toSet()
        val rawSettings = backup.settings
        val resolvedActiveWebId = rawSettings.activeWebProviderId?.takeIf { it in validWebIds }
            ?: if (mode == BackupImportMode.MERGE) localSettings.activeWebProviderId?.takeIf { it in validWebIds } else null
        val nextSettings = rawSettings.copy(
            onboardingCompleted = localSettings.onboardingCompleted || rawSettings.onboardingCompleted || nextProviders.isNotEmpty(),
            activeWebProviderId = resolvedActiveWebId,
            quickJsConfig = rawSettings.quickJsConfig.normalized(),
            curlConfig = rawSettings.curlConfig.normalized(),
            workspaceConfig = rawSettings.workspaceConfig.normalized(),
        )

        _providers.value = nextProviders
        _webProviders.value = nextWebProviders
        _connectorConfigs.value = nextConnectors
        _conversations.value = nextConversations
        _settings.value = nextSettings
        _agentSettings.value = nextAgentSettings
        _agentTasks.value = nextAgentTasks

        schedulePersist(providersSavePending) { store.saveProviders(_providers.value) }
        schedulePersist(webProvidersSavePending) { store.saveWebProviders(_webProviders.value) }
        schedulePersist(connectorsSavePending) { store.saveConnectors(_connectorConfigs.value.values.toList()) }
        schedulePersist(conversationsSavePending) { store.saveConversations(_conversations.value) }
        schedulePersist(settingsSavePending) { store.saveSettings(_settings.value) }
        schedulePersist(agentSettingsSavePending) { store.saveAgentSettings(_agentSettings.value) }
        schedulePersist(agentTasksSavePending) { store.saveAgentTasks(_agentTasks.value) }
        onAgentScheduleChanged?.invoke()

        return BackupImportSummary(
            providerCount = backup.providers.size,
            webProviderCount = backup.webProviders.size,
            connectorCount = backup.connectors.size,
            conversationCount = validImportedConvs.size,
        )
    }

    fun streamReply(
        conversation: Conversation,
        provider: ProviderConfig,
        model: ModelConfig,
        messages: List<ChatMessage> = conversation.activeMessages(),
        options: StreamReplyOptions = StreamReplyOptions(),
    ): Flow<LlmStreamEvent> {
        val adapter = adapterFor(provider.protocol)
        val effectiveMessages = Conversation.contextMessagesForRequest(messages)
        val previousResponseId = if (!options.forceStateless && provider.protocol == LlmProtocolType.OPENAI_RESPONSES) {
            options.previousResponseIdOverride ?: Conversation.lastResponseIdIn(
                messages = effectiveMessages,
                providerId = provider.id,
                modelId = model.id,
                expectedPromptFingerprint = options.systemPromptFingerprint,
            )
        } else {
            null
        }
        val request = LlmChatRequest(
            provider = provider,
            model = model,
            messages = effectiveMessages,
            systemPrompt = options.systemPromptOverride ?: conversation.systemPrompt,
            reasoningEffort = conversation.reasoningEffort,
            previousResponseId = previousResponseId,
            defaultUserAgent = _settings.value.defaultUserAgent,
            attachmentDataUrlResolver = options.attachmentDataUrlResolver,
            attachmentTextResolver = options.attachmentTextResolver,
            toolImageResolver = options.toolImageResolver ?: ::loadToolImageAttachment,
            tools = options.tools,
            toolExchanges = options.toolExchanges,
            workspaceEnabled = options.workspaceEnabled,
            readImageEnabled = options.readImageEnabled,
        )
        return adapter.streamChat(request)
    }

    fun resolveModelPricing(provider: ProviderConfig, model: ModelConfig): ModelPricing? =
        UsageLedgerSupport.resolveModelPricing(provider, model, modelRegistry)

    fun resolveMessageModelPricing(provider: ProviderConfig?, modelId: String?): ModelPricing? {
        if (modelId.isNullOrBlank()) return null
        val model = provider?.models?.firstOrNull { it.id == modelId }
        if (provider != null && model != null) {
            return UsageLedgerSupport.resolveModelPricing(provider, model, modelRegistry)
        }
        return modelRegistry.lookupPricing(
            modelId = modelId,
            providerBaseUrl = provider?.baseUrl,
            providerName = provider?.name,
        )
    }

    fun resolveWebProviderPricing(provider: WebProviderConfig): WebProviderPricing? =
        UsageLedgerSupport.resolveWebProviderPricing(provider)

    fun recordLlmUsage(
        conversationId: String?,
        conversationTitle: String?,
        provider: ProviderConfig,
        model: ModelConfig,
        usage: TokenUsage,
        source: String = UsageEvent.SOURCE_CHAT,
    ) {
        val pricing = resolveModelPricing(provider, model)
        val event = UsageLedgerSupport.buildLlmEvent(
            conversationId = conversationId,
            conversationTitle = conversationTitle,
            provider = provider,
            providerId = provider.id,
            providerName = provider.name,
            modelId = model.id,
            usage = usage,
            pricing = pricing,
            source = source,
        ) ?: return
        appendUsageEvent(event)
    }

    fun recordWebUsage(
        kind: UsageEventKind,
        provider: WebProviderConfig,
        conversationId: String?,
        conversationTitle: String?,
        source: String = UsageEvent.SOURCE_CHAT,
    ) {
        val event = UsageLedgerSupport.buildWebEvent(
            kind = kind,
            provider = provider,
            conversationId = conversationId,
            conversationTitle = conversationTitle,
            source = source,
        )
        appendUsageEvent(event)
    }

    fun updateModelPricing(providerId: String, modelId: String, pricing: ModelPricing?) {
        _providers.update { list ->
            list.map { provider ->
                if (provider.id != providerId) {
                    provider
                } else {
                    provider.copy(
                        models = provider.models.map { model ->
                            if (model.id == modelId) model.copy(pricing = pricing) else model
                        }
                    )
                }
            }
        }
        schedulePersist(providersSavePending) { store.saveProviders(_providers.value) }
    }

    fun updateWebProviderPricing(webProviderId: String, pricing: WebProviderPricing?) {
        _webProviders.update { list ->
            list.map { wp ->
                if (wp.id == webProviderId) wp.copy(pricing = pricing) else wp
            }
        }
        schedulePersist(webProvidersSavePending) { store.saveWebProviders(_webProviders.value) }
    }

    fun updateUsageDisplaySettings(convertToCny: Boolean, usdToCnyRate: Double) {
        val safeRate = usdToCnyRate.takeIf { it.isFinite() && it > 0.0 } ?: 7.2
        _settings.update { it.copy(usageConvertToCny = convertToCny, usageUsdToCnyRate = safeRate) }
        schedulePersist(settingsSavePending) { store.saveSettings(_settings.value) }
    }

    fun clearUsageLedger() {
        _usageEvents.value = emptyList()
        schedulePersist(usageLedgerSavePending) { store.saveUsageLedger(_usageEvents.value) }
    }

    private fun appendUsageEvent(event: UsageEvent) {
        _usageEvents.update { it + event }
        schedulePersist(usageLedgerSavePending) { store.saveUsageLedger(_usageEvents.value) }
    }

    private fun backfillUsageIfNeeded() {
        if (_settings.value.usageBackfilled) return
        val existing = _usageEvents.value
        val backfilled = if (existing.isEmpty() && _conversations.value.isNotEmpty()) {
            // Backfilled prices are persisted once, so they must use the on-disk registry.
            modelRegistry.ensureCacheLoaded()
            UsageLedgerSupport.buildBackfillEvents(
                conversations = _conversations.value,
                providers = _providers.value,
                activeWebProvider = activeWebProvider(),
                modelRegistry = modelRegistry,
            )
        } else {
            emptyList()
        }
        if (backfilled.isNotEmpty()) {
            _usageEvents.value = backfilled
            schedulePersist(usageLedgerSavePending) { store.saveUsageLedger(_usageEvents.value) }
        }
        _settings.update { it.copy(usageBackfilled = true) }
        schedulePersist(settingsSavePending) { store.saveSettings(_settings.value) }
    }

    companion object {
        private const val BILI_REFRESH_CHECK_INTERVAL_MS = 12L * 60L * 60L * 1000L
        private const val MAX_AGENT_RUN_LOGS = 100
    }
}
