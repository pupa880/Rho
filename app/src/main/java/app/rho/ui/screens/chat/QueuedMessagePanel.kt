package app.rho.ui.screens.chat

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.rho.core.model.Attachment
import app.rho.core.model.ContentBlock
import app.rho.ui.components.QuoteComposer
import java.util.UUID

@Immutable
data class QueuedChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val blocks: List<ContentBlock>,
    val attachments: List<Attachment> = emptyList(),
)

@Immutable
data class ComposerRestoreRequest(
    val id: String = UUID.randomUUID().toString(),
    val conversationId: String,
    val blocks: List<ContentBlock>,
    val attachments: List<Attachment>,
    val focusInput: Boolean,
)

/**
 * Merges multiple queued messages into a single user message separated by newlines,
 * preserving inline quote blocks and deduplicating attachments by URI.
 */
internal fun mergeQueuedMessages(
    items: List<QueuedChatMessage>,
): Pair<List<ContentBlock>, List<Attachment>> {
    val mergedBlocks = ArrayList<ContentBlock>()
    val mergedAttachments = ArrayList<Attachment>()
    val seenUris = HashSet<String>()

    for (item in items) {
        val itemBlocks = item.blocks.filter { block ->
            when (block) {
                is ContentBlock.TextBlock -> block.text.isNotEmpty()
                is ContentBlock.QuoteBlock -> block.text.isNotBlank()
                else -> false
            }
        }
        if (itemBlocks.isNotEmpty()) {
            if (mergedBlocks.isNotEmpty()) {
                val prev = mergedBlocks.last()
                val firstNext = itemBlocks.first()
                if (prev is ContentBlock.TextBlock && firstNext is ContentBlock.TextBlock) {
                    mergedBlocks[mergedBlocks.lastIndex] = prev.copy(text = "${prev.text}\n${firstNext.text}")
                    mergedBlocks.addAll(itemBlocks.drop(1))
                } else {
                    mergedBlocks.add(ContentBlock.TextBlock(text = "\n"))
                    mergedBlocks.addAll(itemBlocks)
                }
            } else {
                mergedBlocks.addAll(itemBlocks)
            }
        }
        for (att in item.attachments) {
            if (seenUris.add(att.uri)) {
                mergedAttachments.add(att)
            }
        }
    }
    return mergedBlocks to mergedAttachments
}

internal fun formatQueuedMessagePreview(item: QueuedChatMessage): String {
    val text = item.blocks.mapNotNull { block ->
        when (block) {
            is ContentBlock.TextBlock -> block.text.takeIf { it.isNotBlank() }
            is ContentBlock.QuoteBlock -> {
                val snippet = QuoteComposer.formatPreviewLine(block.text, maxChars = 14)
                if (snippet.isNotEmpty()) "❝$snippet❞" else null
            }
            else -> null
        }
    }.joinToString(" ")
    val cleanText = QuoteComposer.formatPreviewLine(text, maxChars = 60)
    val attCount = item.attachments.size
    return when {
        cleanText.isNotEmpty() && attCount > 0 -> "$cleanText · $attCount 个附件"
        cleanText.isNotEmpty() -> cleanText
        attCount > 0 -> "（$attCount 个附件）"
        else -> "（空消息）"
    }
}

@Composable
internal fun QueuedMessagesPanel(
    items: List<QueuedChatMessage>,
    onSendNow: () -> Unit,
    onRemoveToComposer: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Schedule,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "待发送（${items.size}）",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Surface(
                    onClick = onSendNow,
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.Send,
                            contentDescription = null,
                            modifier = Modifier.size(13.dp),
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        Text(
                            text = "立即发送",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 112.dp)
                    .animateContentSize(animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing))
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                for (item in items) {
                    val preview = remember(item.blocks, item.attachments) {
                        formatQueuedMessagePreview(item)
                    }
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 10.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = preview,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(
                                onClick = { onRemoveToComposer(item.id) },
                                modifier = Modifier.size(26.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Close,
                                    contentDescription = "退回输入框编辑",
                                    modifier = Modifier.size(15.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
