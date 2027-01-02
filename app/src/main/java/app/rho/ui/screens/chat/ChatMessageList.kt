package app.rho.ui.screens.chat

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import app.rho.ui.icons.RhoIcons
import app.rho.ui.theme.RhoIconSize
import app.rho.ui.theme.RhoRadius
import app.rho.ui.theme.RhoThemeTokens
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import app.rho.ui.motion.RhoExpandChevron
import app.rho.ui.motion.RhoReveal
import app.rho.ui.motion.RhoToolbarActionReveal
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.rho.core.model.Attachment
import app.rho.core.model.ChatMessage
import app.rho.ui.audio.AudioSourceContext
import app.rho.ui.audio.LocalAudioSourceContext
import app.rho.ui.components.ActivityGroupCard
import app.rho.ui.components.ActivityGroupStickyConfig
import app.rho.ui.components.FormDialog
import app.rho.ui.components.MarkdownProseChunk
import app.rho.ui.components.StickyThinkingHeader
import app.rho.ui.components.markdown.CodeBlockCard
import app.rho.ui.components.markdown.LatexBlockCard
import app.rho.ui.components.markdown.MarkdownImageCard
import app.rho.ui.components.markdown.SvgCodeBlockCard
import app.rho.ui.components.widget.RhoWidgetCard
import app.rho.ui.components.widget.RhoWidgetCardActions
import app.rho.ui.components.widget.RhoWidgetCardColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatTopBar(
    title: String,
    modelLabel: String,
    isRhoAgent: Boolean = false,
    onOpenDrawer: () -> Unit,
    onOpenModelSheet: () -> Unit,
    onOpenWorkspaceSheet: () -> Unit = {},
    onOpenRhoAgentHub: () -> Unit = {},
    onNewConversation: () -> Unit,
) {
    TopAppBar(
        navigationIcon = {
            IconButton(onClick = onOpenDrawer) {
                Icon(RhoIcons.Menu, contentDescription = "菜单")
            }
        },
        title = {
            AnimatedContent(
                targetState = Triple(title, modelLabel, isRhoAgent),
                transitionSpec = { fadeIn(tween(160)) togetherWith fadeOut(tween(120)) },
                label = "chat_topbar_title",
            ) { (curTitle, curModelLabel, curIsAgent) ->
                Column(
                    modifier = if (curIsAgent) {
                        Modifier.padding(vertical = 2.dp)
                    } else {
                        Modifier
                            .clip(RoundedCornerShape(RhoRadius.sm))
                            .clickable(onClick = onOpenModelSheet)
                            .padding(vertical = 2.dp)
                    },
                ) {
                    Text(
                        text = curTitle,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = if (curIsAgent) "个人助理 · $curModelLabel" else curModelLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = RhoThemeTokens.colors.mutedContent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (!curIsAgent) {
                            Icon(
                                imageVector = RhoIcons.ChevronDown,
                                contentDescription = "切换模型",
                                modifier = Modifier.size(RhoIconSize.xs),
                                tint = RhoThemeTokens.colors.mutedContent,
                            )
                        }
                    }
                }
            }
        },
        actions = {
            RhoToolbarActionReveal(visible = isRhoAgent) {
                IconButton(onClick = onOpenRhoAgentHub) {
                    Icon(
                        imageVector = RhoIcons.Tune,
                        contentDescription = "rho agent 管理",
                    )
                }
            }
            IconButton(onClick = onOpenWorkspaceSheet) {
                Icon(RhoIcons.Workspace, contentDescription = "工作区文件")
            }
            RhoToolbarActionReveal(visible = !isRhoAgent) {
                IconButton(onClick = onNewConversation) {
                    Icon(RhoIcons.NewChat, contentDescription = "新建会话")
                }
            }
        },
    )
}

@Immutable
internal data class ChatItemRenderCallbacks(
    val conversationId: String? = null,
    val isRhoAgent: Boolean = false,
    val codeBg: Color,
    val codeHeaderBg: Color,
    val viewportTopInWindowProvider: () -> Float = { Float.NaN },
    val onToggleActivityGroup: (groupId: String, expanded: Boolean) -> Unit,
    val onStickyHeaderChange: (groupId: String, state: StickyThinkingHeader?) -> Unit,
    val onCollapseScrollToHeader: (headerTopY: Float) -> Unit,
    val onEditUserMessage: (ChatMessage) -> Unit,
    val onOpenImageViewer: (images: List<Attachment>, initialIndex: Int) -> Unit = { _, _ -> },
    val onRetryUserMessage: (ChatMessage) -> Unit = {},
    val onSwitchBranch: (String) -> Unit,
    val onRegenerateMessage: (String) -> Unit,
    val onRetryCurrentRound: (String) -> Unit,
    val onLoadEarlierMessages: () -> Unit = {},
    val onRunAgentTask: (String) -> Unit = {},
    val onContinueProactiveMessage: () -> Unit = {},
    val onPreviewHtml: (html: String, title: String) -> Unit,
    val onOpenHtmlCode: (html: String, title: String) -> Unit,
    val onPreviewWidget: (code: String, title: String) -> Unit,
    val onOpenWidgetCode: (code: String, title: String) -> Unit,
    val onOpenCodeViewer: ((code: String, language: String) -> Unit)?,
)

