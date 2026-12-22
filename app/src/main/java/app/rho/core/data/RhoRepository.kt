package app.rho.core.data

import app.rho.core.model.AppSettings
import app.rho.core.model.ChatMessage
import app.rho.core.model.ConnectorConfig
import app.rho.core.model.ConnectorId
import app.rho.core.model.ConnectorPermission
import app.rho.core.model.Conversation
import app.rho.core.model.LlmProtocolType
import app.rho.core.model.MessageRole
import app.rho.core.model.ModelCapabilities
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProviderConfig
import app.rho.core.model.TokenUsage
import app.rho.core.model.ToolDefinition
import app.rho.core.model.WebFetchResponse
import app.rho.core.model.WebProviderConfig
import app.rho.core.model.WebSearchResponse
import app.rho.core.protocol.AttachmentDataUrlResolver
import app.rho.core.protocol.BiliApiClient
import app.rho.core.protocol.BiliConnector
import app.rho.core.protocol.BiliNavInfo
import app.rho.core.protocol.ConnectorExecutionContext
import app.rho.core.protocol.DiscoveredModel
import app.rho.core.protocol.LlmChatRequest
import app.rho.core.protocol.LlmHttpClientFactory
import app.rho.core.protocol.LlmProtocolAdapter
import app.rho.core.protocol.LlmStreamEvent
import app.rho.core.protocol.ModelsFetcher
import app.rho.core.protocol.OpenAiChatAdapter
import app.rho.core.protocol.OpenAiResponsesAdapter
import app.rho.core.protocol.ToolCallExecutionResult
import app.rho.core.protocol.ToolCallInvocation
import app.rho.core.protocol.ToolLoopExchange
import app.rho.core.protocol.VirtualCliRouter
import app.rho.core.protocol.WebToolClient
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.OkHttpClient
import java.io.File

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
)

/**
 * Central application repository coordinating persistence, protocol adapters, metadata lookup,
 * built-in tool execution, and connectivity probes.
 */
