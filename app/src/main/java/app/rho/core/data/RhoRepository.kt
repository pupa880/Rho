package app.rho.core.data

import app.rho.core.model.AgentSettings
import app.rho.core.model.AgentTask
import app.rho.core.model.AgentTaskRunLog
import app.rho.core.model.AppSettings
import app.rho.core.model.BuiltInToolId
import app.rho.core.model.ChatMessage
import app.rho.core.model.ConnectorCacheStats
import app.rho.core.model.ConnectorConfig
import app.rho.core.model.ConnectorId
import app.rho.core.model.Conversation
import app.rho.core.model.McpServerConfig
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProviderConfig
import app.rho.core.model.UsageEvent
import app.rho.core.model.WebProviderConfig
import app.rho.core.protocol.cli.VirtualCliRouter
import app.rho.core.protocol.connectors.device.DeviceDriver
import app.rho.core.protocol.llm.LlmHttpClientFactory
import app.rho.core.protocol.llm.LlmStreamEvent
import app.rho.core.protocol.llm.ToolCallInvocation
import app.rho.core.protocol.tools.ImageCompressor
import app.rho.core.protocol.tools.ImageReader
import app.rho.core.protocol.tools.ImageToolDriver
import app.rho.core.protocol.tools.PdfToolDriver
import app.rho.core.protocol.tools.TtsToolDriver
import app.rho.core.protocol.update.GitHubReleaseClient
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.OkHttpClient
import java.io.File

