package app.rho.ui.screens.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import app.rho.core.model.BranchInfo
import app.rho.core.model.ChatMessage
import app.rho.ui.RhoMark
import app.rho.ui.audio.AudioSourceContext
import app.rho.ui.audio.LocalAudioSourceContext
import app.rho.ui.components.ActivityGroupCard
import app.rho.ui.components.MarkdownProseChunk
import app.rho.ui.components.MessageSegment
import app.rho.ui.components.verticalRevealEnter
import app.rho.ui.components.verticalRevealExit
import app.rho.ui.components.markdown.CodeBlockCard
import app.rho.ui.components.markdown.LatexBlockCard
import app.rho.ui.components.markdown.MarkdownRenderChunk
import app.rho.ui.components.markdown.SvgCodeBlockCard
import app.rho.ui.components.widget.RhoWidgetCard
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val IM_TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

@Immutable
internal sealed interface AgentBubblePart {
    data class Activity(
        val key: String,
        val group: MessageSegment.ActivityGroup,
        val isInterrupted: Boolean,
    ) : AgentBubblePart

    data class Prose(
        val key: String,
        val markdown: String,
        val isStreaming: Boolean,
    ) : AgentBubblePart

    data class Latex(
        val key: String,
        val code: String,
        val languageLabel: String,
        val isStreaming: Boolean,
    ) : AgentBubblePart

    data class Svg(
        val key: String,
        val code: String,
        val isStreaming: Boolean,
    ) : AgentBubblePart

    data class Widget(
        val key: String,
        val code: String,
        val title: String,
        val heightHintDp: Int?,
        val isStreaming: Boolean,
    ) : AgentBubblePart

    data class Code(
        val key: String,
        val language: String,
        val code: String,
        val isStreaming: Boolean,
    ) : AgentBubblePart
}

@Immutable
internal data class AgentImBubbleModel(
    val message: ChatMessage,
    val parts: List<AgentBubblePart>,
    val isMsgStreaming: Boolean,
    val isLastAssistant: Boolean,
    val hasCompletedToolRounds: Boolean,
    val contextWindow: Int?,
    val estimatedCostText: String?,
    val branchInfo: BranchInfo?,
    val proactiveLabel: String?,
)

private sealed interface AgentBubbleRun {
    data class ActivityRun(val activity: AgentBubblePart.Activity) : AgentBubbleRun
    data class Bubble(val parts: List<AgentBubblePart>) : AgentBubbleRun
}

/**
 * Left-aligned IM-style assistant bubble used exclusively in `rho agent` conversations,
 * pairing visually with the right-aligned [UserBubbleItem] while retaining full Markdown,
 * audio player, code, SVG, widget, and collapsible activity support.
 */
