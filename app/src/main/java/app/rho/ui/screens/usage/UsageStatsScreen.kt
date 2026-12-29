package app.rho.ui.screens.usage

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.CurrencyExchange
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.rho.core.data.ConversationUsageSummary
import app.rho.core.data.ModelUsageSummary
import app.rho.core.data.UsageAggregator
import app.rho.core.data.UsageOverview
import app.rho.core.data.WebProviderUsageSummary
import app.rho.core.model.Conversation
import app.rho.core.model.ModelConfig
import app.rho.core.model.ModelPricing
import app.rho.core.model.ProviderConfig
import app.rho.core.model.UsageEvent
import app.rho.core.model.UsageTimeRange
import app.rho.core.model.WebProviderConfig
import app.rho.core.model.WebProviderPricing
import app.rho.ui.BrandIcon
import app.rho.ui.components.LoadingFeedback
import app.rho.ui.components.RefreshProgress
import app.rho.ui.components.RetryFeedback
import app.rho.ui.components.WebProviderIcon
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

@Immutable
data class UsageStatsUiState(
    val events: List<UsageEvent>,
    val conversations: List<Conversation>,
    val providers: List<ProviderConfig>,
    val webProviders: List<WebProviderConfig>,
    val convertToCny: Boolean,
    val usdToCnyRate: Double,
)

