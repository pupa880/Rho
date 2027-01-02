package app.rho.core.data

import app.rho.core.model.AppSettings
import app.rho.core.model.Conversation
import app.rho.core.model.ModelConfig
import app.rho.core.model.ModelPricing
import app.rho.core.model.ProviderConfig
import app.rho.core.model.TokenUsage
import app.rho.core.model.UsageEvent
import app.rho.core.model.UsageEventKind
import app.rho.core.model.WebProviderConfig
import app.rho.core.model.WebProviderPricing
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coordinates token/web usage event recording, model/web pricing resolution,
 * one-time historical ledger backfill, and ledger clearing.
 */
internal class UsageCoordinator(
    private val store: JsonStore,
    private val persistence: PersistenceScheduler,
    private val modelRegistry: ModelRegistry,
    private val settingsProvider: () -> AppSettings,
    private val updateSettings: ((AppSettings) -> AppSettings) -> Unit,
    private val conversationsProvider: () -> List<Conversation>,
    private val providersProvider: () -> List<ProviderConfig>,
    private val activeWebProvider: () -> WebProviderConfig?,
) {
    private val usageLedgerSavePending = AtomicBoolean(false)

    private val _usageEvents = MutableStateFlow(store.loadUsageLedger())
    val usageEvents: StateFlow<List<UsageEvent>> = _usageEvents.asStateFlow()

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
            LlmUsageEventParams(
                conversationId = conversationId,
                conversationTitle = conversationTitle,
                provider = provider,
                providerId = provider.id,
                providerName = provider.name,
                modelId = model.id,
                usage = usage,
                pricing = pricing,
                source = source,
            ),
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

    fun clearUsageLedger() {
        _usageEvents.value = emptyList()
        persistence.schedule(usageLedgerSavePending) { store.saveUsageLedger(_usageEvents.value) }
    }

    fun backfillUsageIfNeeded() {
        if (settingsProvider().usageBackfilled) return
        val existing = _usageEvents.value
        val conversations = conversationsProvider()
        val backfilled = if (existing.isEmpty() && conversations.isNotEmpty()) {
            // Backfilled prices are persisted once, so they must use the on-disk registry.
            modelRegistry.ensureCacheLoaded()
            UsageLedgerSupport.buildBackfillEvents(
                conversations = conversations,
                providers = providersProvider(),
                activeWebProvider = activeWebProvider(),
                modelRegistry = modelRegistry,
            )
        } else {
            emptyList()
        }
        if (backfilled.isNotEmpty()) {
            _usageEvents.value = backfilled
            persistence.schedule(usageLedgerSavePending) { store.saveUsageLedger(_usageEvents.value) }
        }
        updateSettings { it.copy(usageBackfilled = true) }
    }

    private fun appendUsageEvent(event: UsageEvent) {
        _usageEvents.update { it + event }
        persistence.schedule(usageLedgerSavePending) { store.saveUsageLedger(_usageEvents.value) }
    }
}