@Composable
internal fun AgentImBubbleItem(
    model: AgentImBubbleModel,
    callbacks: ChatItemRenderCallbacks,
    isConversationStreaming: Boolean,
    expandedActivityGroupIds: Set<String>,
    isInLastTurn: Boolean,
) {
    val msg = model.message
    val maxBubbleWidth = (LocalConfiguration.current.screenWidthDp * 0.80f).dp
    val timeText = remember(msg.createdAt) {
        IM_TIME_FMT.format(Instant.ofEpochMilli(msg.createdAt).atZone(ZoneId.systemDefault()))
    }
    val bubbleShape = remember {
        RoundedCornerShape(topStart = 4.dp, topEnd = 18.dp, bottomEnd = 18.dp, bottomStart = 18.dp)
    }

    // Group consecutive non-activity parts into reply bubbles while preserving exact
    // chronological interleaving with ActivityGroupCard (matching normal chat flow).
    val orderedRuns = remember(model.parts) {
        buildList<AgentBubbleRun> {
            val pendingContent = mutableListOf<AgentBubblePart>()
            fun flushContent() {
                if (pendingContent.isNotEmpty()) {
                    add(AgentBubbleRun.Bubble(pendingContent.toList()))
                    pendingContent.clear()
                }
            }
            for (part in model.parts) {
                if (part is AgentBubblePart.Activity) {
                    flushContent()
                    add(AgentBubbleRun.ActivityRun(part))
                } else {
                    pendingContent.add(part)
                }
            }
            flushContent()
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        // Left agent avatar
        Box(
            modifier = Modifier
                .padding(top = 2.dp)
                .size(30.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)),
            contentAlignment = Alignment.Center,
        ) {
            RhoMark(size = 18.dp)
        }

        Column(
            modifier = Modifier.widthIn(max = maxBubbleWidth),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            // Compact meta header: time + optional proactive task badge
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = timeText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                )
                if (!model.proactiveLabel.isNullOrBlank()) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.75f),
                        shape = RoundedCornerShape(999.dp),
                    ) {
                        Text(
                            text = model.proactiveLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 1.dp),
                        )
                    }
                }
            }

            for (run in orderedRuns) {
                when (run) {
                    is AgentBubbleRun.ActivityRun -> {
                        val act = run.activity
                        ActivityGroupCard(
                            group = act.group,
                            expanded = act.group.id in expandedActivityGroupIds,
                            onExpandedChange = { next -> callbacks.onToggleActivityGroup(act.group.id, next) },
                            isInterrupted = act.isInterrupted,
                            animateFoldTransitions = isInLastTurn && isConversationStreaming,
                            stickyThresholdProvider = callbacks.viewportTopInWindowProvider,
                            onStickyHeaderChange = callbacks.onStickyHeaderChange,
                            onCollapseScrollToHeader = callbacks.onCollapseScrollToHeader,
                            onShrinkStart = if (isInLastTurn) callbacks.onActivityShrinkStart else null,
                            onShrinkEnd = if (isInLastTurn) callbacks.onActivityShrinkEnd else null,
                        )
                    }

                    is AgentBubbleRun.Bubble -> {
                        Surface(
                            shape = bubbleShape,
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 13.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                for (part in run.parts) {
                                    when (part) {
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
                                            svgKey = part.key,
                                            isStreaming = part.isStreaming,
                                            headerColor = callbacks.codeHeaderBg,
                                            bodyColor = callbacks.codeBg,
                                            onOpenCodeViewer = callbacks.onOpenCodeViewer,
                                        )

                                        is AgentBubblePart.Widget -> RhoWidgetCard(
                                            widgetKey = part.key,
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

                                        is AgentBubblePart.Activity -> Unit
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Placeholder bubble when streaming/stopped with no rendered content yet
            val hasBubbleRun = orderedRuns.any { it is AgentBubbleRun.Bubble }
            val showPlaceholderBubble = !hasBubbleRun && (
                (model.isMsgStreaming && msg.blocks.isEmpty()) ||
                    (!model.isMsgStreaming && msg.isInterrupted && msg.blocks.isEmpty())
                )
            val placeholderText = if (model.isMsgStreaming) "正在输入…" else "已停止生成"
            val lastPlaceholderHolder = remember(msg.id) { arrayOf(placeholderText) }
            if (showPlaceholderBubble) lastPlaceholderHolder[0] = placeholderText
            AnimatedVisibility(
                visible = showPlaceholderBubble,
                enter = verticalRevealEnter(durationMs = 180),
                exit = verticalRevealExit(durationMs = 160),
            ) {
                Surface(
                    shape = bubbleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                    Text(
                        text = if (showPlaceholderBubble) placeholderText else lastPlaceholderHolder[0],
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 13.dp, vertical = 10.dp),
                    )
                }
            }

            // Error / resume hint
            val errMsg = msg.errorMessage
            val lastErrorHolder = remember(msg.id) { arrayOfNulls<String>(1) }
            if (errMsg != null) lastErrorHolder[0] = errMsg
            AnimatedVisibility(
                visible = errMsg != null,
                enter = verticalRevealEnter(durationMs = 200),
                exit = verticalRevealExit(durationMs = 160),
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = errMsg ?: lastErrorHolder[0].orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        AnimatedVisibility(
                            visible = !isConversationStreaming,
                            enter = verticalRevealEnter(durationMs = 180),
                            exit = verticalRevealExit(durationMs = 150),
                        ) {
                            Surface(
                                onClick = { callbacks.onRetryCurrentRound(msg.id) },
                                shape = RoundedCornerShape(18.dp),
                                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Refresh,
                                        contentDescription = null,
                                        modifier = Modifier.size(14.dp),
                                    )
                                    Text(
                                        text = if (model.hasCompletedToolRounds) "重试当前轮" else "重试",
                                        style = MaterialTheme.typography.labelMedium,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            AnimatedVisibility(
                visible = errMsg == null && !model.isMsgStreaming && msg.isInterrupted && model.hasCompletedToolRounds && !isConversationStreaming,
                enter = verticalRevealEnter(durationMs = 200),
                exit = verticalRevealExit(durationMs = 160),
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
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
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

            // Compact footer
            AnimatedVisibility(
                visible = !model.isMsgStreaming,
                enter = verticalRevealEnter(durationMs = 200),
                exit = verticalRevealExit(durationMs = 150),
            ) {
                AssistantFooterRow(
                    message = msg,
                    isLastAssistant = model.isLastAssistant,
                    contextWindow = model.contextWindow,
                    estimatedCostText = model.estimatedCostText,
                    branchInfo = model.branchInfo,
                    branchSwitchEnabled = !isConversationStreaming,
                    onSwitchBranch = callbacks.onSwitchBranch,
                    onRegenerate = { callbacks.onRegenerateMessage(msg.id) },
                )
            }
        }
    }
}
