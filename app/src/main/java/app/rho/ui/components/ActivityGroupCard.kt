package app.rho.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.rho.core.model.ContentBlock
import app.rho.core.model.ToolCallStatus

sealed interface MessageSegment {
    data class ActivityGroup(
        val id: String,
        val items: List<ContentBlock>,
        val isActive: Boolean,
    ) : MessageSegment

    data class Text(val block: ContentBlock.TextBlock) : MessageSegment
}

/**
 * Splits ordered assistant content blocks using TextBlock as natural boundaries.
 * Consecutive ThinkingBlock / ToolCallBlock entries merge into a single collapsible ActivityGroup.
 */
fun groupContentBlocks(blocks: List<ContentBlock>, isMessageStreaming: Boolean): List<MessageSegment> {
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
            result.add(MessageSegment.ActivityGroup(id = id, items = pendingActivity.toList(), isActive = active))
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

@Composable
fun ActivityGroupCard(
    group: MessageSegment.ActivityGroup,
    modifier: Modifier = Modifier,
    onCollapseScrollToHeader: ((headerTopInWindowY: Float) -> Unit)? = null,
) {
    var expanded by remember(group.id) { mutableStateOf(false) }
    var headerTopInWindowY by remember(group.id) { mutableFloatStateOf(Float.NaN) }

    val thinkingBlocks = group.items.filterIsInstance<ContentBlock.ThinkingBlock>()
    val toolBlocks = group.items.filterIsInstance<ContentBlock.ToolCallBlock>()
    val totalThinkingMs = thinkingBlocks.sumOf { it.durationMs }
    val summaryText = remember(thinkingBlocks.size, toolBlocks.size, totalThinkingMs, group.isActive) {
        buildSummaryText(
            hasThinking = thinkingBlocks.isNotEmpty(),
            thinkingMs = totalThinkingMs,
            toolCount = toolBlocks.size,
            isActive = group.isActive,
        )
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .onGloballyPositioned { coords ->
                headerTopInWindowY = coords.positionInWindow().y
            }
            .clip(RoundedCornerShape(10.dp))
            .clickable {
                val nextExpanded = !expanded
                expanded = nextExpanded
                if (!nextExpanded && !headerTopInWindowY.isNaN()) {
                    onCollapseScrollToHeader?.invoke(headerTopInWindowY)
                }
            }
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        // When finished (or expanded), show the crisp 1-line summary header.
        if (!group.isActive || expanded) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = if (expanded) Icons.Outlined.ExpandMore else Icons.Outlined.ChevronRight,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = summaryText,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // Active & collapsed state:
        // - Active thinking shows up to the latest 3 lines (adapting naturally when < 3 lines).
        // - Tool calls stack 1 line each (Scheme B: tool name + duration).
        if (group.isActive && !expanded) {
            val activeThinking = thinkingBlocks.lastOrNull()
            if (activeThinking != null && activeThinking.isStreaming) {
                ThinkingPreviewRow(
                    text = activeThinking.text,
                    durationMs = totalThinkingMs,
                )
            }
            for (tool in toolBlocks) {
                ToolCallCompactRow(tool)
            }
            // Fallback row if thinking finished and no tool calls started yet before text arrives.
            if ((activeThinking == null || !activeThinking.isStreaming) && toolBlocks.isEmpty()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Psychology,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = summaryText,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // Expanded state: chronological full details for every thinking block & tool call.
        AnimatedVisibility(visible = expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, top = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (item in group.items) {
                    when (item) {
                        is ContentBlock.ThinkingBlock -> {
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
                        }

                        is ContentBlock.ToolCallBlock -> {
                            ToolCallExpandedRow(item)
                        }

                        is ContentBlock.TextBlock,
                        is ContentBlock.QuoteBlock,
                        -> Unit
                    }
                }
            }
        }
    }
}

@Composable
private fun ThinkingPreviewRow(
    text: String,
    durationMs: Long,
) {
    val tailLines = remember(text) {
        val rawLines = text.replace("\r\n", "\n").split("\n").filter { it.isNotBlank() }
        if (rawLines.size <= 3) rawLines.joinToString("\n") else rawLines.takeLast(3).joinToString("\n")
    }
    val secs = (durationMs / 1000L).coerceAtLeast(0L)
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = if (secs > 0) "思考中 · ${secs}s" else "思考中…",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (tailLines.isNotBlank()) {
            Text(
                text = tailLines,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 22.dp),
            )
        }
    }
}

@Composable
private fun ToolCallCompactRow(tool: ContentBlock.ToolCallBlock) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.fillMaxWidth(),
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
        }
        Text(
            text = "调用 ${tool.name}",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Text(
            text = formatDuration(tool.durationMs),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
        )
    }
}

@Composable
private fun ToolCallExpandedRow(tool: ContentBlock.ToolCallBlock) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Build,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "${tool.name} · ${formatDuration(tool.durationMs)}",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            if (tool.arguments.isNotBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = tool.arguments,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 6,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!tool.result.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = tool.result,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 6,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private fun buildSummaryText(
    hasThinking: Boolean,
    thinkingMs: Long,
    toolCount: Int,
    isActive: Boolean,
): String {
    val parts = ArrayList<String>()
    if (hasThinking) {
        val label = if (isActive) "思考中" else "思考了 ${formatDuration(thinkingMs)}"
        parts.add(label)
    }
    if (toolCount > 0) {
        parts.add("调用了 $toolCount 个工具")
    }
    return parts.joinToString("，").ifEmpty { "处理完成" }
}

private fun formatDuration(ms: Long): String {
    if (ms < 1000L) return "${(ms / 100L) / 10.0} 秒"
    val secs = ms / 1000.0
    return if (secs < 10.0) "${"%.1f".format(secs)} 秒" else "${secs.toInt()} 秒"
}
