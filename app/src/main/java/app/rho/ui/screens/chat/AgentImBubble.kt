package app.rho.ui.screens.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import app.rho.ui.icons.RhoIcons
import app.rho.ui.theme.RhoIconSize
import app.rho.ui.theme.RhoRadius
import app.rho.ui.theme.RhoThemeTokens
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.rho.ui.RhoMark
import app.rho.ui.audio.AudioSourceContext
import app.rho.ui.audio.LocalAudioSourceContext
import app.rho.ui.components.ActivityGroupCard
import app.rho.ui.components.MarkdownProseChunk
import app.rho.ui.components.MessageSegment
import app.rho.ui.components.markdown.CodeBlockCard
import app.rho.ui.components.markdown.LatexBlockCard
import app.rho.ui.components.markdown.MarkdownImageCard
import app.rho.ui.components.markdown.SvgCodeBlockCard
import app.rho.ui.components.widget.LocalInlineSurfaceColor
import app.rho.ui.components.widget.RhoWidgetCard
import app.rho.ui.motion.RhoReveal
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val IM_TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
private val AGENT_MARK_SIZE = 18.dp

@Immutable
internal sealed interface AgentBubblePart {
    val key: String

    data class Activity(
        override val key: String,
        val group: MessageSegment.ActivityGroup,
        val isInterrupted: Boolean,
    ) : AgentBubblePart

    data class Prose(
        override val key: String,
        val markdown: String,
        val isStreaming: Boolean,
    ) : AgentBubblePart

    data class Image(
        override val key: String,
        val url: String,
        val alt: String,
        val referer: String? = null,
        val isStreaming: Boolean = false,
    ) : AgentBubblePart

    data class Latex(
        override val key: String,
        val code: String,
        val languageLabel: String,
        val isStreaming: Boolean,
    ) : AgentBubblePart

    data class Svg(
        override val key: String,
        val code: String,
        val isStreaming: Boolean,
    ) : AgentBubblePart

    data class Widget(
        override val key: String,
        val code: String,
        val title: String,
        val heightHintDp: Int?,
        val isStreaming: Boolean,
    ) : AgentBubblePart

    data class Code(
        override val key: String,
        val language: String,
        val code: String,
        val isStreaming: Boolean,
    ) : AgentBubblePart
}

@Composable
private fun AgentImRowFrame(
    isMessageStart: Boolean,
    createdAt: Long,
    proactiveLabel: String?,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (isMessageStart) {
            val timeText = remember(createdAt) {
                IM_TIME_FMT.format(Instant.ofEpochMilli(createdAt).atZone(ZoneId.systemDefault()))
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                RhoMark(size = AGENT_MARK_SIZE)
                Text(
                    text = timeText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                )
                if (!proactiveLabel.isNullOrBlank()) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.75f),
                        shape = RoundedCornerShape(999.dp),
                    ) {
                        Text(
                            text = proactiveLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 1.dp),
                        )
                    }
                }
            }
        }
        content()
    }
}

@Composable
internal fun AgentImActivityItem(
    item: ChatListItem.AgentImActivity,
    callbacks: ChatItemRenderCallbacks,
    isConversationStreaming: Boolean,
    expanded: Boolean,
    isInLastTurn: Boolean,
) {
    AgentImRowFrame(
        isMessageStart = item.isMessageStart,
        createdAt = item.createdAt,
        proactiveLabel = item.proactiveLabel,
    ) {
        ActivityGroupCard(
            group = item.group,
            expanded = expanded,
            onExpandedChange = { next -> callbacks.onToggleActivityGroup(item.group.id, next) },
            isInterrupted = item.isInterrupted,
            animateFoldTransitions = isInLastTurn && isConversationStreaming,
            stickyThresholdProvider = callbacks.viewportTopInWindowProvider,
            onStickyHeaderChange = callbacks.onStickyHeaderChange,
            onCollapseScrollToHeader = callbacks.onCollapseScrollToHeader,
        )
    }
}

