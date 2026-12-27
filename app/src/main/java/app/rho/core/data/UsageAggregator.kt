package app.rho.core.data

import app.rho.core.model.Conversation
import app.rho.core.model.UsageCurrency
import app.rho.core.model.UsageEvent
import app.rho.core.model.UsageEventKind
import app.rho.core.model.UsageTimeRange
import java.util.Calendar
import java.util.Locale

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

object UsageAggregator {

    fun aggregate(
        events: List<UsageEvent>,
        conversations: List<Conversation>,
        range: UsageTimeRange,
        nowMs: Long = System.currentTimeMillis(),
        usdToCnyRate: Double = 7.2,
    ): UsageOverview {
        val cutoffMs = rangeCutoffMs(range, nowMs)
        val filtered = if (cutoffMs == null) {
            events
        } else {
            events.filter { it.timestamp >= cutoffMs }
        }

        val liveTitleById = conversations.associate { it.id to it.title }
        var llmRequests = 0
        var webSearches = 0
        var webImageSearches = 0
        var webFetches = 0
        var inputTokens = 0L
        var outputTokens = 0L
        var cachedInputTokens = 0L
        var reasoningTokens = 0L
        var totalTokens = 0L
        var cnyTotal = 0.0
        var usdTotal = 0.0
        var unpricedLlmCount = 0
        var unpricedWebCount = 0
        var hasBackfilled = false

        val convMap = LinkedHashMap<String, ConvAcc>()
        val modelMap = LinkedHashMap<String, ModelAcc>()
        val webMap = LinkedHashMap<String, WebAcc>()

        for (ev in filtered) {
            if (ev.isBackfilled) hasBackfilled = true
            val evCny = if (ev.currency == UsageCurrency.CNY && ev.costAmount != null) ev.costAmount else 0.0
            val evUsd = if (ev.currency == UsageCurrency.USD && ev.costAmount != null) ev.costAmount else 0.0
            val isUnpriced = ev.costAmount == null || ev.currency == null
            cnyTotal += evCny
            usdTotal += evUsd

            when (ev.kind) {
                UsageEventKind.LLM -> {
                    llmRequests++
                    inputTokens += ev.inputTokens
                    outputTokens += ev.outputTokens
                    cachedInputTokens += ev.cachedInputTokens
                    reasoningTokens += ev.reasoningTokens
                    val effTotal = if (ev.totalTokens > 0) ev.totalTokens else (ev.inputTokens + ev.outputTokens)
                    totalTokens += effTotal
                    if (isUnpriced) unpricedLlmCount++

                    val modelId = ev.modelId?.takeIf { it.isNotBlank() } ?: "未知模型"
                    val provName = ev.providerName?.takeIf { it.isNotBlank() } ?: "未知提供商"
                    val mKey = "${ev.providerId.orEmpty()}|$modelId"
                    val mAcc = modelMap.getOrPut(mKey) { ModelAcc(mKey, ev.providerId, provName, modelId) }
                    mAcc.requestCount++
                    mAcc.inputTokens += ev.inputTokens
                    mAcc.outputTokens += ev.outputTokens
                    mAcc.cachedInputTokens += ev.cachedInputTokens
                    mAcc.totalTokens += effTotal
                    mAcc.cny += evCny
                    mAcc.usd += evUsd
                    if (isUnpriced) mAcc.unpricedCount++
                }
                UsageEventKind.WEB_SEARCH,
                UsageEventKind.WEB_IMAGE_SEARCH,
                UsageEventKind.WEB_FETCH,
                -> {
                    when (ev.kind) {
                        UsageEventKind.WEB_SEARCH -> webSearches++
                        UsageEventKind.WEB_IMAGE_SEARCH -> webImageSearches++
                        UsageEventKind.WEB_FETCH -> webFetches++
                        UsageEventKind.LLM -> Unit
                    }
                    if (isUnpriced) unpricedWebCount++
                    val provName = ev.providerName?.takeIf { it.isNotBlank() } ?: "搜索提供商"
                    val wKey = ev.providerId ?: provName
                    val wAcc = webMap.getOrPut(wKey) { WebAcc(wKey, ev.providerId, provName) }
                    when (ev.kind) {
                        UsageEventKind.WEB_SEARCH -> wAcc.searchCount++
                        UsageEventKind.WEB_IMAGE_SEARCH -> wAcc.imageSearchCount++
                        UsageEventKind.WEB_FETCH -> wAcc.fetchCount++
                        UsageEventKind.LLM -> Unit
                    }
                    if (ev.source == UsageEvent.SOURCE_RUN_JS) wAcc.jsBridgeCount++
                    wAcc.cny += evCny
                    wAcc.usd += evUsd
                    if (isUnpriced) wAcc.unpricedCount++
                }
            }

            val convId = ev.conversationId ?: UNKNOWN_CONV_ID
            val liveTitle = ev.conversationId?.let { liveTitleById[it] }
            val fallbackTitle = ev.conversationTitle?.takeIf { it.isNotBlank() } ?: "已删除会话"
            val cAcc = convMap.getOrPut(convId) {
                ConvAcc(
                    conversationId = convId,
                    title = liveTitle ?: fallbackTitle,
                    isDeleted = liveTitle == null && ev.conversationId != null,
                )
            }
            if (ev.timestamp >= cAcc.lastTimestamp) {
                cAcc.lastTimestamp = ev.timestamp
                if (liveTitle != null) {
                    cAcc.title = liveTitle
                    cAcc.isDeleted = false
                } else if (!ev.conversationTitle.isNullOrBlank()) {
                    cAcc.title = ev.conversationTitle
                }
            }
            when (ev.kind) {
                UsageEventKind.LLM -> {
                    cAcc.llmRequests++
                    cAcc.inputTokens += ev.inputTokens
                    cAcc.outputTokens += ev.outputTokens
                    cAcc.totalTokens += if (ev.totalTokens > 0) ev.totalTokens else (ev.inputTokens + ev.outputTokens)
                }
                UsageEventKind.WEB_SEARCH -> cAcc.webSearches++
                UsageEventKind.WEB_IMAGE_SEARCH -> cAcc.webImageSearches++
                UsageEventKind.WEB_FETCH -> cAcc.webFetches++
            }
            cAcc.cny += evCny
            cAcc.usd += evUsd
            if (isUnpriced) cAcc.unpricedCount++
        }

        val byConversation = convMap.values
            .map {
                ConversationUsageSummary(
                    conversationId = it.conversationId,
                    title = it.title,
                    isDeleted = it.isDeleted,
                    llmRequests = it.llmRequests,
                    webSearches = it.webSearches,
                    webImageSearches = it.webImageSearches,
                    webFetches = it.webFetches,
                    inputTokens = it.inputTokens,
                    outputTokens = it.outputTokens,
                    totalTokens = it.totalTokens,
                    totals = CurrencyTotals(it.cny, it.usd),
                    unpricedCount = it.unpricedCount,
                    lastTimestamp = it.lastTimestamp,
                )
            }
            .sortedWith(
                compareByDescending<ConversationUsageSummary> { it.totals.toConvertedCny(usdToCnyRate) }
                    .thenByDescending { it.totalTokens }
                    .thenByDescending { it.webSearches + it.webImageSearches + it.webFetches }
                    .thenByDescending { it.lastTimestamp }
            )

        val byModel = modelMap.values
            .map {
                ModelUsageSummary(
                    key = it.key,
                    providerId = it.providerId,
                    providerName = it.providerName,
                    modelId = it.modelId,
                    requestCount = it.requestCount,
                    inputTokens = it.inputTokens,
                    outputTokens = it.outputTokens,
                    cachedInputTokens = it.cachedInputTokens,
                    totalTokens = it.totalTokens,
                    totals = CurrencyTotals(it.cny, it.usd),
                    unpricedCount = it.unpricedCount,
                )
            }
            .sortedWith(
                compareByDescending<ModelUsageSummary> { it.totals.toConvertedCny(usdToCnyRate) }
                    .thenByDescending { it.totalTokens }
            )

        val byWebProvider = webMap.values
            .map {
                WebProviderUsageSummary(
                    key = it.key,
                    providerId = it.providerId,
                    providerName = it.providerName,
                    searchCount = it.searchCount,
                    imageSearchCount = it.imageSearchCount,
                    fetchCount = it.fetchCount,
                    jsBridgeCount = it.jsBridgeCount,
                    totals = CurrencyTotals(it.cny, it.usd),
                    unpricedCount = it.unpricedCount,
                )
            }
            .sortedWith(
                compareByDescending<WebProviderUsageSummary> { it.totals.toConvertedCny(usdToCnyRate) }
                    .thenByDescending { it.searchCount + it.imageSearchCount + it.fetchCount }
            )

        return UsageOverview(
            range = range,
            eventCount = filtered.size,
            llmRequests = llmRequests,
            webSearches = webSearches,
            webImageSearches = webImageSearches,
            webFetches = webFetches,
            inputTokens = inputTokens,
            outputTokens = outputTokens,
            cachedInputTokens = cachedInputTokens,
            reasoningTokens = reasoningTokens,
            totalTokens = totalTokens,
            totals = CurrencyTotals(cnyTotal, usdTotal),
            unpricedLlmCount = unpricedLlmCount,
            unpricedWebCount = unpricedWebCount,
            hasBackfilledEvents = hasBackfilled,
            trendBuckets = buildTrendBuckets(filtered, range, nowMs),
            byConversation = byConversation,
            byModel = byModel,
            byWebProvider = byWebProvider,
        )
    }