@Composable
internal fun ChatListItemContent(
    item: ChatListItem,
    callbacks: ChatItemRenderCallbacks,
    isStreaming: Boolean,
    isActivityExpanded: Boolean = false,
    expandedActivityGroupIds: Set<String> = emptySet(),
    isInLastTurn: Boolean = false,
) {
    when (item) {
        is ChatListItem.LoadEarlierBanner -> Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.Center,
        ) {
            Surface(
                onClick = callbacks.onLoadEarlierMessages,
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Text(
                    text = "加载更早的对话（还有 ${item.remainingCount} 条）",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                )
            }
        }

        is ChatListItem.UserMessage -> UserBubbleItem(
            message = item.message,
            branchInfo = item.branchInfo,
            branchSwitchEnabled = !isStreaming,
            onSwitchBranch = callbacks.onSwitchBranch,
            onEdit = if (callbacks.isRhoAgent) null else { { callbacks.onEditUserMessage(item.message) } },
            onImageClick = callbacks.onOpenImageViewer,
            onRetry = if (callbacks.isRhoAgent) null else { { callbacks.onRetryUserMessage(item.message) } },
        )

        is ChatListItem.CompactionDivider -> CompactionDividerCard(meta = item.meta)

        is ChatListItem.AgentImActivity -> AgentImActivityItem(
            item = item,
            callbacks = callbacks,
            isConversationStreaming = isStreaming,
            expanded = item.group.id in expandedActivityGroupIds,
            isInLastTurn = isInLastTurn,
        )

        is ChatListItem.AgentImBubbleChunk -> AgentImBubbleChunkItem(
            item = item,
            callbacks = callbacks,
        )

        is ChatListItem.AgentImFooter -> AgentImFooterItem(
            item = item,
            callbacks = callbacks,
            isConversationStreaming = isStreaming,
        )

        is ChatListItem.AssistantHeader -> AssistantHeaderRow(
            modelId = item.modelId,
            providerName = item.providerName,
            proactiveLabel = item.proactiveLabel,
        )

        is ChatListItem.AssistantActivity -> ActivityGroupCard(
            group = item.group,
            expanded = isActivityExpanded,
            onExpandedChange = { next -> callbacks.onToggleActivityGroup(item.group.id, next) },
            isInterrupted = item.isInterrupted,
            animateFoldTransitions = isInLastTurn && isStreaming,
            stickyConfig = ActivityGroupStickyConfig(
                thresholdProvider = callbacks.viewportTopInWindowProvider,
                onStickyHeaderChange = callbacks.onStickyHeaderChange,
                onCollapseScrollToHeader = callbacks.onCollapseScrollToHeader,
            ),
        )

        is ChatListItem.AssistantChunk -> ChatContentChunkBody(
            itemKey = item.key,
            chunk = item.chunk,
            callbacks = callbacks,
        )

        is ChatListItem.AssistantStatus -> Text(
            text = item.text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        is ChatListItem.AssistantError -> Surface(
            color = MaterialTheme.colorScheme.errorContainer,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = item.errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
                RhoReveal(
                    visible = !isStreaming,
                    enterDurationMs = 180,
                    exitDurationMs = 150,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Surface(
                            onClick = { callbacks.onRetryCurrentRound(item.messageId) },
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
                                    modifier = Modifier.size(RhoIconSize.sm),
                                    tint = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = if (item.hasCompletedToolRounds) "重试当前轮" else "重试",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        }
                        if (item.hasCompletedToolRounds) {
                            Text(
                                text = "保留上方思考与工具结果",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.8f),
                            )
                        }
                    }
                }
            }
        }

        is ChatListItem.AssistantResumeHint -> RhoReveal(
            visible = !isStreaming,
            enterDurationMs = 180,
            exitDurationMs = 150,
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(12.dp),
            ) {
                Row(
                    modifier = Modifier
                        .clickable { callbacks.onRetryCurrentRound(item.messageId) }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = RhoIcons.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(RhoIconSize.sm),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = "继续重试当前轮（保留上方工具结果）",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }

        is ChatListItem.AssistantFooter -> AssistantFooterRow(
            message = item.message,
            isLastAssistant = item.isLastAssistant,
            contextWindow = item.contextWindow,
            estimatedCostText = item.estimatedCostText,
            branchInfo = item.branchInfo,
            branchSwitchEnabled = !isStreaming,
            onSwitchBranch = callbacks.onSwitchBranch,
            onRegenerate = { callbacks.onRegenerateMessage(item.message.id) },
        )
    }
}

