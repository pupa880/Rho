package app.rho.ui.screens.chat

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import app.rho.ui.components.RhoDangerMenuItem
import app.rho.ui.components.RhoMenuIcon
import app.rho.ui.icons.RhoIcons
import app.rho.ui.theme.RhoIconSize
import app.rho.ui.theme.RhoRadius
import app.rho.ui.theme.RhoThemeTokens
import androidx.compose.material3.Badge
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import app.rho.core.model.Conversation
import app.rho.ui.RhoMark
import app.rho.ui.motion.RhoHorizontalBadgeReveal
import app.rho.ui.motion.RhoIconCrossfade
import app.rho.ui.motion.RhoMotion
import app.rho.ui.motion.RhoReveal
import app.rho.ui.motion.RhoToolbarActionReveal
import app.rho.ui.motion.rhoListItemModifier
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

@Immutable
data class DrawerConversationItem(
    val id: String,
    val title: String,
    val isStreaming: Boolean,
    val updatedAt: Long = 0L,
)

@Immutable
internal data class ChatDrawerActions(
    val onNewConversation: () -> Unit,
    val onOpenRhoAgent: () -> Unit = {},
    val onOpenRhoAgentHub: () -> Unit = {},
    val onOpenConversation: (String) -> Unit,
    val onRenameRequest: (DrawerConversationItem) -> Unit,
    val onDeleteConversation: (String) -> Unit,
    val onOpenUsageStats: () -> Unit,
    val onOpenSettings: () -> Unit,
)

internal enum class ConversationTimeBucket(val label: String) {
    TODAY("今天"),
    YESTERDAY("昨天"),
    LAST_7_DAYS("7 天内"),
    LAST_30_DAYS("30 天内"),
    OLDER("更早"),
}

internal sealed interface ChatDrawerListEntry {
    val key: String
    val contentType: String

    data class Header(val bucket: ConversationTimeBucket) : ChatDrawerListEntry {
        override val key: String = "header_${bucket.name}"
        override val contentType: String = "header"
    }

    data class Item(val conv: DrawerConversationItem) : ChatDrawerListEntry {
        override val key: String = conv.id
        override val contentType: String = "conversation"
    }
}

internal fun bucketForConversation(
    updatedAtMs: Long,
    today: LocalDate,
    zoneId: ZoneId,
): ConversationTimeBucket {
    val itemDate = Instant.ofEpochMilli(updatedAtMs).atZone(zoneId).toLocalDate()
    val daysAgo = ChronoUnit.DAYS.between(itemDate, today)
    return when {
        daysAgo <= 0L -> ConversationTimeBucket.TODAY
        daysAgo == 1L -> ConversationTimeBucket.YESTERDAY
        daysAgo < 7L -> ConversationTimeBucket.LAST_7_DAYS
        daysAgo < 30L -> ConversationTimeBucket.LAST_30_DAYS
        else -> ConversationTimeBucket.OLDER
    }
}

internal fun buildDrawerEntries(
    conversations: List<DrawerConversationItem>,
    searchQuery: String,
    today: LocalDate = LocalDate.now(),
    zoneId: ZoneId = ZoneId.systemDefault(),
): List<ChatDrawerListEntry> {
    val trimmed = searchQuery.trim()
    if (trimmed.isNotEmpty()) {
        return conversations
            .filter { it.title.contains(trimmed, ignoreCase = true) }
            .map { ChatDrawerListEntry.Item(it) }
    }
    val result = ArrayList<ChatDrawerListEntry>(conversations.size + 5)
    var lastBucket: ConversationTimeBucket? = null
    for (conv in conversations) {
        val bucket = bucketForConversation(conv.updatedAt, today, zoneId)
        if (bucket != lastBucket) {
            result.add(ChatDrawerListEntry.Header(bucket))
            lastBucket = bucket
        }
        result.add(ChatDrawerListEntry.Item(conv))
    }
    return result
}

internal fun resolveScrollTargetIndex(
    entries: List<ChatDrawerListEntry>,
    activeConversationId: String?,
): Int {
    if (activeConversationId == null || entries.isEmpty()) return 0
    val itemIdx = entries.indexOfFirst { it is ChatDrawerListEntry.Item && it.conv.id == activeConversationId }
    if (itemIdx <= 0) return 0
    val precededByHeader = entries[itemIdx - 1] is ChatDrawerListEntry.Header
    return if (precededByHeader) {
        if (itemIdx - 1 == 0) 0 else itemIdx - 1
    } else {
        itemIdx
    }
}