/**
 * Central application repository wiring domain coordinators for providers/settings ([providerStore]),
 * connector auth ([connectorAuth]), connectors/MCP/device ([connectorStore]), conversations/storage
 * ([conversationStore]), usage ledger ([usageStore]), agent data ([agentStore]), prompts
 * ([promptComposer]), and backups ([backupStore]).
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

    internal val providerStore = ProviderSettingsCoordinator(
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

    internal val connectorAuth = ConnectorAuthCoordinator(
        store = store,
        persistence = persistence,
        credentialStore = credentialStore,
        connectorCommandCache = connectorCommandCache,
        standardHttpClient = standardHttpClient,
        defaultUserAgentProvider = { providerStore.settings.value.defaultUserAgent },
    )

    internal val connectorStore = ConnectorCoordinator(
        store = store,
        persistence = persistence,
        credentialStore = credentialStore,
        authCoordinator = connectorAuth,
        connectorCommandCache = connectorCommandCache,
        standardHttpClient = standardHttpClient,
        deviceDriver = deviceDriver,
        pdfDriver = pdfDriver,
        imageDriver = imageDriver,
        ttsDriver = ttsDriver,
        settingsProvider = { providerStore.settings.value },
        updateSettings = providerStore::updateSettings,
    )

    internal val conversationStore = ConversationStorageCoordinator(
        dataDir = dataDir,
        cacheDir = cacheDir,
        store = store,
        persistence = persistence,
        pdfDriver = pdfDriver,
        settingsProvider = { providerStore.settings.value },
    )

    internal val usageStore = UsageCoordinator(
        store = store,
        persistence = persistence,
        modelRegistry = providerStore.modelRegistry,
        settingsProvider = { providerStore.settings.value },
        updateSettings = providerStore::updateSettings,
        conversationsProvider = { conversationStore.conversations.value },
        providersProvider = { providerStore.providers.value },
        activeWebProvider = providerStore::activeWebProvider,
    )

    /** Optional hook invoked whenever agent tasks or check-in settings change so Android schedulers resync. */
    @Volatile
    var onAgentScheduleChanged: (() -> Unit)? = null

    /** Set by foreground UI to avoid incrementing unread proactive badge when user is already viewing rho agent. */
    @Volatile
    var isRhoAgentActiveInForeground: Boolean = false

    internal val agentStore = AgentDataCoordinator(
        store = store,
        persistence = persistence,
        credentialStore = credentialStore,
        workspaceStorage = conversationStore.workspaceStorage,
        adapterFor = providerStore::adapterFor,
        deviceInteractionGate = connectorStore.deviceInteractionGate,
        settingsProvider = { providerStore.settings.value },
        providersProvider = { providerStore.providers.value },
        conversationsProvider = { conversationStore.conversations.value },
        upsertConversation = conversationStore::upsertConversation,
        findModel = providerStore::findModel,
        recordLlmUsage = usageStore::recordLlmUsage,
        dryRunProbeExecutor = { script, stateJson -> agentTaskExecutor.dryRunProbe(script, stateJson) },
        onScheduleChanged = { onAgentScheduleChanged?.invoke() },
        isRhoAgentActiveInForeground = { isRhoAgentActiveInForeground },
    )

    internal val promptComposer = SystemPromptComposer(
        cliRouter = connectorStore.cliRouter,
        connectorContextFor = connectorStore::connectorContextFor,
        activeWebProvider = providerStore::activeWebProvider,
        settingsProvider = { providerStore.settings.value },
        agentMemoryStore = agentStore.agentMemoryStore,
        agentTasksProvider = { agentStore.agentTasks.value },
        agentSettingsProvider = { agentStore.agentSettings.value },
    )

    internal val backupStore = BackupCoordinator(
        credentialStore = credentialStore,
        providerCoordinator = providerStore,
        connectorAuthCoordinator = connectorAuth,
        conversationCoordinator = conversationStore,
        agentCoordinator = agentStore,
        onAgentScheduleChanged = { onAgentScheduleChanged?.invoke() },
    )

    private val imageReader = ImageReader(
        standardHttpClient,
        compressor = imageCompressor,
        imageDriver = imageDriver,
    )

    private val toolExecutor = BuiltInToolExecutor(
        webToolClient = providerStore.webToolClient,
        cliRouter = connectorStore.cliRouter,
        imageReader = imageReader,
        toolImageStorage = conversationStore.toolImageStorage,
        imageCompressor = imageCompressor,
    )

    val modelRegistry: ModelRegistry = providerStore.modelRegistry
    val coolapkVerificationRequested = connectorAuth.coolapkVerificationRequested
    val mcpServers: StateFlow<List<McpServerConfig>> = connectorStore.mcpServers
    val devicePendingPrompt = connectorStore.devicePendingPrompt
    val workspaceStorage: SessionWorkspaceStorage = conversationStore.workspaceStorage
    val agentMemoryStore: AgentMemoryStore = agentStore.agentMemoryStore
    val agentCompactionService: AgentCompactionService = agentStore.agentCompactionService
    val agentTaskExecutor: AgentTaskExecutor = AgentTaskExecutor(repository = this)
    val connectorCacheStats: StateFlow<ConnectorCacheStats> = connectorStore.connectorCacheStats
    val cliRouter: VirtualCliRouter = connectorStore.cliRouter
    val providers: StateFlow<List<ProviderConfig>> = providerStore.providers
    val webProviders: StateFlow<List<WebProviderConfig>> = providerStore.webProviders
    val connectorConfigs: StateFlow<Map<ConnectorId, ConnectorConfig>> = connectorAuth.connectorConfigs
    val conversations: StateFlow<List<Conversation>> = conversationStore.conversations
    val settings: StateFlow<AppSettings> = providerStore.settings
    val usageEvents: StateFlow<List<UsageEvent>> = usageStore.usageEvents
    val agentSettings: StateFlow<AgentSettings> = agentStore.agentSettings
    val agentTasks: StateFlow<List<AgentTask>> = agentStore.agentTasks
    val agentTaskRunLogs: StateFlow<List<AgentTaskRunLog>> = agentStore.agentTaskRunLogs

    init {
        conversationStore.persistInitialNormalizationIfNeeded()
        providerStore.migrateWorkspaceDefaultIfNeeded()
        usageStore.backfillUsageIfNeeded()
    }

    /** Waits until all queued async persistence writes have completed (useful for tests/shutdown). */
    suspend fun flushPersistence() = persistence.flush(::flushConversationsIfDirty)

    /** Schedules an async save if throttled conversation updates haven't been flushed yet (e.g. onStop). */
    fun flushConversationsIfDirty() = conversationStore.flushConversationsIfDirty()

    /** Cross-coordinator built-in tool execution uniting workspace, connectors, agent CLI, and usage ledger. */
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
            activeWebProvider = providerStore.activeWebProvider(),
            defaultUserAgent = settings.value.defaultUserAgent,
            enabledTools = enabledTools,
            enabledConnectors = enabledConnectors,
            connectorContextFor = connectorStore::connectorContextFor,
            quickJsConfig = settings.value.quickJsConfig,
            curlConfig = settings.value.curlConfig,
            conversationId = conversationId,
            workspaceFs = if (BuiltInToolId.WORKSPACE in enabledTools) workspaceStorage.workspaceFsFor(conversationId) else null,
            agentCliRuntime = if (conversationId == Conversation.RHO_AGENT_ID) agentStore.agentCliRuntime else null,
            secretResolver = if (conversationId == Conversation.RHO_AGENT_ID) agentStore::resolveAgentSecret else null,
            onProgress = onProgress,
            onWebUsageRecorded = { kind, webProvider, source ->
                usageStore.recordWebUsage(kind, webProvider, conversationId, conversationTitle, source)
            },
        ),
    )

    /** Cross-coordinator LLM streaming uniting provider adapters and persisted tool-image resolution. */
    fun streamReply(
        conversation: Conversation,
        provider: ProviderConfig,
        model: ModelConfig,
        messages: List<ChatMessage> = conversation.activeMessages(),
        options: StreamReplyOptions = StreamReplyOptions(),
    ): Flow<LlmStreamEvent> = providerStore.streamReply(
        conversation = conversation,
        provider = provider,
        model = model,
        messages = messages,
        options = options,
        defaultToolImageResolver = conversationStore::loadToolImageAttachment,
    )
}