    internal fun rangeCutoffMs(range: UsageTimeRange, nowMs: Long): Long? {
        if (range == UsageTimeRange.ALL) return null
        val cal = Calendar.getInstance().apply { timeInMillis = nowMs }
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return when (range) {
            UsageTimeRange.TODAY -> cal.timeInMillis
            UsageTimeRange.LAST_7_DAYS -> {
                cal.add(Calendar.DAY_OF_YEAR, -6)
                cal.timeInMillis
            }
            UsageTimeRange.THIS_MONTH -> {
                cal.set(Calendar.DAY_OF_MONTH, 1)
                cal.timeInMillis
            }
            UsageTimeRange.ALL -> null
        }
    }

    private fun buildTrendBuckets(
        events: List<UsageEvent>,
        range: UsageTimeRange,
        nowMs: Long,
    ): List<UsageTrendBucket> {
        if (events.isEmpty() && range == UsageTimeRange.ALL) return emptyList()
        return when (range) {
            UsageTimeRange.TODAY -> buildHourlyBuckets(events, nowMs)
            UsageTimeRange.LAST_7_DAYS -> buildDailyBuckets(events, nowMs, days = 7)
            UsageTimeRange.THIS_MONTH -> {
                val cal = Calendar.getInstance().apply { timeInMillis = nowMs }
                val dayOfMonth = cal.get(Calendar.DAY_OF_MONTH).coerceAtLeast(1)
                buildDailyBuckets(events, nowMs, days = dayOfMonth)
            }
            UsageTimeRange.ALL -> buildDailyBuckets(events, nowMs, days = 14)
        }
    }