internal fun findMatchRanges(text: String, query: String): List<IntRange> {
    val trimmed = query.trim()
    if (trimmed.isEmpty() || text.isEmpty()) return emptyList()
    val ranges = ArrayList<IntRange>()
    var startIndex = 0
    while (startIndex < text.length) {
        val found = text.indexOf(trimmed, startIndex = startIndex, ignoreCase = true)
        if (found < 0) break
        ranges.add(found until (found + trimmed.length))
        startIndex = found + trimmed.length
    }
    return ranges
}

internal fun buildHighlightedTitle(
    title: String,
    query: String,
    highlightBg: Color,
    highlightFg: Color,
): AnnotatedString {
    val ranges = findMatchRanges(title, query)
    if (ranges.isEmpty()) return AnnotatedString(title)
    return buildAnnotatedString {
        append(title)
        val style = SpanStyle(
            color = highlightFg,
            background = highlightBg,
            fontWeight = FontWeight.SemiBold,
        )
        for (range in ranges) {
            addStyle(style, range.first, range.last + 1)
        }
    }
}

@Composable
internal fun ChatDrawerSheetContent(
    conversations: List<DrawerConversationItem>,
    pinnedAgentState: PinnedAgentDrawerState = PinnedAgentDrawerState(),
    activeConversationId: String?,
    hasAvailableUpdate: Boolean = false,
    isDrawerOpenState: State<Boolean>,
    actions: ChatDrawerActions,
) {
    val isDrawerOpen by isDrawerOpenState
    var searchQuery by remember { mutableStateOf("") }
    var keepSearchOnNextOpen by remember { mutableStateOf(false) }
    var today by remember { mutableStateOf(LocalDate.now()) }
    // Prevent ModalNavigationDrawer from auto-focusing the search field and popping the IME on open.
    var allowSearchFocus by remember { mutableStateOf(false) }
    var pendingSearchFocus by remember { mutableStateOf(false) }
    val searchFocusRequester = remember { FocusRequester() }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    val entries = remember(conversations, searchQuery, today) {
        buildDrawerEntries(conversations, searchQuery, today)
    }

    LaunchedEffect(isDrawerOpen) {
        if (isDrawerOpen) {
            val currentDay = LocalDate.now()
            val effectiveEntries = if (currentDay != today) {
                today = currentDay
                buildDrawerEntries(conversations, "", currentDay)
            } else {
                entries
            }
            if (searchQuery.isBlank()) {
                val targetIdx = resolveScrollTargetIndex(effectiveEntries, activeConversationId)
                val alreadyVisible = listState.firstVisibleItemIndex == targetIdx ||
                    listState.layoutInfo.visibleItemsInfo.any { it.index == targetIdx }
                if (!alreadyVisible) {
                    listState.scrollToItem(targetIdx)
                }
            }
        } else {
            allowSearchFocus = false
            pendingSearchFocus = false
            if (keepSearchOnNextOpen) {
                keepSearchOnNextOpen = false
            } else if (searchQuery.isNotEmpty()) {
                searchQuery = ""
            }
        }
    }

    // Keep the closed drawer pre-positioned at the active conversation so opening never jumps.
    LaunchedEffect(activeConversationId, isDrawerOpen, entries.size) {
        if (!isDrawerOpen && searchQuery.isBlank()) {
            val targetIdx = resolveScrollTargetIndex(entries, activeConversationId)
            if (listState.firstVisibleItemIndex != targetIdx) {
                listState.scrollToItem(targetIdx)
            }
        }
    }

    LaunchedEffect(pendingSearchFocus) {
        if (!pendingSearchFocus) return@LaunchedEffect
        withFrameNanos { }
        try {
            searchFocusRequester.requestFocus()
        } catch (_: Throwable) {
        }
        pendingSearchFocus = false
    }

    val resetSearchAndExit = {
        searchQuery = ""
        keepSearchOnNextOpen = false
    }

    ModalDrawerSheet(
        drawerContainerColor = MaterialTheme.colorScheme.surface,
        modifier = Modifier.widthIn(max = 310.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxHeight()
                .padding(horizontal = 12.dp, vertical = 12.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RhoMark(size = 24.dp)
                Text("Rho", style = MaterialTheme.typography.titleMedium)
            }

            Spacer(modifier = Modifier.height(4.dp))
            DrawerSearchField(
                query = searchQuery,
                allowFocus = allowSearchFocus,
                focusRequester = searchFocusRequester,
                onQueryChange = { searchQuery = it },
                onRequestFocus = {
                    allowSearchFocus = true
                    pendingSearchFocus = true
                },
                onClear = {
                    searchQuery = ""
                    keepSearchOnNextOpen = false
                    scope.launch {
                        val targetIdx = resolveScrollTargetIndex(
                            buildDrawerEntries(conversations, "", today),
                            activeConversationId,
                        )
                        listState.scrollToItem(targetIdx)
                    }
                },
            )
            Spacer(modifier = Modifier.height(10.dp))
            FilledTonalButton(
                onClick = {
                    resetSearchAndExit()
                    actions.onNewConversation()
                },
                shape = RoundedCornerShape(RhoRadius.xl),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
            ) {
                Icon(
                    imageVector = RhoIcons.NewChat,
                    contentDescription = null,
                    modifier = Modifier.size(RhoIconSize.md),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("新建会话")
            }
            Spacer(modifier = Modifier.height(10.dp))

            val showPinnedAgent = searchQuery.isBlank() ||
                Conversation.RHO_AGENT_TITLE.contains(searchQuery.trim(), ignoreCase = true)
            RhoReveal(
                visible = showPinnedAgent,
                enterDurationMs = 180,
                exitDurationMs = 160,
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    PinnedRhoAgentDrawerCard(
                        state = pinnedAgentState,
                        isActive = activeConversationId == Conversation.RHO_AGENT_ID,
                        onClick = {
                            resetSearchAndExit()
                            actions.onOpenRhoAgent()
                        },
                        onOpenHub = {
                            resetSearchAndExit()
                            actions.onOpenRhoAgentHub()
                        },
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                }
            }

            val highlightBg = MaterialTheme.colorScheme.primaryContainer
            val highlightFg = MaterialTheme.colorScheme.onPrimaryContainer

            Crossfade(
                targetState = entries.isEmpty() && searchQuery.isNotBlank(),
                animationSpec = tween(durationMillis = RhoMotion.SHORT_MS, easing = RhoMotion.StandardEasing),
                label = "drawer_search_results",
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) { showEmptySearch ->
                if (showEmptySearch) {
                    Box(
                        modifier = Modifier.fillMaxHeight().fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "未找到匹配的会话",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxHeight().fillMaxWidth(),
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
                                    val isActive = conv.id == activeConversationId
                                    DrawerConversationRow(
                                        conv = conv,
                                        isActive = isActive,
                                        searchQuery = searchQuery,
                                        highlightBg = highlightBg,
                                        highlightFg = highlightFg,
                                        onClick = {
                                            keepSearchOnNextOpen = searchQuery.isNotBlank()
                                            actions.onOpenConversation(conv.id)
                                        },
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

            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
            Surface(
                onClick = {
                    resetSearchAndExit()
                    actions.onOpenUsageStats()
                },
                shape = RoundedCornerShape(RhoRadius.md),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(
                        RhoIcons.UsageStats,
                        contentDescription = null,
                        tint = RhoThemeTokens.colors.mutedContent,
                        modifier = Modifier.size(RhoIconSize.lg),
                    )
                    Text("用量与费用", style = MaterialTheme.typography.bodyLarge)
                }
            }
            Surface(
                onClick = {
                    resetSearchAndExit()
                    actions.onOpenSettings()
                },
                shape = RoundedCornerShape(RhoRadius.md),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(
                        RhoIcons.Settings,
                        contentDescription = null,
                        tint = RhoThemeTokens.colors.mutedContent,
                        modifier = Modifier.size(RhoIconSize.lg),
                    )
                    Text("设置", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    RhoHorizontalBadgeReveal(
                        visible = hasAvailableUpdate,
                        label = "drawer_settings_update_badge",
                    ) {
                        Badge()
                    }
                }
            }
        }
    }
}

@Composable
private fun PinnedRhoAgentDrawerCard(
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
private fun DrawerSearchField(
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
private fun DrawerConversationRow(
    conv: DrawerConversationItem,
    isActive: Boolean,
    searchQuery: String,
    highlightBg: Color,
    highlightFg: Color,
    onClick: () -> Unit,
    onRenameRequest: () -> Unit,
    onDeleteConversation: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val titleText = remember(conv.title, searchQuery, highlightBg, highlightFg) {
        buildHighlightedTitle(conv.title, searchQuery, highlightBg, highlightFg)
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
