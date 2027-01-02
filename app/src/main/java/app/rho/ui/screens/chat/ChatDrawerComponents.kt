package app.rho.ui.screens.chat

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.rho.core.model.Conversation
import app.rho.ui.components.RhoDangerMenuItem
import app.rho.ui.components.RhoMenuIcon
import app.rho.ui.icons.RhoIcons
import app.rho.ui.motion.RhoHorizontalBadgeReveal
import app.rho.ui.motion.RhoIconCrossfade
import app.rho.ui.motion.RhoMotion
import app.rho.ui.motion.RhoToolbarActionReveal
import app.rho.ui.motion.rhoListItemModifier
import app.rho.ui.theme.RhoIconSize
import app.rho.ui.theme.RhoRadius
import app.rho.ui.theme.RhoThemeTokens

@Immutable
internal data class DrawerTitleHighlight(
    val query: String,
    val background: Color,
    val foreground: Color,
)

@Composable
internal fun DrawerConversationList(
    entries: List<ChatDrawerListEntry>,
    listState: LazyListState,
    activeConversationId: String?,
    searchQuery: String,
    onSelectConversation: (String) -> Unit,
    actions: ChatDrawerActions,
    modifier: Modifier = Modifier,
) {
    val highlight = DrawerTitleHighlight(
        query = searchQuery,
        background = MaterialTheme.colorScheme.primaryContainer,
        foreground = MaterialTheme.colorScheme.onPrimaryContainer,
    )

    Crossfade(
        targetState = entries.isEmpty() && searchQuery.isNotBlank(),
        animationSpec = tween(durationMillis = RhoMotion.SHORT_MS, easing = RhoMotion.StandardEasing),
        label = "drawer_search_results",
        modifier = modifier.fillMaxWidth(),
    ) { showEmptySearch ->
        if (showEmptySearch) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "未找到匹配的会话",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            return@Crossfade
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxHeight()
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            itemsIndexed(
                items = entries,
                key = { _, entry -> entry.key },
                contentType = { _, entry -> entry.contentType },
            ) { index, entry ->
                when (entry) {
                    is ChatDrawerListEntry.Header -> {
                        Text(
                            text = entry.bucket.label,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = rhoListItemModifier(
                                Modifier.padding(
                                    start = 12.dp,
                                    end = 12.dp,
                                    top = if (index == 0) 2.dp else 10.dp,
                                    bottom = 4.dp,
                                ),
                            ),
                        )
                    }

                    is ChatDrawerListEntry.Item -> {
                        val conv = entry.conv
                        DrawerConversationRow(
                            conv = conv,
                            isActive = conv.id == activeConversationId,
                            highlight = highlight,
                            onClick = { onSelectConversation(conv.id) },
                            onRenameRequest = { actions.onRenameRequest(conv) },
                            onDeleteConversation = { actions.onDeleteConversation(conv.id) },
                            modifier = rhoListItemModifier(),
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun PinnedRhoAgentDrawerCard(
    state: PinnedAgentDrawerState,
    isActive: Boolean,
    onClick: () -> Unit,
    onOpenHub: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(RhoRadius.lg),
        color = if (isActive) {
            RhoThemeTokens.colors.selectedContainer
        } else {
            RhoThemeTokens.colors.cardContainer
        },
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            RhoIconCrossfade(
                targetState = state.isStreaming,
                label = "pinned_agent_status_icon",
            ) { streaming ->
                if (streaming) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(RhoIconSize.md),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                } else {
                    Icon(
                        imageVector = RhoIcons.Agent,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(RhoIconSize.md),
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = Conversation.RHO_AGENT_TITLE,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    RhoHorizontalBadgeReveal(
                        value = state.unreadProactiveCount.takeIf { it > 0 }?.coerceAtMost(99)?.toString(),
                        label = "pinned_agent_unread",
                    ) { countText ->
                        Box(
                            modifier = Modifier
                                .background(MaterialTheme.colorScheme.primary, CircleShape)
                                .padding(horizontal = 5.dp, vertical = 1.dp),
                        ) {
                            Text(
                                text = countText,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                        }
                    }
                }
                val subtitle = when {
                    state.isStreaming -> "正在回复…"
                    state.activeTaskCount > 0 -> "个人助理 · ${state.activeTaskCount} 个任务运行中"
                    else -> "个人助理 · 长期记忆与定时提醒"
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(
                onClick = onOpenHub,
                modifier = Modifier.size(32.dp),
            ) {
                Icon(
                    imageVector = RhoIcons.Tune,
                    contentDescription = "管理 rho agent",
                    modifier = Modifier.size(RhoIconSize.sm),
                    tint = RhoThemeTokens.colors.mutedContent,
                )
            }
        }
    }
}

@Composable
internal fun DrawerSearchField(
    query: String,
    allowFocus: Boolean,
    focusRequester: FocusRequester,
    onQueryChange: (String) -> Unit,
    onRequestFocus: () -> Unit,
    onClear: () -> Unit,
) {
    Box(modifier = Modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            placeholder = { Text("搜索会话…") },
            leadingIcon = {
                Icon(
                    RhoIcons.Search,
                    contentDescription = null,
                    modifier = Modifier.size(RhoIconSize.md),
                )
            },
            trailingIcon = {
                RhoToolbarActionReveal(visible = query.isNotEmpty()) {
                    IconButton(
                        onClick = onClear,
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(
                            RhoIcons.Close,
                            contentDescription = "清除搜索",
                            modifier = Modifier.size(RhoIconSize.md),
                        )
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(RhoRadius.xl),
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(focusRequester)
                .focusProperties { canFocus = allowFocus },
        )
        if (!allowFocus) {
            val tapInteraction = remember { MutableInteractionSource() }
            // Leave the trailing clear button clickable even before the search field gains focus.
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .padding(end = if (query.isNotEmpty()) 48.dp else 0.dp)
                    .clickable(
                        interactionSource = tapInteraction,
                        indication = null,
                        onClick = onRequestFocus,
                    ),
            )
        }
    }
}

@Composable
internal fun DrawerConversationRow(
    conv: DrawerConversationItem,
    isActive: Boolean,
    highlight: DrawerTitleHighlight,
    onClick: () -> Unit,
    onRenameRequest: () -> Unit,
    onDeleteConversation: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val titleText = remember(conv.title, highlight) {
        buildHighlightedTitle(conv.title, highlight.query, highlight.background, highlight.foreground)
    }
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(RhoRadius.md),
        color = if (isActive) RhoThemeTokens.colors.selectedContainer else MaterialTheme.colorScheme.surface,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 2.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            RhoHorizontalBadgeReveal(
                visible = conv.isStreaming,
                label = "drawer_conv_streaming",
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(13.dp),
                    strokeWidth = 1.8.dp,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Text(
                text = titleText,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Box {
                IconButton(
                    onClick = { menuOpen = true },
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(
                        RhoIcons.MoreVert,
                        contentDescription = "更多操作",
                        modifier = Modifier.size(RhoIconSize.sm),
                    )
                }
                DropdownMenu(
                    expanded = menuOpen,
                    onDismissRequest = { menuOpen = false },
                ) {
                    DropdownMenuItem(
                        text = { Text("重命名") },
                        leadingIcon = { RhoMenuIcon(RhoIcons.Edit) },
                        onClick = {
                            menuOpen = false
                            onRenameRequest()
                        },
                    )
                    RhoDangerMenuItem(
                        text = "删除",
                        onClick = {
                            menuOpen = false
                            onDeleteConversation()
                        },
                    )
                }
            }
        }
    }
}

@Composable
internal fun DrawerFooterLinkRow(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(RhoRadius.md),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = RhoThemeTokens.colors.mutedContent,
                modifier = Modifier.size(RhoIconSize.lg),
            )
            Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        }
    }
}
