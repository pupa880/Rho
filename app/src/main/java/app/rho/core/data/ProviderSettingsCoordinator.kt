package app.rho.core.data
import app.rho.core.model.ModelTestResult

import app.rho.core.model.AppReleaseInfo
import app.rho.core.model.AppSettings
import app.rho.core.model.AppUpdateCheckResult
import app.rho.core.model.BuiltInToolId
import app.rho.core.model.ChatMessage
import app.rho.core.model.Conversation
import app.rho.core.model.LlmProtocolType
import app.rho.core.model.ModelCapabilities
import app.rho.core.model.ModelConfig
import app.rho.core.model.ModelPricing
import app.rho.core.model.ProviderConfig
import app.rho.core.model.WebFetchResponse
import app.rho.core.model.WebProviderConfig
import app.rho.core.model.WebProviderPricing
import app.rho.core.model.WebSearchResponse
import app.rho.core.protocol.connectors.web.WebToolClient
import app.rho.core.model.DiscoveredModel
import app.rho.core.protocol.llm.LlmChatRequest
import app.rho.core.protocol.llm.LlmProtocolAdapter
import app.rho.core.protocol.llm.LlmStreamEvent
import app.rho.core.protocol.llm.ModelsFetcher
import app.rho.core.protocol.llm.OpenAiChatAdapter
import app.rho.core.protocol.llm.OpenAiResponsesAdapter
import app.rho.core.protocol.llm.ToolImageResolver
import app.rho.core.protocol.update.GitHubReleaseClient
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coordinates LLM providers, web search/fetch providers, global app settings,
 * model registry/discovery, connectivity testing, streaming replies, and app update checks.
 */
internal class ProviderSettingsCoordinator(
    dataDir: File,
    private val store: JsonStore,
    private val persistence: PersistenceScheduler,
    httpClient: OkHttpClient,
    standardHttpClient: OkHttpClient,
    deferModelCache: Boolean,
    releaseClient: GitHubReleaseClient?,
) {
    private val providersSavePending = AtomicBoolean(false)
    private val webProvidersSavePending = AtomicBoolean(false)
    private val settingsSavePending = AtomicBoolean(false)

    val modelRegistry = ModelRegistry(
        cacheFile = File(dataDir, "models_dev_cache.json"),
        deferCache = deferModelCache,
        httpClient = standardHttpClient,
    )
    private val modelsFetcher = ModelsFetcher(standardHttpClient)
    private val githubReleaseClient = releaseClient ?: GitHubReleaseClient(standardHttpClient)
    private val chatAdapter = OpenAiChatAdapter(httpClient)
    private val responsesAdapter = OpenAiResponsesAdapter(httpClient)
    val webToolClient = WebToolClient(standardHttpClient)
    private val connectivityTester = ModelConnectivityTester()

    private val _providers = MutableStateFlow(store.loadProviders())
    val providers: StateFlow<List<ProviderConfig>> = _providers.asStateFlow()

    private val _webProviders = MutableStateFlow(store.loadWebProviders())
    val webProviders: StateFlow<List<WebProviderConfig>> = _webProviders.asStateFlow()

    private val _settings = MutableStateFlow(store.loadSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    fun adapterFor(protocol: LlmProtocolType): LlmProtocolAdapter = when (protocol) {
        LlmProtocolType.OPENAI_CHAT -> chatAdapter
        LlmProtocolType.OPENAI_RESPONSES -> responsesAdapter
    }

    fun migrateWorkspaceDefaultIfNeeded() {
        val current = _settings.value
        if (current.workspaceDefaultMigrated) return
        val nextTools = current.defaultEnabledTools + BuiltInToolId.WORKSPACE
        _settings.value = current.copy(
            defaultEnabledTools = nextTools,
            workspaceDefaultMigrated = true,
        )
        persistence.schedule(settingsSavePending) { store.saveSettings(_settings.value) }
    }

    fun upsertProvider(provider: ProviderConfig) {
        _providers.update { list ->
            val next = list.toMutableList()
            val idx = next.indexOfFirst { it.id == provider.id }
            if (idx >= 0) next[idx] = provider else next.add(provider)
            next
        }
        persistence.schedule(providersSavePending) { store.saveProviders(_providers.value) }
    }

    fun deleteProvider(providerId: String) {
        _providers.update { list ->
            list.filterNot { it.id == providerId }
        }
        persistence.schedule(providersSavePending) { store.saveProviders(_providers.value) }
    }

    fun upsertWebProvider(config: WebProviderConfig, activate: Boolean? = null) {
        _webProviders.update { list ->
            val next = list.toMutableList()
            val idx = next.indexOfFirst { it.id == config.id }
            if (idx >= 0) next[idx] = config else next.add(config)
            next
        }
        persistence.schedule(webProvidersSavePending) { store.saveWebProviders(_webProviders.value) }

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
        persistence.schedule(webProvidersSavePending) { store.saveWebProviders(_webProviders.value) }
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

    fun effectiveSupportsTools(provider: ProviderConfig, model: ModelConfig): Boolean {
        model.capabilities.supportsTools?.let { return it }
        return lookupCapabilities(model.id, provider.baseUrl, provider.name)?.supportsTools == true
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        _settings.update { current -> transform(current) }
        persistence.schedule(settingsSavePending) { store.saveSettings(_settings.value) }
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

    fun streamReply(
        conversation: Conversation,
        provider: ProviderConfig,
        model: ModelConfig,
        messages: List<ChatMessage>,
        options: StreamReplyOptions,
        defaultToolImageResolver: ToolImageResolver,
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
            toolImageResolver = options.toolImageResolver ?: defaultToolImageResolver,
            tools = options.tools,
            toolExchanges = options.toolExchanges,
            workspaceEnabled = options.workspaceEnabled,
            readImageEnabled = options.readImageEnabled,
        )
        return adapter.streamChat(request)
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
        persistence.schedule(providersSavePending) { store.saveProviders(_providers.value) }
    }

    fun updateWebProviderPricing(webProviderId: String, pricing: WebProviderPricing?) {
        _webProviders.update { list ->
            list.map { wp ->
                if (wp.id == webProviderId) wp.copy(pricing = pricing) else wp
            }
        }
        persistence.schedule(webProvidersSavePending) { store.saveWebProviders(_webProviders.value) }
    }

    fun updateUsageDisplaySettings(convertToCny: Boolean, usdToCnyRate: Double) {
        val safeRate = usdToCnyRate.takeIf { it.isFinite() && it > 0.0 } ?: 7.2
        _settings.update { it.copy(usageConvertToCny = convertToCny, usageUsdToCnyRate = safeRate) }
        persistence.schedule(settingsSavePending) { store.saveSettings(_settings.value) }
    }

    fun replaceFromBackup(
        nextProviders: List<ProviderConfig>,
        nextWebProviders: List<WebProviderConfig>,
        nextSettings: AppSettings,
    ) {
        _providers.value = nextProviders
        _webProviders.value = nextWebProviders
        _settings.value = nextSettings
        persistence.schedule(providersSavePending) { store.saveProviders(_providers.value) }
        persistence.schedule(webProvidersSavePending) { store.saveWebProviders(_webProviders.value) }
        persistence.schedule(settingsSavePending) { store.saveSettings(_settings.value) }
    }
}