@Composable
internal fun ChatContentChunkBody(
    itemKey: String,
    chunk: ChatContentChunk,
    callbacks: ChatItemRenderCallbacks,
) {
    when (chunk) {
        is ChatContentChunk.Prose -> {
            val audioCtx = remember(callbacks.conversationId, itemKey) {
                AudioSourceContext(
                    conversationId = callbacks.conversationId,
                    itemKey = itemKey,
                )
            }
            CompositionLocalProvider(LocalAudioSourceContext provides audioCtx) {
                SelectionContainer {
                    MarkdownProseChunk(
                        markdown = chunk.markdown,
                        isStreaming = chunk.isStreaming,
                    )
                }
            }
        }

        is ChatContentChunk.Image -> {
            val audioCtx = remember(callbacks.conversationId, itemKey) {
                AudioSourceContext(
                    conversationId = callbacks.conversationId,
                    itemKey = itemKey,
                )
            }
            CompositionLocalProvider(LocalAudioSourceContext provides audioCtx) {
                MarkdownImageCard(
                    url = chunk.url,
                    alt = chunk.alt,
                    isStreaming = chunk.isStreaming,
                    referer = chunk.referer,
                )
            }
        }

        is ChatContentChunk.Latex -> LatexBlockCard(
            code = chunk.code,
            languageLabel = chunk.languageLabel,
            isStreaming = chunk.isStreaming,
            headerColor = callbacks.codeHeaderBg,
            bodyColor = callbacks.codeBg,
            onOpenCodeViewer = callbacks.onOpenCodeViewer,
        )

        is ChatContentChunk.Svg -> SvgCodeBlockCard(
            code = chunk.code,
            svgKey = itemKey,
            isStreaming = chunk.isStreaming,
            headerColor = callbacks.codeHeaderBg,
            bodyColor = callbacks.codeBg,
            onOpenCodeViewer = callbacks.onOpenCodeViewer,
        )

        is ChatContentChunk.Widget -> RhoWidgetCard(
            widgetKey = itemKey,
            code = chunk.code,
            colors = RhoWidgetCardColors(
                header = callbacks.codeHeaderBg,
                body = callbacks.codeBg,
            ),
            title = chunk.title,
            heightHintDp = chunk.heightHintDp,
            isStreaming = chunk.isStreaming,
            actions = RhoWidgetCardActions(
                onPreviewFullscreen = callbacks.onPreviewWidget,
                onOpenCodeFullscreen = callbacks.onOpenWidgetCode,
            ),
        )

        is ChatContentChunk.Code -> CodeBlockCard(
            language = chunk.language,
            code = chunk.code,
            isStreaming = chunk.isStreaming,
            headerColor = callbacks.codeHeaderBg,
            bodyColor = callbacks.codeBg,
            onPreviewHtml = callbacks.onPreviewHtml,
            onOpenHtmlCode = callbacks.onOpenHtmlCode,
            onOpenCodeViewer = callbacks.onOpenCodeViewer,
        )
    }
}

@Composable
private fun CompactionDividerCard(
    meta: app.rho.core.model.CompactionCheckpointMeta,
) {
    var expanded by remember(meta.createdAt) { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            HorizontalDivider(
                modifier = Modifier.weight(1f),
                color = MaterialTheme.colorScheme.outlineVariant,
            )
            Surface(
                onClick = { expanded = !expanded },
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = RhoIcons.History,
                        contentDescription = null,
                        modifier = Modifier.size(RhoIconSize.xs),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = when {
                            meta.contextOnly && meta.compactedTurnCount > 0 ->
                                "已折叠上下文 · 归档 ${meta.compactedTurnCount} 轮对话"
                            meta.contextOnly ->
                                "已折叠上下文并开启新对话段"
                            meta.compactedTurnCount > 0 ->
                                "已整理记忆 · 归档 ${meta.compactedTurnCount} 轮对话"
                            else ->
                                "已整理记忆并开启新上下文"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    RhoExpandChevron(
                        expanded = expanded,
                        contentDescription = if (expanded) "收起摘要" else "展开摘要",
                        modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            HorizontalDivider(
                modifier = Modifier.weight(1f),
                color = MaterialTheme.colorScheme.outlineVariant,
            )
        }
        RhoReveal(visible = expanded) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "上下文交接摘要（仅保留此分割线之后的对话发送给模型）",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = meta.summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (!meta.dailyLogPath.isNullOrBlank()) {
                        Text(
                            text = "已归档至 ${meta.dailyLogPath}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun RenameConversationDialog(
    target: DrawerConversationItem,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember(target.id) { mutableStateOf(target.title) }
    FormDialog(
        onDismissRequest = onDismiss,
        title = { Text("重命名会话") },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                singleLine = true,
            )
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(text) },
                enabled = text.isNotBlank(),
            ) { Text("确定") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}