@Immutable
data class UsageStatsActions(
    val resolveModelPricing: (ProviderConfig, ModelConfig) -> ModelPricing?,
    val resolveWebPricing: (WebProviderConfig) -> WebProviderPricing?,
    val onSaveModelPricing: (providerId: String, modelId: String, pricing: ModelPricing?) -> Unit,
    val onSaveWebPricing: (webProviderId: String, pricing: WebProviderPricing?) -> Unit,
    val onUpdateDisplaySettings: (convertToCny: Boolean, usdToCnyRate: Double) -> Unit,
    val onClearHistory: () -> Unit,
    val onOpenConversation: (String) -> Unit,
    val onBack: () -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UsageStatsScreen(
    state: UsageStatsUiState,
    actions: UsageStatsActions,
) {
    var selectedRange by remember { mutableStateOf(UsageTimeRange.THIS_MONTH) }
    var selectedTab by remember { mutableIntStateOf(0) }
    var showPricingSheet by remember { mutableStateOf(false) }
    var showOverflowMenu by remember { mutableStateOf(false) }
    var showClearConfirm by remember { mutableStateOf(false) }

    var previous by remember { mutableStateOf<UsageOverview?>(null, referentialEqualityPolicy()) }
    var refreshing by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    val conversations by rememberUpdatedState(state.conversations)
    LaunchedEffect(state.events, selectedRange, state.usdToCnyRate, attempt) {
        val range = selectedRange
        // A streaming answer changes the conversation, but not the title used by the ledger.
        snapshotFlow { conversations }
            .distinctUntilChangedBy { list -> list.associate { it.id to it.title } }
            .flowOn(Dispatchers.Default)
            .collect { list ->
                refreshing = true
                failed = false
                try {
                    previous = withContext(Dispatchers.Default) {
                        UsageAggregator.aggregate(state.events, list, range, usdToCnyRate = state.usdToCnyRate)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    failed = true
                }
                refreshing = false
            }
    }
    val overview = previous
    val opacity = animateFloatAsState(
        if (overview == null) 0f else if (refreshing || failed) 0.65f else 1f,
        tween(140), label = "usage_refresh",
    )
    val webKindById = remember(state.webProviders) {
        state.webProviders.associate { it.id to it.kind }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("用量与费用") },
                navigationIcon = {
                    IconButton(onClick = actions.onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(onClick = { showPricingSheet = true }) {
                        Icon(Icons.Outlined.Tune, contentDescription = "单价与汇率")
                    }
                    Box {
                        IconButton(onClick = { showOverflowMenu = true }) {
                            Icon(Icons.Outlined.MoreVert, contentDescription = "更多")
                        }
                        DropdownMenu(
                            expanded = showOverflowMenu,
                            onDismissRequest = { showOverflowMenu = false },
                        ) {
                            DropdownMenuItem(
                                text = {
                                    Text(if (state.convertToCny) "分币种显示" else "按汇率折算为 ¥")
                                },
                                leadingIcon = {
                                    Icon(Icons.Outlined.CurrencyExchange, contentDescription = null)
                                },
                                onClick = {
                                    showOverflowMenu = false
                                    actions.onUpdateDisplaySettings(
                                        !state.convertToCny,
                                        state.usdToCnyRate,
                                    )
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("清空统计记录") },
                                leadingIcon = {
                                    Icon(Icons.Outlined.DeleteOutline, contentDescription = null)
                                },
                                onClick = {
                                    showOverflowMenu = false
                                    showClearConfirm = true
                                },
                            )
                        }
                    }
                },
            )
        },
    ) { innerPadding ->
        Box(Modifier.fillMaxSize().padding(innerPadding)) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "range_selector") {
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        UsageTimeRange.entries.forEachIndexed { idx, range ->
                            SegmentedButton(
                                selected = selectedRange == range,
                                onClick = { selectedRange = range },
                                shape = SegmentedButtonDefaults.itemShape(idx, UsageTimeRange.entries.size),
                            ) {
                                Text(range.label, maxLines = 1)
                            }
                        }
                    }
                }

                if (failed) {
                    item(key = "retry") {
                        RetryFeedback("统计更新失败", { attempt++ })
                    }
                }
                if (overview == null) {
                    if (!failed) item(key = "loading") {
                        Box(Modifier.fillParentMaxWidth().padding(vertical = 48.dp), contentAlignment = Alignment.Center) {
                            LoadingFeedback("正在计算用量…")
                        }
                    }
                    return@LazyColumn
                }
                item(key = "overview_card") {
                    Box(Modifier.graphicsLayer { alpha = opacity.value }) {
                        UsageOverviewCard(
                            overview = overview,
                            convertToCny = state.convertToCny,
                            usdToCnyRate = state.usdToCnyRate,
                            onConfigurePricing = { showPricingSheet = true },
                        )
                    }
                }

                if (overview.trendBuckets.isNotEmpty()) {
                    item(key = "trend_chart") {
                        UsageTrendChartCard(
                            buckets = overview.trendBuckets,
                            range = overview.range,
                        )
                    }
                }

                item(key = "detail_tabs") {
                    PrimaryTabRow(selectedTabIndex = selectedTab) {
                        val tabs = listOf(
                            "会话 (${overview.byConversation.size})",
                            "模型 (${overview.byModel.size})",
                            "搜索 (${overview.byWebProvider.size})",
                        )
                        tabs.forEachIndexed { idx, label ->
                            Tab(
                                selected = selectedTab == idx,
                                onClick = { selectedTab = idx },
                                text = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            )
                        }
                    }
                }

                when (selectedTab) {
                    0 -> {
                        if (overview.byConversation.isEmpty()) {
                            item(key = "empty_conv") {
                                EmptyUsageHint(
                                    "该时间段暂无会话消耗记录",
                                    modifier = Modifier.animateItem(
                                        fadeInSpec = tween(160, easing = FastOutSlowInEasing),
                                        placementSpec = tween(200, easing = FastOutSlowInEasing),
                                        fadeOutSpec = tween(120, easing = FastOutSlowInEasing),
                                    ),
                                )
                            }
                        } else {
                            items(overview.byConversation, key = { "c_${it.conversationId}" }) { item ->
                                ConversationUsageRow(
                                    summary = item,
                                    convertToCny = state.convertToCny,
                                    usdToCnyRate = state.usdToCnyRate,
                                    onClick = if (!item.isDeleted) {
                                        { actions.onOpenConversation(item.conversationId) }
                                    } else {
                                        null
                                    },
                                    modifier = Modifier.animateItem(
                                        fadeInSpec = tween(160, easing = FastOutSlowInEasing),
                                        placementSpec = tween(200, easing = FastOutSlowInEasing),
                                        fadeOutSpec = tween(120, easing = FastOutSlowInEasing),
                                    ),
                                )
                            }
                        }
                    }

                    1 -> {
                        if (overview.byModel.isEmpty()) {
                            item(key = "empty_model") {
                                EmptyUsageHint(
                                    "该时间段暂无模型调用记录",
                                    modifier = Modifier.animateItem(
                                        fadeInSpec = tween(160, easing = FastOutSlowInEasing),
                                        placementSpec = tween(200, easing = FastOutSlowInEasing),
                                        fadeOutSpec = tween(120, easing = FastOutSlowInEasing),
                                    ),
                                )
                            }
                        } else {
                            items(overview.byModel, key = { "m_${it.key}" }) { item ->
                                ModelUsageRow(
                                    summary = item,
                                    convertToCny = state.convertToCny,
                                    usdToCnyRate = state.usdToCnyRate,
                                    modifier = Modifier.animateItem(
                                        fadeInSpec = tween(160, easing = FastOutSlowInEasing),
                                        placementSpec = tween(200, easing = FastOutSlowInEasing),
                                        fadeOutSpec = tween(120, easing = FastOutSlowInEasing),
                                    ),
                                )
                            }
                        }
                    }

                    else -> {
                        if (overview.byWebProvider.isEmpty()) {
                            item(key = "empty_web") {
                                EmptyUsageHint(
                                    "该时间段暂无搜索或网页抓取记录",
                                    modifier = Modifier.animateItem(
                                        fadeInSpec = tween(160, easing = FastOutSlowInEasing),
                                        placementSpec = tween(200, easing = FastOutSlowInEasing),
                                        fadeOutSpec = tween(120, easing = FastOutSlowInEasing),
                                    ),
                                )
                            }
                        } else {
                            items(overview.byWebProvider, key = { "w_${it.key}" }) { item ->
                                WebUsageRow(
                                    summary = item,
                                    kind = item.providerId?.let { webKindById[it] },
                                    convertToCny = state.convertToCny,
                                    usdToCnyRate = state.usdToCnyRate,
                                    modifier = Modifier.animateItem(
                                        fadeInSpec = tween(160, easing = FastOutSlowInEasing),
                                        placementSpec = tween(200, easing = FastOutSlowInEasing),
                                        fadeOutSpec = tween(120, easing = FastOutSlowInEasing),
                                    ),
                                )
                            }
                        }
                    }
                }
            }
            RefreshProgress(refreshing && overview != null, Modifier.align(Alignment.TopCenter))
        }
    }

    if (showPricingSheet) {
        UsagePricingBottomSheet(
            providers = state.providers,
            webProviders = state.webProviders,
            usdToCnyRate = state.usdToCnyRate,
            resolveModelPricing = actions.resolveModelPricing,
            resolveWebPricing = actions.resolveWebPricing,
            onSaveModelPricing = actions.onSaveModelPricing,
            onSaveWebPricing = actions.onSaveWebPricing,
            onSaveExchangeRate = { rate ->
                actions.onUpdateDisplaySettings(state.convertToCny, rate)
            },
            onDismiss = { showPricingSheet = false },
        )
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text("清空统计记录") },
            text = { Text("将清除全部历史用量与费用流水（不影响已有会话内容），是否继续？") },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) { Text("取消") }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearConfirm = false
                        actions.onClearHistory()
                    },
                ) { Text("清空") }
            },
        )
    }
}