class RhoRepository(
    dataDir: File,
    httpClient: OkHttpClient = LlmHttpClientFactory.create(),
    private val credentialStore: ConnectorCredentialStore = InMemoryConnectorCredentialStore(),
) {
    private val store = JsonStore(dataDir)
    private val standardHttpClient: OkHttpClient = LlmHttpClientFactory.createStandard(httpClient)

    val modelRegistry = ModelRegistry(
        cacheFile = File(dataDir, "models_dev_cache.json"),
        httpClient = standardHttpClient,
    )
    private val modelsFetcher = ModelsFetcher(standardHttpClient)
    private val chatAdapter = OpenAiChatAdapter(httpClient)
    private val responsesAdapter = OpenAiResponsesAdapter(httpClient)
    private val webToolClient = WebToolClient(standardHttpClient)
    private val biliApiClient = BiliApiClient(standardHttpClient)
    private val biliConnector = BiliConnector(biliApiClient)
    val cliRouter = VirtualCliRouter(listOf(biliConnector))
    private val toolExecutor = BuiltInToolExecutor(webToolClient, cliRouter)
    private val connectivityTester = ModelConnectivityTester()

    private val _providers = MutableStateFlow(store.loadProviders())
    val providers: StateFlow<List<ProviderConfig>> = _providers.asStateFlow()

    private val _webProviders = MutableStateFlow(store.loadWebProviders())
    val webProviders: StateFlow<List<WebProviderConfig>> = _webProviders.asStateFlow()

    private val _connectorConfigs = MutableStateFlow(loadNormalizedConnectorConfigs())
    val connectorConfigs: StateFlow<Map<ConnectorId, ConnectorConfig>> = _connectorConfigs.asStateFlow()

    private val _conversations = MutableStateFlow(
        store.loadConversations()
            .filter { !it.isEmpty }
            .sortedByDescending { it.updatedAt }
    )
    val conversations: StateFlow<List<Conversation>> = _conversations.asStateFlow()

    private val _settings = MutableStateFlow(store.loadSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private fun adapterFor(protocol: LlmProtocolType): LlmProtocolAdapter = when (protocol) {
        LlmProtocolType.OPENAI_CHAT -> chatAdapter
        LlmProtocolType.OPENAI_RESPONSES -> responsesAdapter
    }

    fun upsertProvider(provider: ProviderConfig) {
        var snapshot = emptyList<ProviderConfig>()
        _providers.update { list ->
            val next = list.toMutableList()
            val idx = next.indexOfFirst { it.id == provider.id }
            if (idx >= 0) next[idx] = provider else next.add(provider)
            snapshot = next
            next
        }
        store.saveProviders(snapshot)
    }

    fun deleteProvider(providerId: String) {
        var snapshot = emptyList<ProviderConfig>()
        _providers.update { list ->
            val next = list.filterNot { it.id == providerId }
            snapshot = next
            next
        }
        store.saveProviders(snapshot)
    }

    fun upsertWebProvider(config: WebProviderConfig, activate: Boolean? = null) {
        var snapshot = emptyList<WebProviderConfig>()
        _webProviders.update { list ->
            val next = list.toMutableList()
            val idx = next.indexOfFirst { it.id == config.id }
            if (idx >= 0) next[idx] = config else next.add(config)
            snapshot = next
            next
        }
        store.saveWebProviders(snapshot)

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
        var snapshot = emptyList<WebProviderConfig>()
        _webProviders.update { list ->
            val next = list.filterNot { it.id == id }
            snapshot = next
            next
        }
        store.saveWebProviders(snapshot)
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

    suspend fun executeBuiltInTool(
        invocation: ToolCallInvocation,
        enabledConnectors: Set<ConnectorId> = emptySet(),
    ): ExecutedToolResult =
        toolExecutor.execute(
            invocation = invocation,
            activeWebProvider = activeWebProvider(),
            defaultUserAgent = _settings.value.defaultUserAgent,
            enabledConnectors = enabledConnectors,
            connectorContextFor = ::connectorContextFor,
        )

    fun permissionsForConnector(id: ConnectorId): List<ConnectorPermission> =
        cliRouter.connectorFor(id)?.permissions.orEmpty()

    fun connectorHowItWorksText(id: ConnectorId): String =
        cliRouter.connectorFor(id)?.howItWorksText().orEmpty()

    fun connectorContextFor(id: ConnectorId): ConnectorExecutionContext {
        val cfg = _connectorConfigs.value[id] ?: ConnectorConfig(id = id)
        val perms = permissionsForConnector(id)
        val hasSecret = !credentialStore.getSecret(id).isNullOrBlank()
        return ConnectorExecutionContext(
            isLoggedIn = cfg.isLoggedIn && hasSecret,
            grantedPermissions = cfg.effectivePermissions(perms),
            defaultUserAgent = _settings.value.defaultUserAgent,
            cookieProvider = { credentialStore.getSecret(id) },
        )
    }

    fun buildConnectorSystemPrompt(enabledConnectors: Set<ConnectorId>): String =
        cliRouter.buildSystemPromptSection(
            enabledConnectors = enabledConnectors,
            contextFor = ::connectorContextFor,
        )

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

    suspend fun saveBiliCookie(rawCookie: String): Result<BiliNavInfo> {
        val cleaned = rawCookie.trim()
        if (cleaned.isEmpty()) {
            return Result.failure(IllegalArgumentException("Cookie 为空，请完成登录后再试"))
        }
        val navResult = biliApiClient.fetchNavInfo(cleaned, _settings.value.defaultUserAgent)
        return navResult.map { nav ->
            if (!nav.isLogin) {
                throw IllegalStateException("未检测到有效的 B 站登录态，请确认已完成登录")
            }
            credentialStore.saveSecret(ConnectorId.BILIBILI, cleaned)
            updateConnectorConfig(ConnectorId.BILIBILI) { current ->
                current.copy(
                    isLoggedIn = true,
                    accountLabel = nav.uname ?: nav.mid?.let { "UID $it" },
                    updatedAt = System.currentTimeMillis(),
                )
            }
            nav
        }
    }

    fun logoutConnector(id: ConnectorId) {
        credentialStore.clearSecret(id)
        updateConnectorConfig(id) { current ->
            current.copy(
                isLoggedIn = false,
                accountLabel = null,
                updatedAt = System.currentTimeMillis(),
            )
        }
    }

    private fun updateConnectorConfig(id: ConnectorId, transform: (ConnectorConfig) -> ConnectorConfig) {
        var snapshot: List<ConnectorConfig> = emptyList()
        _connectorConfigs.update { currentMap ->
            val base = currentMap[id] ?: ConnectorConfig(id = id)
            val nextMap = LinkedHashMap(currentMap)
            nextMap[id] = transform(base)
            snapshot = nextMap.values.toList()
            nextMap
        }
        store.saveConnectors(snapshot)
    }

    private fun loadNormalizedConnectorConfigs(): Map<ConnectorId, ConnectorConfig> {
        val loaded = store.loadConnectors().associateBy { it.id }
        val result = LinkedHashMap<ConnectorId, ConnectorConfig>()
        for (id in ConnectorId.entries) {
            val existing = loaded[id] ?: ConnectorConfig(id = id)
            val hasSecret = !credentialStore.getSecret(id).isNullOrBlank()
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
        var snapshot = _settings.value
        _settings.update { current ->
            val next = transform(current)
            snapshot = next
            next
        }
        store.saveSettings(snapshot)
    }

    fun upsertConversation(conversation: Conversation, persist: Boolean = true) {
        // Never persist empty placeholder conversations into the history list.
        if (conversation.isEmpty) return
        val withTitle = if (!conversation.isTitleCustom && conversation.title == "新对话") {
            val firstUserText = conversation.activeMessages()
                .firstOrNull { it.role == MessageRole.USER }
                ?.plainText
                ?.trim()
                ?.replace("\n", " ")
            if (!firstUserText.isNullOrEmpty()) {
                conversation.copy(title = firstUserText.take(28))
            } else {
                conversation
            }
        } else {
            conversation
        }
        var snapshot = emptyList<Conversation>()
        _conversations.update { list ->
            val next = list.toMutableList()
            val idx = next.indexOfFirst { it.id == withTitle.id }
            if (idx >= 0) next[idx] = withTitle else next.add(withTitle)
            val sorted = next.sortedByDescending { it.updatedAt }
            snapshot = sorted
            sorted
        }
        if (persist) {
            store.saveConversations(snapshot)
        }
    }

    fun deleteConversation(conversationId: String) {
        var snapshot = emptyList<Conversation>()
        _conversations.update { list ->
            val next = list.filterNot { it.id == conversationId }
            snapshot = next
            next
        }
        store.saveConversations(snapshot)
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

    suspend fun refreshModelRegistry(): Result<Int> {
        val res = modelRegistry.refreshFromModelsDev(userAgent = _settings.value.defaultUserAgent)
        res.onSuccess {
            updateSettings { it.copy(registryUpdatedAt = System.currentTimeMillis()) }
        }
        return res
    }

    fun findModel(providerId: String?, modelId: String?): Pair<ProviderConfig, ModelConfig>? {
        if (providerId == null || modelId == null) return null
        val provider = _providers.value.firstOrNull { it.id == providerId && it.enabled } ?: return null
        val model = provider.models.firstOrNull { it.id == modelId } ?: return null
        return provider to model
    }

    fun streamReply(
        conversation: Conversation,
        provider: ProviderConfig,
        model: ModelConfig,
        messages: List<ChatMessage> = conversation.activeMessages(),
        attachmentDataUrlResolver: AttachmentDataUrlResolver = { null },
        tools: List<ToolDefinition> = emptyList(),
        toolExchanges: List<ToolLoopExchange> = emptyList(),
        systemPromptOverride: String? = null,
        previousResponseIdOverride: String? = null,
    ): Flow<LlmStreamEvent> {
        val adapter = adapterFor(provider.protocol)
        val previousResponseId = if (provider.protocol == LlmProtocolType.OPENAI_RESPONSES) {
            previousResponseIdOverride ?: Conversation.lastResponseIdIn(messages, provider.id, model.id)
        } else {
            null
        }
        val request = LlmChatRequest(
            provider = provider,
            model = model,
            messages = messages,
            systemPrompt = systemPromptOverride ?: conversation.systemPrompt,
            reasoningEffort = conversation.reasoningEffort,
            previousResponseId = previousResponseId,
            defaultUserAgent = _settings.value.defaultUserAgent,
            attachmentDataUrlResolver = attachmentDataUrlResolver,
            tools = tools,
            toolExchanges = toolExchanges,
        )
        return adapter.streamChat(request)
    }
}
