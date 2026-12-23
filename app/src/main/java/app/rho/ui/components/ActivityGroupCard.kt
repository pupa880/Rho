package app.rho.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.StopCircle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.rho.core.model.ContentBlock
import app.rho.core.model.ToolCallStatus
import app.rho.ui.components.activity.ACTIVITY_WHITESPACE_RE
import app.rho.ui.components.activity.LiveDurationText
import app.rho.ui.components.activity.ThinkingDetailBottomSheet
import app.rho.ui.components.activity.ToolCallDetailBottomSheet
import app.rho.ui.components.activity.buildActiveSummaryText as buildActiveSummaryInternal
import app.rho.ui.components.activity.buildSummaryText as buildSummaryInternal
import app.rho.ui.components.activity.formatToolCompactLabel
import app.rho.ui.components.activity.rememberLiveDurationMs

@Immutable
sealed interface MessageSegment {
    data class ActivityGroup(
        val id: String,
        val items: List<ContentBlock>,
        val isActive: Boolean,
        val durationMs: Long? = null,
    ) : MessageSegment

    data class Text(val block: ContentBlock.TextBlock) : MessageSegment
}

data class StickyThinkingHeader(
    val groupId: String,
    val summaryText: String,
    val isThinking: Boolean,
    val onCollapse: () -> Unit,
)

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
                if (state.isThinking) {
                    Box(
                        modifier = Modifier.size(18.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 1.8.dp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                } else {
                    Icon(
                        imageVector = Icons.Outlined.Psychology,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = state.summaryText,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = Icons.Outlined.ExpandMore,
                    contentDescription = "收起",
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                )
            }
            HorizontalDivider(
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
            )
        }
    }
}

/**
 * Splits ordered assistant content blocks using TextBlock as natural boundaries.
 * Consecutive ThinkingBlock / ToolCallBlock entries merge into a single collapsible ActivityGroup.
 */
fun groupContentBlocks(
    blocks: List<ContentBlock>,
    isMessageStreaming: Boolean,
    groupDurations: Map<String, Long> = emptyMap(),
): List<MessageSegment> {
    val result = ArrayList<MessageSegment>()
    val pendingActivity = ArrayList<ContentBlock>()

    fun flushActivity(active: Boolean) {
        if (pendingActivity.isNotEmpty()) {
            val id = when (val first = pendingActivity.first()) {
                is ContentBlock.ThinkingBlock -> first.id
                is ContentBlock.ToolCallBlock -> first.id
                is ContentBlock.TextBlock -> first.id
                is ContentBlock.QuoteBlock -> first.id
            }
            result.add(
                MessageSegment.ActivityGroup(
                    id = id,
                    items = pendingActivity.toList(),
                    isActive = active,
                    durationMs = groupDurations[id],
                )
            )
            pendingActivity.clear()
        }
    }

    for (block in blocks) {
        if (block is ContentBlock.TextBlock) {
            flushActivity(active = false)
            result.add(MessageSegment.Text(block))
        } else {
            pendingActivity.add(block)
        }
    }
    flushActivity(active = isMessageStreaming)
    return result
}

internal fun buildActiveSummaryText(
    isCurrentlyThinking: Boolean,
    runningToolCount: Int,
    elapsedMs: Long,
): String = buildActiveSummaryInternal(isCurrentlyThinking, runningToolCount, elapsedMs)

internal fun buildSummaryText(
    hasThinking: Boolean,
    thinkingMs: Long,
    toolCount: Int,
    groupDurationMs: Long? = null,
    errorToolCount: Int = 0,
    cancelledToolCount: Int = 0,
    isInterrupted: Boolean = false,
): String = buildSummaryInternal(
    hasThinking = hasThinking,
    thinkingMs = thinkingMs,
    toolCount = toolCount,
    groupDurationMs = groupDurationMs,
    errorToolCount = errorToolCount,
    cancelledToolCount = cancelledToolCount,
    isInterrupted = isInterrupted,
)

private class StickyMeasureState {
    var headerTopInWindowY: Float = Float.NaN
    var cardHeightPx: Float = 0f
    var headerHeightPx: Float = 0f
    var wasPinned: Boolean = false
    var lastPinnedSummary: String = ""
    var lastPinnedThinking: Boolean = false
}

