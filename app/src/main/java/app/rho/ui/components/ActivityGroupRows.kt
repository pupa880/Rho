package app.rho.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.rho.core.model.ContentBlock
import app.rho.core.model.ToolCallStatus
import app.rho.ui.components.activity.ACTIVITY_WHITESPACE_RE
import app.rho.ui.components.activity.LiveDurationText
import app.rho.ui.components.activity.buildActiveSummaryText
import app.rho.ui.components.activity.formatToolCompactLabel
import app.rho.ui.components.activity.rememberLiveDurationMs
import app.rho.ui.icons.RhoIcons
import app.rho.ui.theme.RhoIconSize
import app.rho.ui.theme.RhoThemeTokens

@Composable
private fun ActivitySummaryTitleText(
    staticText: String,
    liveSpec: LiveSummarySpec?,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val displayText = if (liveSpec != null) {
        val elapsedMs = rememberLiveDurationMs(
            key = liveSpec.timerKey,
            reportedDurationMs = liveSpec.reportedDurationMs,
            isRunning = true,
        )
        buildActiveSummaryText(
            isCurrentlyThinking = liveSpec.isCurrentlyThinking,
            runningToolCount = liveSpec.runningToolCount,
            elapsedMs = elapsedMs,
        )
    } else {
        staticText
    }
    Text(
        text = displayText,
        style = MaterialTheme.typography.bodyLarge,
        color = color,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

@Composable
fun StickyThinkingHeaderBar(
    state: StickyThinkingHeader,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = state.onCollapse)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                if (state.hasError) {
                    Icon(
                        imageVector = RhoIcons.Error,
                        contentDescription = "存在工具调用失败",
                        modifier = Modifier.size(RhoIconSize.md),
                        tint = RhoThemeTokens.colors.danger,
                    )
                } else if (state.isThinking) {
                    Box(
                        modifier = Modifier.size(RhoIconSize.md),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(RhoIconSize.sm),
                            strokeWidth = 1.8.dp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                } else {
                    Icon(
                        imageVector = if (state.hasThinking) RhoIcons.Thinking else RhoIcons.Tools,
                        contentDescription = null,
                        modifier = Modifier.size(RhoIconSize.md),
                        tint = RhoThemeTokens.colors.mutedContent,
                    )
                }
                ActivitySummaryTitleText(
                    staticText = state.summaryText,
                    liveSpec = state.liveSpec,
                    color = if (state.hasError) {
                        RhoThemeTokens.colors.danger
                    } else {
                        RhoThemeTokens.colors.mutedContent
                    },
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = RhoIcons.ChevronDown,
                    contentDescription = "收起",
                    modifier = Modifier.size(RhoIconSize.md),
                    tint = RhoThemeTokens.colors.mutedContent.copy(alpha = 0.7f),
                )
            }
            HorizontalDivider(
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
            )
        }
    }
}

@Stable
internal data class ActivitySummaryHeaderState(
    val summaryText: String,
    val liveSpec: LiveSummarySpec?,
    val isActiveNow: Boolean,
    val isCurrentlyThinkingIcon: Boolean,
    val hasThinking: Boolean,
    val errorToolCount: Int,
    val isExpanded: Boolean,
    val chevronRotation: State<Float>,
)

@Composable
internal fun ActivitySummaryHeaderRow(
    state: ActivitySummaryHeaderState,
    onHeaderHeightMeasured: (Float) -> Unit,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .fillMaxWidth()
            .onGloballyPositioned { coords ->
                onHeaderHeightMeasured(coords.size.height.toFloat())
            }
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
    ) {
        if (!state.isActiveNow && state.errorToolCount > 0) {
            Icon(
                imageVector = RhoIcons.Error,
                contentDescription = "存在工具调用失败",
                modifier = Modifier.size(RhoIconSize.md),
                tint = RhoThemeTokens.colors.danger,
            )
        } else if (state.isCurrentlyThinkingIcon) {
            Box(
                modifier = Modifier.size(RhoIconSize.md),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(RhoIconSize.sm),
                    strokeWidth = 1.8.dp,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        } else {
            Icon(
                imageVector = if (state.hasThinking) RhoIcons.Thinking else RhoIcons.Tools,
                contentDescription = null,
                modifier = Modifier.size(RhoIconSize.md),
                tint = RhoThemeTokens.colors.mutedContent,
            )
        }
        ActivitySummaryTitleText(
            staticText = state.summaryText,
            liveSpec = state.liveSpec,
            color = if (!state.isActiveNow && state.errorToolCount > 0) {
                RhoThemeTokens.colors.danger
            } else {
                RhoThemeTokens.colors.mutedContent
            },
            modifier = Modifier.weight(1f),
        )
        Icon(
            imageVector = RhoIcons.ChevronRight,
            contentDescription = if (state.isExpanded) "收起" else "展开",
            modifier = Modifier
                .size(RhoIconSize.md)
                .graphicsLayer { rotationZ = state.chevronRotation.value },
            tint = RhoThemeTokens.colors.mutedContent.copy(alpha = 0.7f),
        )
    }
}

