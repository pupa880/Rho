package app.rho.core.model

import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
enum class UsageCurrency(val symbol: String, val code: String) {
    CNY("¥", "CNY"),
    USD("$", "USD"),
}

@Serializable
data class ModelPricing(
    val inputPerMillion: Double = 0.0,
    val outputPerMillion: Double = 0.0,
    val cacheReadPerMillion: Double? = null,
    val cacheWritePerMillion: Double? = null,
    val currency: UsageCurrency = UsageCurrency.USD,
    val source: CapabilitySource = CapabilitySource.REGISTRY,
) {
    /**
     * Estimates request cost in [currency]. Note: OpenAI/DeepSeek APIs already include
     * reasoning tokens inside `outputTokens`, so reasoning tokens are not double-counted.
     */
    fun estimateCost(usage: TokenUsage): Double {
        val rawInput = (usage.inputTokens ?: 0).coerceAtLeast(0)
        val cached = (usage.cachedInputTokens ?: 0).coerceAtLeast(0)
        val cacheMiss = (usage.cacheMissTokens ?: (rawInput - cached)).coerceAtLeast(0)
        val cacheWrite = (usage.extraDetails["cache_creation_input_tokens"] ?: 0).coerceAtLeast(0)
        val output = (usage.outputTokens ?: 0).coerceAtLeast(0)

        val readRate = cacheReadPerMillion ?: inputPerMillion
        val writeRate = cacheWritePerMillion ?: inputPerMillion

        val inputCost = cacheMiss * inputPerMillion / 1_000_000.0
        val cacheReadCost = cached * readRate / 1_000_000.0
        val cacheWriteCost = cacheWrite * writeRate / 1_000_000.0
        val outputCost = output * outputPerMillion / 1_000_000.0
        return (inputCost + cacheReadCost + cacheWriteCost + outputCost).coerceAtLeast(0.0)
    }

    val hasAnyRate: Boolean
        get() = inputPerMillion > 0.0 ||
            outputPerMillion > 0.0 ||
            (cacheReadPerMillion ?: 0.0) > 0.0 ||
            (cacheWritePerMillion ?: 0.0) > 0.0
}

@Serializable
data class WebProviderPricing(
    val searchPerThousand: Double = 0.0,
    val imageSearchPerThousand: Double? = null,
    val fetchPerThousand: Double = 0.0,
    val currency: UsageCurrency = UsageCurrency.CNY,
    val isManual: Boolean = false,
) {
    val effectiveImageSearchPerThousand: Double
        get() = imageSearchPerThousand ?: searchPerThousand

    fun estimateSearchCost(): Double = (searchPerThousand / 1_000.0).coerceAtLeast(0.0)
    fun estimateImageSearchCost(): Double = (effectiveImageSearchPerThousand / 1_000.0).coerceAtLeast(0.0)
    fun estimateFetchCost(): Double = (fetchPerThousand / 1_000.0).coerceAtLeast(0.0)
}

object BuiltInWebPricing {
    /**
     * Built-in defaults only include prices explicitly documented in presets; other providers
     * start unpriced with their native currency hint so we never invent fictional bills.
     */
    fun defaultFor(kind: WebProviderKind): WebProviderPricing? = when (kind) {
        WebProviderKind.DEEPSEEK -> WebProviderPricing(
            searchPerThousand = 5.0,
            imageSearchPerThousand = 5.0,
            fetchPerThousand = 5.0,
            currency = UsageCurrency.CNY,
            isManual = false,
        )
        else -> null
    }

    fun defaultCurrencyFor(kind: WebProviderKind): UsageCurrency = when (kind) {
        WebProviderKind.DEEPSEEK,
        WebProviderKind.BOCHA,
        WebProviderKind.ZHIPU,
        -> UsageCurrency.CNY
        WebProviderKind.TAVILY,
        WebProviderKind.EXA,
        WebProviderKind.FIRECRAWL,
        -> UsageCurrency.USD
    }
}

@Serializable
enum class UsageEventKind {
    LLM,
    WEB_SEARCH,
    WEB_IMAGE_SEARCH,
    WEB_FETCH,
}

@Serializable
data class UsageEvent(
    val id: String = UUID.randomUUID().toString(),
    val timestamp: Long = System.currentTimeMillis(),
    val kind: UsageEventKind,
    val conversationId: String? = null,
    val conversationTitle: String? = null,
    val providerId: String? = null,
    val providerName: String? = null,
    val modelId: String? = null,
    val source: String = SOURCE_CHAT,
    val inputTokens: Int = 0,
    val outputTokens: Int = 0,
    val cachedInputTokens: Int = 0,
    val cacheMissTokens: Int = 0,
    val reasoningTokens: Int = 0,
    val cacheWriteTokens: Int = 0,
    val totalTokens: Int = 0,
    /** Snapshot cost recorded at execution time; null means no price was configured. */
    val costAmount: Double? = null,
    val currency: UsageCurrency? = null,
    val isBackfilled: Boolean = false,
) {
    companion object {
        const val SOURCE_CHAT = "chat"
        const val SOURCE_RUN_JS = "run_js"
        const val SOURCE_BACKFILL = "backfill"
        const val SOURCE_AGENT_TASK = "agent_task"
        const val SOURCE_AGENT_COMPACT = "agent_compact"
    }
}

enum class UsageTimeRange(val label: String) {
    TODAY("今天"),
    LAST_7_DAYS("7天"),
    THIS_MONTH("本月"),
    ALL("全部"),
}