@Composable
fun ActivityGroupCard(
    group: MessageSegment.ActivityGroup,
    modifier: Modifier = Modifier,
    expanded: Boolean? = null,
    onExpandedChange: ((Boolean) -> Unit)? = null,
    isInterrupted: Boolean = false,
    stickyThresholdInWindowY: Float = Float.NaN,
    onStickyHeaderChange: ((groupId: String, state: StickyThinkingHeader?) -> Unit)? = null,
    onCollapseScrollToHeader: ((headerTopInWindowY: Float) -> Unit)? = null,
) {
    var localExpanded by remember(group.id) { mutableStateOf(false) }
    val isExpanded = expanded ?: localExpanded
    val setExpanded: (Boolean) -> Unit = { next ->
        if (onExpandedChange != null) onExpandedChange(next) else localExpanded = next
    }
    var detailTool by remember { mutableStateOf<ContentBlock.ToolCallBlock?>(null) }
    var detailThinking by remember { mutableStateOf<ContentBlock.ThinkingBlock?>(null) }
    val measure = remember(group.id) { StickyMeasureState() }

    val thinkingBlocks = group.items.filterIsInstance<ContentBlock.ThinkingBlock>()
    val toolBlocks = group.items.filterIsInstance<ContentBlock.ToolCallBlock>()
    val hasTools = toolBlocks.isNotEmpty()
    val totalThinkingMs = thinkingBlocks.sumOf { it.durationMs }
    val activeThinking = if (group.isActive) {
        (group.items.lastOrNull() as? ContentBlock.ThinkingBlock)?.takeIf { it.isStreaming }
    } else {
        null
    }
    val runningTools = if (group.isActive) {
        toolBlocks.filter { it.status == ToolCallStatus.RUNNING }
    } else {
        emptyList()
    }
    val errorToolCount = toolBlocks.count { it.status == ToolCallStatus.ERROR }
    val cancelledToolCount = toolBlocks.count { it.status == ToolCallStatus.CANCELLED }
    val isActiveNow = group.isActive
    val isCurrentlyThinkingIcon = activeThinking != null || isActiveNow
    val liveGroupDurationMs = rememberLiveDurationMs(
        key = "group:${group.id}",
        reportedDurationMs = group.durationMs ?: 0L,
        isRunning = isActiveNow,
    )
    val summaryText = if (isActiveNow) {
        buildActiveSummaryText(
            isCurrentlyThinking = activeThinking != null,
            runningToolCount = runningTools.size,
            elapsedMs = liveGroupDurationMs,
        )
    } else {
        remember(
            thinkingBlocks.size,
            toolBlocks.size,
            totalThinkingMs,
            group.durationMs,
            errorToolCount,
            cancelledToolCount,
            isInterrupted,
        ) {
            buildSummaryText(
                hasThinking = thinkingBlocks.isNotEmpty(),
                thinkingMs = totalThinkingMs,
                toolCount = toolBlocks.size,
                groupDurationMs = group.durationMs,
                errorToolCount = errorToolCount,
                cancelledToolCount = cancelledToolCount,
                isInterrupted = isInterrupted,
            )
        }
    }

    val isThinkingOnlyExpanded = !hasTools && isExpanded
    val currentOnStickyChange by rememberUpdatedState(onStickyHeaderChange)
    val currentOnCollapseScroll by rememberUpdatedState(onCollapseScrollToHeader)

    val evaluateSticky = {
        val cb = currentOnStickyChange
        if (cb != null && isThinkingOnlyExpanded && !stickyThresholdInWindowY.isNaN() && !measure.headerTopInWindowY.isNaN() && measure.headerHeightPx > 0f) {
            val shouldPin = measure.headerTopInWindowY < stickyThresholdInWindowY &&
                (measure.headerTopInWindowY + measure.cardHeightPx) > (stickyThresholdInWindowY + measure.headerHeightPx)
            if (shouldPin) {
                if (!measure.wasPinned || measure.lastPinnedSummary != summaryText || measure.lastPinnedThinking != isCurrentlyThinkingIcon) {
                    measure.wasPinned = true
                    measure.lastPinnedSummary = summaryText
                    measure.lastPinnedThinking = isCurrentlyThinkingIcon
                    cb(
                        group.id,
                        StickyThinkingHeader(
                            groupId = group.id,
                            summaryText = summaryText,
                            isThinking = isCurrentlyThinkingIcon,
                            onCollapse = {
                                val topY = measure.headerTopInWindowY
                                setExpanded(false)
                                measure.wasPinned = false
                                cb(group.id, null)
                                if (!topY.isNaN()) {
                                    currentOnCollapseScroll?.invoke(topY)
                                }
                            },
                        ),
                    )
                }
            } else if (measure.wasPinned) {
                measure.wasPinned = false
                cb(group.id, null)
            }
        } else if (measure.wasPinned) {
            measure.wasPinned = false
            cb?.invoke(group.id, null)
        }
    }

    LaunchedEffect(isThinkingOnlyExpanded, summaryText, isCurrentlyThinkingIcon, stickyThresholdInWindowY) {
        evaluateSticky()
    }

    DisposableEffect(group.id) {
        onDispose {
            if (measure.wasPinned) {
                measure.wasPinned = false
                currentOnStickyChange?.invoke(group.id, null)
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .onGloballyPositioned { coords ->
                measure.headerTopInWindowY = coords.positionInWindow().y
                measure.cardHeightPx = coords.size.height.toFloat()
                evaluateSticky()
            },
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .fillMaxWidth()
                .onGloballyPositioned { coords ->
                    measure.headerHeightPx = coords.size.height.toFloat()
                }
                .clip(RoundedCornerShape(10.dp))
                .clickable {
                    val nextExpanded = !isExpanded
                    setExpanded(nextExpanded)
                    if (!nextExpanded && !measure.headerTopInWindowY.isNaN()) {
                        onCollapseScrollToHeader?.invoke(measure.headerTopInWindowY)
                    }
                }
                .padding(vertical = 4.dp),
        ) {
            if (!isActiveNow && errorToolCount > 0) {
                Icon(
                    imageVector = Icons.Outlined.ErrorOutline,
                    contentDescription = "存在工具调用失败",
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.error,
                )
            } else if (isCurrentlyThinkingIcon) {
                Box(
                    modifier = Modifier.size(18.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 1.8.dp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            } else {
                Icon(
                    imageVector = if (thinkingBlocks.isNotEmpty()) Icons.Outlined.Psychology else Icons.Outlined.Build,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = summaryText,
                style = MaterialTheme.typography.bodyLarge,
                color = if (!isActiveNow && errorToolCount > 0) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = if (isExpanded) Icons.Outlined.ExpandMore else Icons.Outlined.ChevronRight,
                contentDescription = if (isExpanded) "收起" else "展开",
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            )
        }

        if (group.isActive && !isExpanded) {
            if (activeThinking != null) {
                ThinkingPreviewLines(text = activeThinking.text)
            } else if (runningTools.isNotEmpty()) {
                for (tool in runningTools) {
                    ToolCallCompactRow(
                        tool = tool,
                        onClick = { detailTool = tool },
                    )
                }
            } else {
                toolBlocks.lastOrNull()?.let { latestTool ->
                    ToolCallCompactRow(
                        tool = latestTool,
                        onClick = { detailTool = latestTool },
                    )
                }
            }
        }

        AnimatedVisibility(visible = isExpanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, top = 4.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (item in group.items) {
                    when (item) {
                        is ContentBlock.ThinkingBlock -> {
                            if (!hasTools) {
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        text = item.text.trim().ifEmpty { "（无思考内容）" },
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(12.dp),
                                    )
                                }
                            } else {
                                ThinkingCompactRow(
                                    block = item,
                                    onClick = { detailThinking = item },
                                )
                            }
                        }

                        is ContentBlock.ToolCallBlock -> {
                            ToolCallCompactRow(
                                tool = item,
                                onClick = { detailTool = item },
                            )
                        }

                        is ContentBlock.TextBlock,
                        is ContentBlock.QuoteBlock,
                        -> Unit
                    }
                }
            }
        }
    }

    detailTool?.let { current ->
        val live = toolBlocks.firstOrNull { it.id == current.id } ?: current
        ToolCallDetailBottomSheet(
            tool = live,
            onDismiss = { detailTool = null },
        )
    }

    detailThinking?.let { current ->
        val live = thinkingBlocks.firstOrNull { it.id == current.id } ?: current
        ThinkingDetailBottomSheet(
            block = live,
            onDismiss = { detailThinking = null },
        )
    }
}

@Composable
private fun ThinkingPreviewLines(text: String) {
    val tailLines = remember(text) {
        val rawLines = text.replace("\r\n", "\n").split("\n").filter { it.isNotBlank() }
        if (rawLines.size <= 3) rawLines.joinToString("\n") else rawLines.takeLast(3).joinToString("\n")
    }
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
private fun ThinkingCompactRow(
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
                imageVector = Icons.Outlined.Psychology,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = preview,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        LiveDurationText(
            key = "thinking:${block.id}",
            reportedDurationMs = block.durationMs,
            isRunning = block.isStreaming,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
        )
        Icon(
            imageVector = Icons.Outlined.ChevronRight,
            contentDescription = "查看思考详情",
            modifier = Modifier.size(18.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
        )
    }
}

@Composable
private fun ToolCallCompactRow(
    tool: ContentBlock.ToolCallBlock,
    onClick: () -> Unit,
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
                imageVector = Icons.Outlined.CheckCircle,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            ToolCallStatus.ERROR -> Icon(
                imageVector = Icons.Outlined.ErrorOutline,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.error,
            )

            ToolCallStatus.CANCELLED -> Icon(
                imageVector = Icons.Outlined.StopCircle,
                contentDescription = "已停止",
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = if (tool.status == ToolCallStatus.ERROR) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        LiveDurationText(
            key = "tool:${tool.id}",
            reportedDurationMs = tool.durationMs,
            isRunning = tool.status == ToolCallStatus.RUNNING,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
        )
        Icon(
            imageVector = Icons.Outlined.ChevronRight,
            contentDescription = "查看调用详情",
            modifier = Modifier.size(18.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
        )
    }
}