@Composable
internal fun ProcessNoteRow(
    block: ContentBlock.TextBlock,
    onClick: () -> Unit,
) {
    val trimmed = remember(block.text) { block.text.trim() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .width(2.dp)
                .fillMaxHeight()
                .background(
                    color = MaterialTheme.colorScheme.outlineVariant,
                    shape = RoundedCornerShape(1.dp),
                ),
        )
        Text(
            text = trimmed,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
internal fun ThinkingPreviewLines(text: String) {
    val tailLines = remember(text) { extractTailThinkingPreview(text) }
    if (tailLines.isNotBlank()) {
        Text(
            text = tailLines,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 24.dp),
        )
    }
}

@Composable
internal fun ThinkingCompactRow(
    block: ContentBlock.ThinkingBlock,
    onClick: () -> Unit,
) {
    val preview = remember(block.text) {
        block.text.replace(ACTIVITY_WHITESPACE_RE, " ").trim().ifEmpty { "思考内容" }
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
    ) {
        if (block.isStreaming) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 1.8.dp,
                color = MaterialTheme.colorScheme.primary,
            )
        } else {
            Icon(
                imageVector = RhoIcons.Thinking,
                contentDescription = null,
                modifier = Modifier.size(RhoIconSize.md),
                tint = RhoThemeTokens.colors.mutedContent,
            )
        }
        Text(
            text = preview,
            style = MaterialTheme.typography.bodyLarge,
            color = RhoThemeTokens.colors.mutedContent,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        LiveDurationText(
            key = "thinking:${block.id}",
            reportedDurationMs = block.durationMs,
            isRunning = block.isStreaming,
            style = MaterialTheme.typography.bodyMedium,
            color = RhoThemeTokens.colors.mutedContent.copy(alpha = 0.7f),
        )
        Icon(
            imageVector = RhoIcons.ChevronRight,
            contentDescription = "查看思考详情",
            modifier = Modifier.size(RhoIconSize.md),
            tint = RhoThemeTokens.colors.mutedContent.copy(alpha = 0.7f),
        )
    }
}

@Composable
internal fun ToolCallCompactRow(
    tool: ContentBlock.ToolCallBlock,
    onClick: () -> Unit,
    liveTimerEnabled: Boolean = true,
) {
    val label = remember(tool.name, tool.arguments) { formatToolCompactLabel(tool) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
    ) {
        when (tool.status) {
            ToolCallStatus.RUNNING -> CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 1.8.dp,
                color = MaterialTheme.colorScheme.primary,
            )

            ToolCallStatus.DONE -> Icon(
                imageVector = RhoIcons.Success,
                contentDescription = null,
                modifier = Modifier.size(RhoIconSize.md),
                tint = RhoThemeTokens.colors.mutedContent,
            )

            ToolCallStatus.ERROR -> Icon(
                imageVector = RhoIcons.Error,
                contentDescription = null,
                modifier = Modifier.size(RhoIconSize.md),
                tint = RhoThemeTokens.colors.danger,
            )

            ToolCallStatus.CANCELLED -> Icon(
                imageVector = RhoIcons.Stop,
                contentDescription = "已停止",
                modifier = Modifier.size(RhoIconSize.sm),
                tint = RhoThemeTokens.colors.mutedContent.copy(alpha = 0.7f),
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = if (tool.status == ToolCallStatus.ERROR) {
                RhoThemeTokens.colors.danger
            } else {
                RhoThemeTokens.colors.mutedContent
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        LiveDurationText(
            key = "tool:${tool.id}",
            reportedDurationMs = tool.durationMs,
            isRunning = liveTimerEnabled && tool.status == ToolCallStatus.RUNNING,
            style = MaterialTheme.typography.bodyMedium,
            color = RhoThemeTokens.colors.mutedContent.copy(alpha = 0.7f),
        )
        Icon(
            imageVector = RhoIcons.ChevronRight,
            contentDescription = "查看调用详情",
            modifier = Modifier.size(RhoIconSize.md),
            tint = RhoThemeTokens.colors.mutedContent.copy(alpha = 0.7f),
        )
    }
}

@Composable
internal fun ConcurrentToolsOverflowRow(
    extraCount: Int,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
    ) {
        Icon(
            imageVector = RhoIcons.Tools,
            contentDescription = null,
            modifier = Modifier.size(RhoIconSize.md),
            tint = RhoThemeTokens.colors.mutedContent.copy(alpha = 0.7f),
        )
        Text(
            text = "另有 $extraCount 个工具正在并发执行",
            style = MaterialTheme.typography.bodyLarge,
            color = RhoThemeTokens.colors.mutedContent.copy(alpha = 0.8f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Icon(
            imageVector = RhoIcons.ChevronRight,
            contentDescription = "展开查看全部工具",
            modifier = Modifier.size(RhoIconSize.md),
            tint = RhoThemeTokens.colors.mutedContent.copy(alpha = 0.7f),
        )
    }
}
