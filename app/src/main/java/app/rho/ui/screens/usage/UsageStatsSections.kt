package app.rho.ui.screens.usage

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.rho.core.model.ConversationUsageSummary
import app.rho.core.model.ModelUsageSummary
import app.rho.core.model.UsageOverview
import app.rho.core.model.WebProviderKind
import app.rho.core.model.WebProviderUsageSummary
import app.rho.ui.BrandIcon
import app.rho.ui.components.WebProviderIcon
import kotlin.math.roundToInt

@Composable
internal fun UsageOverviewCard(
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
internal fun ConversationUsageRow(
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
internal fun ModelUsageRow(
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
internal fun WebUsageRow(
    summary: WebProviderUsageSummary,
    kind: WebProviderKind?,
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
                    if (summary.imageSearchCount > 0 || kind == WebProviderKind.DEEPSEEK) {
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
internal fun EmptyUsageHint(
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
