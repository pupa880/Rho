package app.rho.ui.screens.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.rho.core.model.BranchInfo
import app.rho.core.model.ChatMessage
import app.rho.ui.BrandIcon
import app.rho.ui.RhoMark
import app.rho.ui.components.CopyIconButton
import app.rho.ui.components.CopyIconStyle
import app.rho.ui.components.UsageFormatter
import app.rho.ui.components.copyPlainText
import app.rho.ui.icons.RhoIcons
import app.rho.ui.theme.RhoIconSize
import java.util.Locale

@Composable
internal fun AssistantHeaderRow(
    modelId: String?,
    providerName: String?,
    proactiveLabel: String? = null,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BrandIcon(modelId = modelId, providerName = providerName, size = 18.dp)
        Text(
            text = modelId ?: "模型",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (!proactiveLabel.isNullOrBlank()) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                shape = RoundedCornerShape(999.dp),
            ) {
                Text(
                    text = proactiveLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AssistantFooterRow(
    message: ChatMessage,
    isLastAssistant: Boolean,
    contextWindow: Int?,
    estimatedCostText: String?,
    branchInfo: BranchInfo?,
    branchSwitchEnabled: Boolean,
    onSwitchBranch: (String) -> Unit,
    onRegenerate: (() -> Unit)? = null,
) {
    val realClipboard = LocalClipboard.current
    var showUsagePopup by remember(message.id) { mutableStateOf(false) }

    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        val usageText = remember(message.usage, message.durationMs, message.isInterrupted, isLastAssistant, contextWindow) {
            UsageFormatter.buildFooterLabel(
                message = message,
                isLastAssistant = isLastAssistant,
                contextWindow = contextWindow,
            )
        }
        if (usageText.isNotEmpty()) {
            val hasUsageDetails = message.usage != null || (message.durationMs ?: 0L) > 0L
            Box(modifier = Modifier.align(Alignment.CenterVertically)) {
                Text(
                    text = usageText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .then(
                            if (hasUsageDetails) {
                                Modifier.clickable { showUsagePopup = true }
                            } else {
                                Modifier
                            }
                        )
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                )
                DropdownMenu(
                    expanded = showUsagePopup,
                    onDismissRequest = { showUsagePopup = false },
                ) {
                    UsageDetailsContent(
                        message = message,
                        contextWindow = contextWindow,
                        estimatedCostText = estimatedCostText,
                    )
                }
            }
        }
        Row(
            modifier = Modifier.align(Alignment.CenterVertically),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            CopyIconButton(
                onCopy = { realClipboard.copyPlainText(message.finalReplyText) },
                contentDescription = "复制",
                key = message.id,
                modifier = Modifier.size(30.dp),
                style = CopyIconStyle(
                    iconSize = 16.dp,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    label = "assistant_copy_icon",
                ),
            )
            if (onRegenerate != null) {
                IconButton(
                    onClick = onRegenerate,
                    modifier = Modifier.size(30.dp),
                ) {
                    Icon(
                        imageVector = RhoIcons.Refresh,
                        contentDescription = "重新生成",
                        modifier = Modifier.size(RhoIconSize.sm),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (branchInfo != null) {
                Spacer(modifier = Modifier.width(2.dp))
                BranchSwitcherRow(
                    info = branchInfo,
                    enabled = branchSwitchEnabled,
                    onSwitchBranch = onSwitchBranch,
                )
            }
        }
    }
}

@Composable
internal fun EmptyChatPlaceholder(
    hasProviders: Boolean,
    onOpenProviders: () -> Unit,
    isRhoAgent: Boolean = false,
    onOpenRhoAgentHub: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        RhoMark(size = 56.dp)
        Spacer(modifier = Modifier.height(14.dp))
        Text(
            text = if (isRhoAgent) "rho agent" else "Rho",
            style = MaterialTheme.typography.headlineSmall,
        )
        Spacer(modifier = Modifier.height(6.dp))
        if (!hasProviders) {
            Text(
                "还没有可用的模型提供商",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(12.dp))
            Button(onClick = onOpenProviders) { Text("去配置提供商") }
        } else if (isRhoAgent) {
            Text(
                "拥有专属长期记忆、定时任务与主动提醒能力。\n你可以直接交代监控或跟进事项，例如：\n「某 UP 主在 B 站更新了提醒我并总结新视频」",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(14.dp))
            FilledTonalButton(onClick = onOpenRhoAgentHub) {
                Text("管理记忆与定时任务")
            }
        } else {
            Text(
                "在下方输入消息开始对话",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun BranchSwitcherRow(
    info: BranchInfo,
    enabled: Boolean,
    onSwitchBranch: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val canPrev = enabled && info.prevId != null
    val canNext = enabled && info.nextId != null
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        IconButton(
            onClick = { info.prevId?.let(onSwitchBranch) },
            enabled = canPrev,
            modifier = Modifier.size(28.dp),
        ) {
            Icon(
                imageVector = RhoIcons.ChevronLeft,
                contentDescription = "上一分支",
                modifier = Modifier.size(RhoIconSize.md),
                tint = if (canPrev) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                },
            )
        }
        Text(
            text = "${info.index + 1}/${info.count}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
        )
        IconButton(
            onClick = { info.nextId?.let(onSwitchBranch) },
            enabled = canNext,
            modifier = Modifier.size(28.dp),
        ) {
            Icon(
                imageVector = RhoIcons.ChevronRight,
                contentDescription = "下一分支",
                modifier = Modifier.size(RhoIconSize.md),
                tint = if (canNext) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                },
            )
        }
    }
}

@Composable
private fun UsageDetailsContent(
    message: ChatMessage,
    contextWindow: Int?,
    estimatedCostText: String?,
) {
    val usage = message.usage
    val durationMs = message.durationMs?.takeIf { it > 0 }
    Column(
        modifier = Modifier
            .widthIn(min = 224.dp, max = 300.dp)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = "用量详情",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (message.isInterrupted) {
            UsageDetailRow("状态", "已手动停止")
        }
        if (usage != null) {
            val latest = usage.latestRequest
            val isMultiRequest = usage.isMultiRequest
            if (isMultiRequest) {
                Text(
                    text = "最后一次请求",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            latest.inputTokens?.let { UsageDetailRow("输入 tokens", UsageFormatter.formatExact(it)) }
            latest.cachedInputTokens?.takeIf { it > 0 }?.let { UsageDetailRow("缓存命中", UsageFormatter.formatExact(it)) }
            latest.cacheMissTokens?.takeIf { it > 0 }?.let { UsageDetailRow("缓存未命中", UsageFormatter.formatExact(it)) }
            latest.outputTokens?.let { UsageDetailRow("输出 tokens", UsageFormatter.formatExact(it)) }
            latest.reasoningTokens?.let { UsageDetailRow("思考 tokens", UsageFormatter.formatExact(it)) }
            latest.extraDetails.forEach { (key, value) ->
                UsageDetailRow(UsageFormatter.extraDetailLabel(key), UsageFormatter.formatExact(value))
            }
            latest.effectiveTotalTokens?.let { total ->
                if (!isMultiRequest) {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
                }
                UsageDetailRow(label = "总计 tokens", value = UsageFormatter.formatExact(total), emphasize = true)
            }
            if (!isMultiRequest) {
                estimatedCostText?.let { cost ->
                    UsageDetailRow(label = "预估费用", value = cost, emphasize = true)
                }
            }
            if (contextWindow != null && contextWindow > 0) {
                val occupied = latest.effectiveTotalTokens
                if (occupied != null) {
                    val pct = UsageFormatter.formatContextPercent(occupied, contextWindow)
                    val ctxText = "$pct (${UsageFormatter.formatExact(occupied)} / ${UsageFormatter.formatContextWindow(contextWindow)})"
                    UsageDetailRow("上下文占用", ctxText)
                }
            }
            if (isMultiRequest) {
                HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
                Text(
                    text = "本轮累计（${usage.requestCount} 次请求）",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                usage.inputTokens?.let { UsageDetailRow("累计输入", UsageFormatter.formatExact(it)) }
                usage.cachedInputTokens?.takeIf { it > 0 }?.let { UsageDetailRow("累计缓存命中", UsageFormatter.formatExact(it)) }
                usage.cacheMissTokens?.takeIf { it > 0 }?.let { UsageDetailRow("累计缓存未命中", UsageFormatter.formatExact(it)) }
                usage.outputTokens?.let { UsageDetailRow("累计输出", UsageFormatter.formatExact(it)) }
                usage.reasoningTokens?.let { UsageDetailRow("累计思考", UsageFormatter.formatExact(it)) }
                usage.effectiveTotalTokens?.let { total ->
                    UsageDetailRow(label = "累计总计", value = UsageFormatter.formatExact(total), emphasize = true)
                }
                estimatedCostText?.let { cost ->
                    UsageDetailRow(label = "预估费用", value = cost, emphasize = true)
                }
            }
        }
        if (durationMs != null) {
            if (usage?.isMultiRequest == true) {
                HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
            }
            UsageDetailRow("耗时", "${String.format(Locale.US, "%.2f", durationMs / 1000.0)}s")
            usage?.outputTokens?.takeIf { it > 0 }?.let { out ->
                val speed = out / (durationMs / 1000.0)
                UsageDetailRow("生成速度", "${String.format(Locale.US, "%.1f", speed)} tok/s")
            }
        }
    }
}

@Composable
private fun UsageDetailRow(
    label: String,
    value: String,
    emphasize: Boolean = false,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = if (emphasize) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = if (emphasize) FontWeight.Medium else FontWeight.Normal,
        )
        Spacer(modifier = Modifier.width(16.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            fontWeight = if (emphasize) FontWeight.Medium else FontWeight.Normal,
        )
    }
}
