package app.rho.core.data

import app.rho.core.model.BuiltInToolId
import app.rho.core.model.BuiltInWebPricing
import app.rho.core.model.CapabilitySource
import app.rho.core.model.ContentBlock
import app.rho.core.model.Conversation
import app.rho.core.model.MessageRole
import app.rho.core.model.ModelConfig
import app.rho.core.model.ModelPricing
import app.rho.core.model.ProviderConfig
import app.rho.core.model.TokenUsage
import app.rho.core.model.ToolCallStatus
import app.rho.core.model.UsageEvent
import app.rho.core.model.UsageEventKind
import app.rho.core.model.WebProviderConfig
import app.rho.core.model.WebProviderPricing

internal data class LlmUsageEventParams(
    val conversationId: String?,
    val conversationTitle: String?,
    val provider: ProviderConfig?,
    val providerId: String?,
    val providerName: String?,
    val modelId: String?,
    val usage: TokenUsage,
    val pricing: ModelPricing?,
    val source: String,
    val timestamp: Long = System.currentTimeMillis(),
    val isBackfilled: Boolean = false,
)

internal object UsageLedgerSupport {

    fun resolveModelPricing(
        provider: ProviderConfig,
        model: ModelConfig,
        modelRegistry: ModelRegistry,
    ): ModelPricing? {
        val explicit = model.pricing
        if (explicit != null && explicit.source == CapabilitySource.MANUAL) {
            return explicit
        }
        return explicit ?: modelRegistry.lookupPricing(
            modelId = model.id,
            providerBaseUrl = provider.baseUrl,
            providerName = provider.name,
        )
    }

    fun resolveWebProviderPricing(provider: WebProviderConfig): WebProviderPricing? =
        provider.pricing ?: BuiltInWebPricing.defaultFor(provider.kind)

    fun buildLlmEvent(params: LlmUsageEventParams): UsageEvent? {
        val usage = params.usage
        if (!usage.hasAnyValue) return null
        val rawInput = (usage.inputTokens ?: 0).coerceAtLeast(0)
        val cached = (usage.cachedInputTokens ?: 0).coerceAtLeast(0)
        val cacheMiss = (usage.cacheMissTokens ?: (rawInput - cached)).coerceAtLeast(0)
        val cacheWrite = (usage.extraDetails["cache_creation_input_tokens"] ?: 0).coerceAtLeast(0)
        val reasoning = (usage.reasoningTokens ?: 0).coerceAtLeast(0)
        val output = (usage.outputTokens ?: 0).coerceAtLeast(0)
        val total = (usage.effectiveTotalTokens ?: (rawInput + output)).coerceAtLeast(0)
        if (total == 0 && rawInput == 0 && output == 0) return null

        val pricing = params.pricing
        val cost = pricing?.takeIf { it.hasAnyRate }?.estimateCost(usage)
        val currency = if (cost != null) pricing.currency else null

        return UsageEvent(
            timestamp = params.timestamp,
            kind = UsageEventKind.LLM,
            conversationId = params.conversationId,
            conversationTitle = params.conversationTitle,
            providerId = params.provider?.id ?: params.providerId,
            providerName = params.provider?.name ?: params.providerName,
            modelId = params.modelId,
            source = params.source,
            inputTokens = rawInput,
            outputTokens = output,
            cachedInputTokens = cached,
            cacheMissTokens = cacheMiss,
            reasoningTokens = reasoning,
            cacheWriteTokens = cacheWrite,
            totalTokens = total,
            costAmount = cost,
            currency = currency,
            isBackfilled = params.isBackfilled,
        )
    }

