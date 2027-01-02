package app.rho.ui.screens.usage

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import app.rho.core.model.UsageTrendBucket
import app.rho.core.model.UsageTimeRange

@Composable
internal fun UsageTrendChartCard(
    buckets: List<UsageTrendBucket>,
    range: UsageTimeRange,
    modifier: Modifier = Modifier,
) {
    if (buckets.isEmpty()) return
    val maxTokens = remember(buckets) { buckets.maxOfOrNull { it.totalTokens } ?: 0L }
    val maxWeb = remember(buckets) { buckets.maxOfOrNull { it.webCalls } ?: 0 }
    val hasActivity = maxTokens > 0L || maxWeb > 0
    val barColor = MaterialTheme.colorScheme.primary
    val webColor = MaterialTheme.colorScheme.tertiary
    val trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
    val growthProgress = remember { Animatable(0f) }
    LaunchedEffect(range, buckets) {
        growthProgress.snapTo(0f)
        growthProgress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 320, easing = FastOutSlowInEasing),
        )
    }

    val title = when (range) {
        UsageTimeRange.TODAY -> "今日趋势（按 4 小时）"
        UsageTimeRange.LAST_7_DAYS -> "近 7 天趋势"
        UsageTimeRange.THIS_MONTH -> "本月趋势"
        UsageTimeRange.ALL -> "最近 14 天趋势"
    }

    val labelIndices = remember(buckets.size) {
        when {
            buckets.size <= 7 -> buckets.indices.toList()
            else -> {
                val step = ((buckets.size - 1) / 4).coerceAtLeast(1)
                buildList {
                    var i = 0
                    while (i < buckets.size - 1) {
                        add(i)
                        i += step
                    }
                    add(buckets.lastIndex)
                }
            }
        }
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = if (maxTokens > 0L) "峰值 ${UsageCostFormatter.formatCompactLong(maxTokens)} tok" else "暂无调用",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(88.dp),
            ) {
                val count = buckets.size
                if (count == 0) return@Canvas
                val slotWidth = size.width / count.toFloat()
                val barWidth = (slotWidth * 0.56f).coerceIn(4.dp.toPx(), 24.dp.toPx())
                val corner = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                val heightPx = size.height

                for (i in 0 until count) {
                    val left = i * slotWidth + (slotWidth - barWidth) / 2f
                    drawRoundRect(
                        color = trackColor,
                        topLeft = Offset(left, 0f),
                        size = Size(barWidth, heightPx),
                        cornerRadius = corner,
                    )
                    if (!hasActivity) continue
                    val bucket = buckets[i]
                    val fraction = when {
                        maxTokens > 0L -> (bucket.totalTokens.toFloat() / maxTokens.toFloat())
                        maxWeb > 0 -> (bucket.webCalls.toFloat() / maxWeb.toFloat())
                        else -> 0f
                    }.coerceIn(0f, 1f)
                    if (fraction > 0f) {
                        val animatedFraction = fraction * growthProgress.value
                        if (animatedFraction > 0.001f) {
                            val barH = (animatedFraction * heightPx).coerceAtLeast(4.dp.toPx() * growthProgress.value)
                            val color = if (bucket.totalTokens > 0L) barColor else webColor
                            drawRoundRect(
                                color = color,
                                topLeft = Offset(left, heightPx - barH),
                                size = Size(barWidth, barH),
                                cornerRadius = corner,
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                labelIndices.forEach { idx ->
                    Text(
                        text = buckets[idx].label,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