@Composable
internal fun AgentImBubbleChunkItem(
    item: ChatListItem.AgentImBubbleChunk,
    callbacks: ChatItemRenderCallbacks,
) {
    val shape = remember(item.isFirstInBubble, item.isLastInBubble) {
        RoundedCornerShape(
            topStart = if (item.isFirstInBubble) 4.dp else 0.dp,
            topEnd = if (item.isFirstInBubble) 18.dp else 0.dp,
            bottomEnd = if (item.isLastInBubble) 18.dp else 0.dp,
            bottomStart = if (item.isLastInBubble) 18.dp else 0.dp,
        )
    }
    val topPad = if (item.isFirstInBubble) 10.dp else 4.dp
    val bottomPad = if (item.isLastInBubble) 10.dp else 4.dp

    val borderColor = RhoThemeTokens.colors.agentBubbleBorder
    val isSingleChunk = item.isFirstInBubble && item.isLastInBubble

    AgentImRowFrame(
        isMessageStart = item.isMessageStart,
        createdAt = item.createdAt,
        proactiveLabel = item.proactiveLabel,
    ) {
        Surface(
            shape = shape,
            color = RhoThemeTokens.colors.agentBubbleContainer,
            border = if (borderColor != null && isSingleChunk) BorderStroke(0.75.dp, borderColor) else null,
            modifier = (if (item.isMultiChunkBubble) Modifier.fillMaxWidth() else Modifier)
                .then(
                    if (borderColor != null && !isSingleChunk) {
                        Modifier.drawMultiChunkBubbleBorder(
                            color = borderColor,
                            isFirst = item.isFirstInBubble,
                            isLast = item.isLastInBubble,
                        )
                    } else {
                        Modifier
                    },
                ),
        ) {
            Box(
                modifier = Modifier.padding(
                    start = 13.dp,
                    end = 13.dp,
                    top = topPad,
                    bottom = bottomPad,
                ),
            ) {
                CompositionLocalProvider(
                    LocalInlineSurfaceColor provides RhoThemeTokens.colors.agentBubbleContainer,
                ) {
                val placeholder = item.placeholderText
                if (placeholder != null) {
                    Text(
                        text = placeholder,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    when (val part = item.part) {
                        is AgentBubblePart.Prose -> {
                            val audioCtx = remember(callbacks.conversationId, part.key) {
                                AudioSourceContext(
                                    conversationId = callbacks.conversationId,
                                    itemKey = part.key,
                                )
                            }
                            CompositionLocalProvider(LocalAudioSourceContext provides audioCtx) {
                                SelectionContainer {
                                    MarkdownProseChunk(
                                        markdown = part.markdown,
                                        isStreaming = part.isStreaming,
                                    )
                                }
                            }
                        }

                        is AgentBubblePart.Image -> {
                            val audioCtx = remember(callbacks.conversationId, part.key) {
                                AudioSourceContext(
                                    conversationId = callbacks.conversationId,
                                    itemKey = part.key,
                                )
                            }
                            CompositionLocalProvider(LocalAudioSourceContext provides audioCtx) {
                                MarkdownImageCard(
                                    url = part.url,
                                    alt = part.alt,
                                    isStreaming = part.isStreaming,
                                    referer = part.referer,
                                )
                            }
                        }

                        is AgentBubblePart.Latex -> LatexBlockCard(
                            code = part.code,
                            languageLabel = part.languageLabel,
                            isStreaming = part.isStreaming,
                            headerColor = callbacks.codeHeaderBg,
                            bodyColor = callbacks.codeBg,
                            onOpenCodeViewer = callbacks.onOpenCodeViewer,
                        )

                        is AgentBubblePart.Svg -> SvgCodeBlockCard(
                            code = part.code,
                            svgKey = item.key,
                            isStreaming = part.isStreaming,
                            headerColor = callbacks.codeHeaderBg,
                            bodyColor = callbacks.codeBg,
                            onOpenCodeViewer = callbacks.onOpenCodeViewer,
                        )

                        is AgentBubblePart.Widget -> RhoWidgetCard(
                            widgetKey = item.key,
                            code = part.code,
                            title = part.title,
                            heightHintDp = part.heightHintDp,
                            isStreaming = part.isStreaming,
                            headerColor = callbacks.codeHeaderBg,
                            bodyColor = callbacks.codeBg,
                            onPreviewFullscreen = callbacks.onPreviewWidget,
                            onOpenCodeFullscreen = callbacks.onOpenWidgetCode,
                        )

                        is AgentBubblePart.Code -> CodeBlockCard(
                            language = part.language,
                            code = part.code,
                            isStreaming = part.isStreaming,
                            headerColor = callbacks.codeHeaderBg,
                            bodyColor = callbacks.codeBg,
                            onPreviewHtml = callbacks.onPreviewHtml,
                            onOpenHtmlCode = callbacks.onOpenHtmlCode,
                            onOpenCodeViewer = callbacks.onOpenCodeViewer,
                        )

                        is AgentBubblePart.Activity, null -> Unit
                    }
                }
                }
            }
        }
    }
}

@Composable
internal fun AgentImFooterItem(
    item: ChatListItem.AgentImFooter,
    callbacks: ChatItemRenderCallbacks,
    isConversationStreaming: Boolean,
) {
    val msg = item.message
    val errMsg = msg.errorMessage

    AgentImRowFrame(
        isMessageStart = item.isMessageStart,
        createdAt = item.createdAt,
        proactiveLabel = item.proactiveLabel,
    ) {
        RhoReveal(
            value = errMsg,
            resetKey = msg.id,
            enterDurationMs = 200,
            exitDurationMs = 160,
        ) { shownErr ->
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(12.dp),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = shownErr,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                    RhoReveal(
                        visible = !isConversationStreaming,
                        enterDurationMs = 180,
                        exitDurationMs = 150,
                    ) {
                        Surface(
                            onClick = { callbacks.onRetryCurrentRound(msg.id) },
                            shape = RoundedCornerShape(RhoRadius.full),
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Icon(
                                    imageVector = RhoIcons.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(RhoIconSize.xs),
                                )
                                Text(
                                    text = if (item.hasCompletedToolRounds) "重试当前轮" else "重试",
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                        }
                    }
                }
            }
        }

        RhoReveal(
            visible = errMsg == null && !item.isMsgStreaming && msg.isInterrupted && item.hasCompletedToolRounds && !isConversationStreaming,
            enterDurationMs = 200,
            exitDurationMs = 160,
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(12.dp),
            ) {
                Row(
                    modifier = Modifier
                        .clickable { callbacks.onRetryCurrentRound(msg.id) }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = RhoIcons.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(RhoIconSize.xs),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = "继续当前轮",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }

        RhoReveal(
            visible = !item.isMsgStreaming,
            enterDurationMs = 200,
            exitDurationMs = 150,
        ) {
            AssistantFooterRow(
                message = msg,
                isLastAssistant = item.isLastAssistant,
                contextWindow = item.contextWindow,
                estimatedCostText = item.estimatedCostText,
                branchInfo = item.branchInfo,
                branchSwitchEnabled = !isConversationStreaming,
                onSwitchBranch = callbacks.onSwitchBranch,
                onRegenerate = { callbacks.onRegenerateMessage(msg.id) },
            )
        }
    }
}

private fun Modifier.drawMultiChunkBubbleBorder(
    color: Color,
    isFirst: Boolean,
    isLast: Boolean,
): Modifier = drawWithContent {
    drawContent()
    val strokePx = 0.75.dp.toPx()
    val half = strokePx / 2f
    val w = size.width
    val h = size.height
    val stroke = Stroke(width = strokePx)
    when {
        isFirst -> {
            val rTL = 4.dp.toPx()
            val rTR = 18.dp.toPx()
            val path = Path().apply {
                moveTo(half, h)
                lineTo(half, half + rTL)
                arcTo(
                    rect = Rect(half, half, half + 2f * rTL, half + 2f * rTL),
                    startAngleDegrees = 180f,
                    sweepAngleDegrees = 90f,
                    forceMoveTo = false,
                )
                lineTo(w - half - rTR, half)
                arcTo(
                    rect = Rect(w - half - 2f * rTR, half, w - half, half + 2f * rTR),
                    startAngleDegrees = 270f,
                    sweepAngleDegrees = 90f,
                    forceMoveTo = false,
                )
                lineTo(w - half, h)
            }
            drawPath(path = path, color = color, style = stroke)
        }

        isLast -> {
            val rBL = 18.dp.toPx()
            val rBR = 18.dp.toPx()
            val path = Path().apply {
                moveTo(half, 0f)
                lineTo(half, h - half - rBL)
                arcTo(
                    rect = Rect(half, h - half - 2f * rBL, half + 2f * rBL, h - half),
                    startAngleDegrees = 180f,
                    sweepAngleDegrees = -90f,
                    forceMoveTo = false,
                )
                lineTo(w - half - rBR, h - half)
                arcTo(
                    rect = Rect(w - half - 2f * rBR, h - half - 2f * rBR, w - half, h - half),
                    startAngleDegrees = 90f,
                    sweepAngleDegrees = -90f,
                    forceMoveTo = false,
                )
                lineTo(w - half, 0f)
            }
            drawPath(path = path, color = color, style = stroke)
        }

        else -> {
            drawLine(color = color, start = Offset(half, 0f), end = Offset(half, h), strokeWidth = strokePx)
            drawLine(color = color, start = Offset(w - half, 0f), end = Offset(w - half, h), strokeWidth = strokePx)
        }
    }
}
