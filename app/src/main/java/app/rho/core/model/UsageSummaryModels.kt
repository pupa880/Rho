package app.rho.core.model

data class CurrencyTotals(
    val cny: Double = 0.0,
    val usd: Double = 0.0,
) {
    operator fun plus(other: CurrencyTotals): CurrencyTotals =
        CurrencyTotals(cny = cny + other.cny, usd = usd + other.usd)

    fun toConvertedCny(usdToCnyRate: Double): Double = cny + usd * usdToCnyRate

    val hasAny: Boolean
        get() = cny > 0.0 || usd > 0.0
}

data class UsageTrendBucket(
    val label: String,
    val totalTokens: Long,
    val webCalls: Int,
    val totals: CurrencyTotals,
)

data class ConversationUsageSummary(
    val conversationId: String,
    val title: String,
    val isDeleted: Boolean,
    val llmRequests: Int,
    val webSearches: Int,
    val webImageSearches: Int = 0,
    val webFetches: Int,
    val inputTokens: Long,
    val outputTokens: Long,
    val totalTokens: Long,
    val totals: CurrencyTotals,
    val unpricedCount: Int,
    val lastTimestamp: Long,
)

data class ModelUsageSummary(
    val key: String,
    val providerId: String?,
    val providerName: String,
    val modelId: String,
    val requestCount: Int,
    val inputTokens: Long,
    val outputTokens: Long,
    val cachedInputTokens: Long,
    val totalTokens: Long,
    val totals: CurrencyTotals,
    val unpricedCount: Int,
) {
    val cacheHitRatio: Float
        get() = if (inputTokens > 0L) (cachedInputTokens.toFloat() / inputTokens.toFloat()).coerceIn(0f, 1f) else 0f
}

data class WebProviderUsageSummary(
    val key: String,
    val providerId: String?,
    val providerName: String,
    val searchCount: Int,
    val imageSearchCount: Int = 0,
    val fetchCount: Int,
    val jsBridgeCount: Int,
    val totals: CurrencyTotals,
    val unpricedCount: Int,
)

data class UsageOverview(
    val range: UsageTimeRange,
    val eventCount: Int,
    val llmRequests: Int,
    val webSearches: Int,
    val webImageSearches: Int = 0,
    val webFetches: Int,
    val inputTokens: Long,
    val outputTokens: Long,
    val cachedInputTokens: Long,
    val reasoningTokens: Long,
    val totalTokens: Long,
    val totals: CurrencyTotals,
    val unpricedLlmCount: Int,
    val unpricedWebCount: Int,
    val hasBackfilledEvents: Boolean,
    val trendBuckets: List<UsageTrendBucket>,
    val byConversation: List<ConversationUsageSummary>,
    val byModel: List<ModelUsageSummary>,
    val byWebProvider: List<WebProviderUsageSummary>,
) {
    val totalWebCalls: Int
        get() = webSearches + webImageSearches + webFetches

    val totalUnpricedCount: Int
        get() = unpricedLlmCount + unpricedWebCount
}