    private fun buildHourlyBuckets(events: List<UsageEvent>, nowMs: Long): List<UsageTrendBucket> {
        val cal = Calendar.getInstance().apply { timeInMillis = nowMs }
        val maxHour = cal.get(Calendar.HOUR_OF_DAY)
        val bucketCount = (maxHour / 4) + 1
        val tokens = LongArray(bucketCount)
        val web = IntArray(bucketCount)
        val cny = DoubleArray(bucketCount)
        val usd = DoubleArray(bucketCount)
        val eventCal = Calendar.getInstance()
        for (ev in events) {
            eventCal.timeInMillis = ev.timestamp
            val slot = (eventCal.get(Calendar.HOUR_OF_DAY) / 4).coerceIn(0, bucketCount - 1)
            accumulateBucket(ev, slot, tokens, web, cny, usd)
        }
        return List(bucketCount) { slot ->
            UsageTrendBucket(
                label = String.format(Locale.US, "%02d", slot * 4),
                totalTokens = tokens[slot],
                webCalls = web[slot],
                totals = CurrencyTotals(cny[slot], usd[slot]),
            )
        }
    }

    private fun buildDailyBuckets(
        events: List<UsageEvent>,
        nowMs: Long,
        days: Int,
    ): List<UsageTrendBucket> {
        val startCal = Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            add(Calendar.DAY_OF_YEAR, -(days - 1))
        }
        val startMs = startCal.timeInMillis
        val dayMs = 86_400_000L
        val tokens = LongArray(days)
        val web = IntArray(days)
        val cny = DoubleArray(days)
        val usd = DoubleArray(days)
        for (ev in events) {
            val idx = ((ev.timestamp - startMs) / dayMs).toInt()
            if (idx in 0 until days) {
                accumulateBucket(ev, idx, tokens, web, cny, usd)
            }
        }
        val labelCal = Calendar.getInstance()
        return List(days) { i ->
            labelCal.timeInMillis = startMs + i * dayMs
            val label = "${labelCal.get(Calendar.MONTH) + 1}/${labelCal.get(Calendar.DAY_OF_MONTH)}"
            UsageTrendBucket(
                label = label,
                totalTokens = tokens[i],
                webCalls = web[i],
                totals = CurrencyTotals(cny[i], usd[i]),
            )
        }
    }

    private fun accumulateBucket(
        ev: UsageEvent,
        slot: Int,
        tokens: LongArray,
        web: IntArray,
        cny: DoubleArray,
        usd: DoubleArray,
    ) {
        if (ev.kind == UsageEventKind.LLM) {
            tokens[slot] += if (ev.totalTokens > 0) ev.totalTokens else (ev.inputTokens + ev.outputTokens)
        } else {
            web[slot]++
        }
        if (ev.costAmount != null) {
            when (ev.currency) {
                UsageCurrency.CNY -> cny[slot] += ev.costAmount
                UsageCurrency.USD -> usd[slot] += ev.costAmount
                null -> Unit
            }
        }
    }

    private class ConvAcc(
        val conversationId: String,
        var title: String,
        var isDeleted: Boolean,
        var llmRequests: Int = 0,
        var webSearches: Int = 0,
        var webImageSearches: Int = 0,
        var webFetches: Int = 0,
        var inputTokens: Long = 0L,
        var outputTokens: Long = 0L,
        var totalTokens: Long = 0L,
        var cny: Double = 0.0,
        var usd: Double = 0.0,
        var unpricedCount: Int = 0,
        var lastTimestamp: Long = 0L,
    )

    private class ModelAcc(
        val key: String,
        val providerId: String?,
        val providerName: String,
        val modelId: String,
        var requestCount: Int = 0,
        var inputTokens: Long = 0L,
        var outputTokens: Long = 0L,
        var cachedInputTokens: Long = 0L,
        var totalTokens: Long = 0L,
        var cny: Double = 0.0,
        var usd: Double = 0.0,
        var unpricedCount: Int = 0,
    )

    private class WebAcc(
        val key: String,
        val providerId: String?,
        val providerName: String,
        var searchCount: Int = 0,
        var imageSearchCount: Int = 0,
        var fetchCount: Int = 0,
        var jsBridgeCount: Int = 0,
        var cny: Double = 0.0,
        var usd: Double = 0.0,
        var unpricedCount: Int = 0,
    )

    private const val UNKNOWN_CONV_ID = "__unknown__"
}
