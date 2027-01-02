package app.rho.ui.screens.chat

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.rho.core.model.Conversation
import app.rho.ui.RhoMark
import app.rho.ui.icons.RhoIcons
import app.rho.ui.motion.RhoReveal
import app.rho.ui.theme.RhoIconSize
import app.rho.ui.theme.RhoRadius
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

            DrawerConversationList(
                entries = entries,
                listState = listState,
                activeConversationId = activeConversationId,
                searchQuery = searchQuery,
                onSelectConversation = { convId ->
                    keepSearchOnNextOpen = searchQuery.isNotBlank()
                    actions.onOpenConversation(convId)
                },
                actions = actions,
                modifier = Modifier.weight(1f),
            )

            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
            DrawerFooterLinkRow(
                icon = RhoIcons.UsageStats,
                label = "用量与费用",
                onClick = {
                    resetSearchAndExit()
                    actions.onOpenUsageStats()
                },
            )
            DrawerFooterLinkRow(
                icon = RhoIcons.Settings,
                label = "设置",
                onClick = {
                    resetSearchAndExit()
                    actions.onOpenSettings()
                },
            )
        }
    }
}
