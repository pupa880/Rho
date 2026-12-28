package app.rho.ui.screens.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddComment
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import app.rho.ui.components.FormDialog
import app.rho.ui.components.MarkdownProseChunk
import app.rho.ui.components.StickyThinkingHeader
import app.rho.ui.components.markdown.CodeBlockCard
import app.rho.ui.components.markdown.LatexBlockCard
import app.rho.ui.components.markdown.SvgCodeBlockCard
import app.rho.ui.components.widget.RhoWidgetCard

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatTopBar(
    title: String,
    modelLabel: String,
    onOpenDrawer: () -> Unit,
    onOpenModelSheet: () -> Unit,
    onOpenWorkspaceSheet: () -> Unit = {},
    onNewConversation: () -> Unit,
) {
    TopAppBar(
        navigationIcon = {
            IconButton(onClick = onOpenDrawer) {
                Icon(Icons.Outlined.Menu, contentDescription = "菜单")
            }
        },
        title = {
            Column(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onOpenModelSheet)
                    .padding(vertical = 2.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = modelLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Icon(
                        imageVector = Icons.Outlined.KeyboardArrowDown,
                        contentDescription = "切换模型",
                        modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        actions = {
            IconButton(onClick = onOpenWorkspaceSheet) {
                Icon(Icons.Outlined.FolderOpen, contentDescription = "工作区文件")
            }
            IconButton(onClick = onNewConversation) {
                Icon(Icons.Outlined.AddComment, contentDescription = "新建会话")
            }
        },
    )
}

@Immutable
internal data class ChatItemRenderCallbacks(
    val conversationId: String? = null,
    val codeBg: Color,
    val codeHeaderBg: Color,
    val viewportTopInWindowProvider: () -> Float = { Float.NaN },
    val onToggleActivityGroup: (groupId: String, expanded: Boolean) -> Unit,
    val onStickyHeaderChange: (groupId: String, state: StickyThinkingHeader?) -> Unit,
    val onCollapseScrollToHeader: (headerTopY: Float) -> Unit,
    val onActivityShrinkStart: (token: String, heightPx: Int, heightIncludedInOuter: Boolean) -> Unit = { _, _, _ -> },
    val onActivityShrinkEnd: (token: String) -> Unit = {},
    val onEditUserMessage: (ChatMessage) -> Unit,
    val onOpenImageViewer: (images: List<Attachment>, initialIndex: Int) -> Unit = { _, _ -> },
    val onRetryUserMessage: (ChatMessage) -> Unit = {},
    val onSwitchBranch: (String) -> Unit,
    val onRegenerateMessage: (String) -> Unit,
    val onRetryCurrentRound: (String) -> Unit,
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
    isInLastTurn: Boolean = false,
) {
    when (item) {
        is ChatListItem.UserMessage -> UserBubbleItem(
            message = item.message,
            branchInfo = item.branchInfo,
            branchSwitchEnabled = !isStreaming,
            onSwitchBranch = callbacks.onSwitchBranch,
            onEdit = { callbacks.onEditUserMessage(item.message) },
            onImageClick = callbacks.onOpenImageViewer,
            onRetry = { callbacks.onRetryUserMessage(item.message) },
        )

        is ChatListItem.AssistantHeader -> AssistantHeaderRow(
            modelId = item.modelId,
            providerName = item.providerName,
        )

        is ChatListItem.AssistantActivity -> ActivityGroupCard(
            group = item.group,
            expanded = isActivityExpanded,
            onExpandedChange = { next -> callbacks.onToggleActivityGroup(item.group.id, next) },
            isInterrupted = item.isInterrupted,
            animateFoldTransitions = isInLastTurn && isStreaming,
            stickyThresholdProvider = callbacks.viewportTopInWindowProvider,
            onStickyHeaderChange = callbacks.onStickyHeaderChange,
            onCollapseScrollToHeader = callbacks.onCollapseScrollToHeader,
            onShrinkStart = if (isInLastTurn) callbacks.onActivityShrinkStart else null,
            onShrinkEnd = if (isInLastTurn) callbacks.onActivityShrinkEnd else null,
        )

        is ChatListItem.AssistantProse -> {
            val audioCtx = remember(callbacks.conversationId, item.key) {
                AudioSourceContext(
                    conversationId = callbacks.conversationId,
                    itemKey = item.key,
                )
            }
            CompositionLocalProvider(LocalAudioSourceContext provides audioCtx) {
                SelectionContainer {
                    MarkdownProseChunk(
                        markdown = item.markdown,
                        isStreaming = item.isStreaming,
                    )
                }
            }
        }

        is ChatListItem.AssistantLatex -> LatexBlockCard(
            code = item.code,
            languageLabel = item.languageLabel,
            isStreaming = item.isStreaming,
            headerColor = callbacks.codeHeaderBg,
            bodyColor = callbacks.codeBg,
            onOpenCodeViewer = callbacks.onOpenCodeViewer,
        )

        is ChatListItem.AssistantSvg -> SvgCodeBlockCard(
            code = item.code,
            svgKey = item.key,
            isStreaming = item.isStreaming,
            headerColor = callbacks.codeHeaderBg,
            bodyColor = callbacks.codeBg,
            onOpenCodeViewer = callbacks.onOpenCodeViewer,
        )

        is ChatListItem.AssistantWidget -> RhoWidgetCard(
            widgetKey = item.key,
            code = item.code,
            title = item.title,
            heightHintDp = item.heightHintDp,
            isStreaming = item.isStreaming,
            headerColor = callbacks.codeHeaderBg,
            bodyColor = callbacks.codeBg,
            onPreviewFullscreen = callbacks.onPreviewWidget,
            onOpenCodeFullscreen = callbacks.onOpenWidgetCode,
        )

        is ChatListItem.AssistantCode -> CodeBlockCard(
            language = item.language,
            code = item.code,
            isStreaming = item.isStreaming,
            headerColor = callbacks.codeHeaderBg,
            bodyColor = callbacks.codeBg,
            onPreviewHtml = callbacks.onPreviewHtml,
            onOpenHtmlCode = callbacks.onOpenHtmlCode,
            onOpenCodeViewer = callbacks.onOpenCodeViewer,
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
                if (!isStreaming) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Surface(
                            onClick = { callbacks.onRetryCurrentRound(item.messageId) },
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
                                    modifier = Modifier.size(15.dp),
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

        is ChatListItem.AssistantResumeHint -> if (!isStreaming) {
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
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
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