@Composable
private fun UsageOverviewCard(
    overview: UsageOverview,
    convertToCny: Boolean,
    usdToCnyRate: Double,
    onConfigurePricing: () -> Unit,
) {
    val costText = UsageCostFormatter.formatCurrencyTotals(
        totals = overview.totals,
        convertToCny = convertToCny,
        usdToCnyRate = usdToCnyRate,
        unpricedCount = overview.totalUnpricedCount,
    )

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = if (convertToCny) "预估总费用（参考汇率 1:${UsageCostFormatter.formatRateNumber(usdToCnyRate)}）" else "预估总费用",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = costText,
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            HorizontalDivider()

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                MetricCell(
                    label = "总 Tokens",
                    value = UsageCostFormatter.formatCompactLong(overview.totalTokens),
                    sub = "↑${UsageCostFormatter.formatCompactLong(overview.inputTokens)} ↓${UsageCostFormatter.formatCompactLong(overview.outputTokens)}",
                    modifier = Modifier.weight(1f),
                )
                MetricCell(
                    label = "LLM 请求",
                    value = overview.llmRequests.toString(),
                    sub = if (overview.cachedInputTokens > 0L) {
                        "缓存 ${UsageCostFormatter.formatCompactLong(overview.cachedInputTokens)}"
                    } else {
                        "无缓存统计"
                    },
                    modifier = Modifier.weight(1f),
                )
                MetricCell(
                    label = if (overview.webImageSearches > 0) "搜索 / 搜图 / 抓取" else "搜索 / 抓取",
                    value = if (overview.webImageSearches > 0) {
                        "${overview.webSearches} / ${overview.webImageSearches} / ${overview.webFetches}"
                    } else {
                        "${overview.webSearches} / ${overview.webFetches}"
                    },
                    sub = "共 ${overview.totalWebCalls} 次成功",
                    modifier = Modifier.weight(1f),
                )
            }

            if (overview.totalUnpricedCount > 0 || overview.hasBackfilledEvents) {
                val hints = buildList {
                    if (overview.totalUnpricedCount > 0) {
                        add("*含 ${overview.totalUnpricedCount} 次未定价调用")
                    }
                    if (overview.hasBackfilledEvents) {
                        add("含历史会话回填数据")
                    }
                }.joinToString(" · ")
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = hints,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    if (overview.totalUnpricedCount > 0) {
                        TextButton(
                            onClick = onConfigurePricing,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            Text("去定价", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MetricCell(
    label: String,
    value: String,
    sub: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
        Text(
            text = sub,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ConversationUsageRow(
    summary: ConversationUsageSummary,
    convertToCny: Boolean,
    usdToCnyRate: Double,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val costText = UsageCostFormatter.formatCurrencyTotals(
        totals = summary.totals,
        convertToCny = convertToCny,
        usdToCnyRate = usdToCnyRate,
        unpricedCount = summary.unpricedCount,
    )
    val metaParts = buildList {
        add("${UsageCostFormatter.formatCompactLong(summary.totalTokens)} tok")
        val webTotal = summary.webSearches + summary.webImageSearches + summary.webFetches
        if (webTotal > 0) {
            val label = if (summary.webImageSearches > 0) "联网/搜图" else "搜索/抓取"
            add("$label $webTotal 次")
        }
        if (summary.isDeleted) add("已删除")
    }.joinToString(" · ")

    val body: @Composable () -> Unit = {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = summary.title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (summary.isDeleted) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = metaParts,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = costText,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
                Text(
                    text = UsageCostFormatter.formatDateTime(summary.lastTimestamp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    if (onClick != null) {
        Surface(
            onClick = onClick,
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = modifier.fillMaxWidth(),
            content = body,
        )
    } else {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = modifier.fillMaxWidth(),
            content = body,
        )
    }
}

@Composable
private fun ModelUsageRow(
    summary: ModelUsageSummary,
    convertToCny: Boolean,
    usdToCnyRate: Double,
    modifier: Modifier = Modifier,
) {
    val costText = UsageCostFormatter.formatCurrencyTotals(
        totals = summary.totals,
        convertToCny = convertToCny,
        usdToCnyRate = usdToCnyRate,
        unpricedCount = summary.unpricedCount,
    )
    val cacheHint = if (summary.cachedInputTokens > 0L) {
        " · 缓存 ${(summary.cacheHitRatio * 100f).roundToInt()}%"
    } else {
        ""
    }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            BrandIcon(
                modelId = summary.modelId,
                providerName = summary.providerName,
                size = 24.dp,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = summary.modelId,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${summary.providerName} · ${summary.requestCount} 次 · ${UsageCostFormatter.formatCompactLong(summary.totalTokens)} tok$cacheHint",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = costText,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun WebUsageRow(
    summary: WebProviderUsageSummary,
    kind: app.rho.core.model.WebProviderKind?,
    convertToCny: Boolean,
    usdToCnyRate: Double,
    modifier: Modifier = Modifier,
) {
    val costText = UsageCostFormatter.formatCurrencyTotals(
        totals = summary.totals,
        convertToCny = convertToCny,
        usdToCnyRate = usdToCnyRate,
        unpricedCount = summary.unpricedCount,
    )
    val jsHint = if (summary.jsBridgeCount > 0) "（含脚本 ${summary.jsBridgeCount} 次）" else ""
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (kind != null) {
                WebProviderIcon(kind = kind, size = 24.dp)
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = summary.providerName,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val countsText = buildList {
                    add("搜索 ${summary.searchCount} 次")
                    if (summary.imageSearchCount > 0 || kind == app.rho.core.model.WebProviderKind.DEEPSEEK) {
                        add("搜图 ${summary.imageSearchCount} 次")
                    }
                    add("抓取 ${summary.fetchCount} 次")
                }.joinToString(" · ")
                Text(
                    text = "$countsText$jsHint",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = costText,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun EmptyUsageHint(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(vertical = 24.dp),
    )
}