    fun buildWebEvent(
        kind: UsageEventKind,
        provider: WebProviderConfig?,
        conversationId: String?,
        conversationTitle: String?,
        source: String,
        timestamp: Long = System.currentTimeMillis(),
        isBackfilled: Boolean = false,
    ): UsageEvent {
        val pricing = provider?.let { resolveWebProviderPricing(it) }
        val cost = when {
            pricing == null -> null
            kind == UsageEventKind.WEB_SEARCH && pricing.searchPerThousand > 0.0 -> pricing.estimateSearchCost()
            kind == UsageEventKind.WEB_IMAGE_SEARCH && pricing.effectiveImageSearchPerThousand > 0.0 -> pricing.estimateImageSearchCost()
            kind == UsageEventKind.WEB_FETCH && pricing.fetchPerThousand > 0.0 -> pricing.estimateFetchCost()
            else -> null
        }
        return UsageEvent(
            timestamp = timestamp,
            kind = kind,
            conversationId = conversationId,
            conversationTitle = conversationTitle,
            providerId = provider?.id,
            providerName = provider?.name ?: "历史搜索",
            source = source,
            costAmount = cost,
            currency = if (cost != null) pricing?.currency else null,
            isBackfilled = isBackfilled,
        )
    }

    /**
     * One-time backfill scanning all persisted conversation nodes (including forks/regenerations)
     * so users immediately see existing token & tool history after upgrading.
     */
    fun buildBackfillEvents(
        conversations: List<Conversation>,
        providers: List<ProviderConfig>,
        activeWebProvider: WebProviderConfig?,
        modelRegistry: ModelRegistry,
    ): List<UsageEvent> {
        val providerById = providers.associateBy { it.id }
        val events = ArrayList<UsageEvent>()

        for (conv in conversations) {
            for (msg in conv.nodes.values) {
                if (msg.role != MessageRole.ASSISTANT) continue
                val usage = msg.usage
                if (usage != null && usage.hasAnyValue) {
                    val prov = msg.providerId?.let { providerById[it] }
                    val model = msg.modelId?.let { id -> prov?.models?.firstOrNull { it.id == id } }
                    val pricing = when {
                        prov != null && model != null -> resolveModelPricing(prov, model, modelRegistry)
                        msg.modelId != null -> modelRegistry.lookupPricing(
                            modelId = msg.modelId,
                            providerBaseUrl = prov?.baseUrl,
                            providerName = prov?.name,
                        )
                        else -> null
                    }
                    buildLlmEvent(
                        LlmUsageEventParams(
                            conversationId = conv.id,
                            conversationTitle = conv.title,
                            provider = prov,
                            providerId = msg.providerId,
                            providerName = prov?.name,
                            modelId = msg.modelId,
                            usage = usage,
                            pricing = pricing,
                            source = UsageEvent.SOURCE_BACKFILL,
                            timestamp = msg.createdAt,
                            isBackfilled = true,
                        ),
                    )?.let { events.add(it) }
                }

                for (blk in msg.blocks) {
                    if (blk !is ContentBlock.ToolCallBlock) continue
                    if (blk.status != ToolCallStatus.DONE) continue
                    val toolId = BuiltInToolId.fromApiName(blk.name) ?: continue
                    val kind = when (toolId) {
                        BuiltInToolId.WEB_SEARCH -> UsageEventKind.WEB_SEARCH
                        BuiltInToolId.WEB_IMAGE_SEARCH -> UsageEventKind.WEB_IMAGE_SEARCH
                        BuiltInToolId.WEB_FETCH -> UsageEventKind.WEB_FETCH
                        BuiltInToolId.WORKSPACE, BuiltInToolId.CURL, BuiltInToolId.READ_IMAGE, BuiltInToolId.RUN_JS -> continue
                    }
                    events.add(
                        buildWebEvent(
                            kind = kind,
                            provider = activeWebProvider,
                            conversationId = conv.id,
                            conversationTitle = conv.title,
                            source = UsageEvent.SOURCE_BACKFILL,
                            timestamp = msg.createdAt,
                            isBackfilled = true,
                        )
                    )
                }
            }
        }
        return events.sortedBy { it.timestamp }
    }
}
