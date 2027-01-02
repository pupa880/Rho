package app.rho.ui.screens.usage

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.rho.core.model.Conversation
import app.rho.core.model.ModelConfig
import app.rho.core.model.ModelPricing
import app.rho.core.model.ProviderConfig
import app.rho.core.model.UsageEvent
import app.rho.core.model.UsageOverview
import app.rho.core.model.UsageTimeRange
import app.rho.core.model.WebProviderConfig
import app.rho.core.model.WebProviderPricing
import app.rho.ui.components.LoadingFeedback
import app.rho.ui.components.RefreshProgress
import app.rho.ui.components.RetryFeedback
import app.rho.ui.components.RhoDangerMenuItem
import app.rho.ui.components.RhoMenuIcon
import app.rho.ui.icons.RhoIcons
import app.rho.ui.motion.rememberOverlayTransitionSettled
import app.rho.ui.motion.rhoListItemModifier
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
    val onAggregateUsage: (
        events: List<UsageEvent>,
        conversations: List<Conversation>,
        range: UsageTimeRange,
        usdToCnyRate: Double,
    ) -> UsageOverview,
    val resolveModelPricing: (ProviderConfig, ModelConfig) -> ModelPricing?,
    val resolveWebPricing: (WebProviderConfig) -> WebProviderPricing?,
    val onSaveModelPricing: (providerId: String, modelId: String, pricing: ModelPricing?) -> Unit,
    val onSaveWebPricing: (webProviderId: String, pricing: WebProviderPricing?) -> Unit,
    val onUpdateDisplaySettings: (convertToCny: Boolean, usdToCnyRate: Double) -> Unit,
    val onClearHistory: () -> Unit,
    val onOpenConversation: (String) -> Unit,
    val onOpenProviders: () -> Unit = {},
    val onOpenWebToolsSettings: () -> Unit = {},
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
    val transitionSettled = rememberOverlayTransitionSettled()
    val conversations by rememberUpdatedState(state.conversations)
    LaunchedEffect(state.events, selectedRange, state.usdToCnyRate, attempt, transitionSettled) {
        if (!transitionSettled && previous == null) return@LaunchedEffect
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
                        actions.onAggregateUsage(state.events, list, range, state.usdToCnyRate)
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
        tween(140),
        label = "usage_refresh",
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
                        Icon(RhoIcons.Back, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(onClick = { showPricingSheet = true }) {
                        Icon(RhoIcons.Tune, contentDescription = "单价与汇率")
                    }
                    Box {
                        IconButton(onClick = { showOverflowMenu = true }) {
                            Icon(RhoIcons.MoreVert, contentDescription = "更多")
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
                                    RhoMenuIcon(RhoIcons.Currency)
                                },
                                onClick = {
                                    showOverflowMenu = false
                                    actions.onUpdateDisplaySettings(
                                        !state.convertToCny,
                                        state.usdToCnyRate,
                                    )
                                },
                            )
                            RhoDangerMenuItem(
                                text = "清空统计记录",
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
                    if (!failed) {
                        item(key = "loading") {
                            Box(
                                Modifier
                                    .fillParentMaxWidth()
                                    .padding(vertical = 48.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                LoadingFeedback("正在计算用量…")
                            }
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
                                EmptyUsageHint("该时间段暂无会话消耗记录", modifier = rhoListItemModifier())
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
                                    modifier = rhoListItemModifier(),
                                )
                            }
                        }
                    }

                    1 -> {
                        if (overview.byModel.isEmpty()) {
                            item(key = "empty_model") {
                                EmptyUsageHint("该时间段暂无模型调用记录", modifier = rhoListItemModifier())
                            }
                        } else {
                            items(overview.byModel, key = { "m_${it.key}" }) { item ->
                                ModelUsageRow(
                                    summary = item,
                                    convertToCny = state.convertToCny,
                                    usdToCnyRate = state.usdToCnyRate,
                                    modifier = rhoListItemModifier(),
                                )
                            }
                        }
                    }

                    else -> {
                        if (overview.byWebProvider.isEmpty()) {
                            item(key = "empty_web") {
                                EmptyUsageHint("该时间段暂无搜索或网页抓取记录", modifier = rhoListItemModifier())
                            }
                        } else {
                            items(overview.byWebProvider, key = { "w_${it.key}" }) { item ->
                                WebUsageRow(
                                    summary = item,
                                    kind = item.providerId?.let { webKindById[it] },
                                    convertToCny = state.convertToCny,
                                    usdToCnyRate = state.usdToCnyRate,
                                    modifier = rhoListItemModifier(),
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
            state = UsagePricingSheetState(
                providers = state.providers,
                webProviders = state.webProviders,
                usdToCnyRate = state.usdToCnyRate,
            ),
            actions = UsagePricingSheetActions(
                resolveModelPricing = actions.resolveModelPricing,
                resolveWebPricing = actions.resolveWebPricing,
                onSaveModelPricing = actions.onSaveModelPricing,
                onSaveWebPricing = actions.onSaveWebPricing,
                onSaveExchangeRate = { rate ->
                    actions.onUpdateDisplaySettings(state.convertToCny, rate)
                },
                onOpenProviders = {
                    showPricingSheet = false
                    actions.onOpenProviders()
                },
                onOpenWebToolsSettings = {
                    showPricingSheet = false
                    actions.onOpenWebToolsSettings()
                },
                onDismiss = { showPricingSheet = false },
            ),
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
