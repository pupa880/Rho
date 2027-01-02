package app.rho.ui.screens.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import app.rho.core.model.BranchInfo
import app.rho.core.model.ChatMessage
import app.rho.core.model.Conversation
import app.rho.core.model.MessageRole
import app.rho.core.model.ProviderConfig
import app.rho.ui.components.prewarmMarkdownAstCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext

private const val PREWARM_VISIBLE_ITEM_WINDOW = 16
internal const val DEFAULT_VISIBLE_MESSAGE_WINDOW = 36
internal const val MESSAGE_WINDOW_PAGE_STEP = 36

internal fun sliceVisibleMessageWindow(
    path: List<ChatMessage>,
    maxVisibleCount: Int,
): Pair<List<ChatMessage>, Int> {
    if (maxVisibleCount <= 0 || path.size <= maxVisibleCount) {
        return path to 0
    }
    val hiddenCount = path.size - maxVisibleCount
    return path.subList(hiddenCount, path.size) to hiddenCount
}

internal class PreparedChat(
    val items: List<ChatListItem>,
    val hasMessages: Boolean,
    val hiddenOlderMessageCount: Int = 0,
) {
    val lastUserIndex = items.indexOfLast { it is ChatListItem.UserMessage }
    val lastTurnKeys = if (lastUserIndex < 0) emptySet() else
        items.subList(lastUserIndex, items.size).mapTo(mutableSetOf()) { it.key }
}

internal class ChatPreparation {
    var content by mutableStateOf<PreparedChat?>(null)
    var failed by mutableStateOf(false)
    var attempt by mutableStateOf(0)
        private set
    var visibleMessageLimit by mutableStateOf(DEFAULT_VISIBLE_MESSAGE_WINDOW)
        private set
    internal var prewarmedSignature: Pair<Conversation, String?>? = null
    internal var initialStreamingPrefix: StreamingPrefix? = null

    fun retry() {
        failed = false
        attempt++
    }

    fun loadMoreEarlier() {
        if (visibleMessageLimit < Int.MAX_VALUE - MESSAGE_WINDOW_PAGE_STEP) {
            visibleMessageLimit += MESSAGE_WINDOW_PAGE_STEP
        } else {
            visibleMessageLimit = Int.MAX_VALUE
        }
    }

    fun ensureAllLoaded() {
        if (visibleMessageLimit != Int.MAX_VALUE) {
            visibleMessageLimit = Int.MAX_VALUE
        }
    }
}

internal class ConsumedPrewarm(
    val prepared: PreparedChat,
    val conversation: Conversation,
    val streamId: String?,
    val streamingPrefix: StreamingPrefix?,
)

/**
 * Holds a single conversation prepared in parallel while the navigation drawer closes so
 * switching conversations commits a ready [PreparedChat] on frame 0 without tearing down
 * the list or blocking the drawer-close animation.
 */
internal class PrewarmedChatStore {
    private class Entry(
        val conversation: Conversation,
        val streamId: String?,
        val providers: List<ProviderConfig>,
        val usageConvertToCny: Boolean,
        val usageUsdToCnyRate: Double,
        val registryReady: Boolean,
        val registryUpdatedAt: Long,
        val prepared: PreparedChat,
        val streamingPrefix: StreamingPrefix?,
    )

    @Volatile
    private var entry: Entry? = null

    suspend fun prewarm(
        conversation: Conversation,
        streamId: String?,
        state: ChatUiState,
        actions: ChatActions,
    ) {
        val builder = ChatBuilder(state, actions)
        val prepared = builder.build(conversation, streamId, DEFAULT_VISIBLE_MESSAGE_WINDOW)
        entry = Entry(
            conversation = conversation,
            streamId = streamId,
            providers = state.providers,
            usageConvertToCny = state.usageConvertToCny,
            usageUsdToCnyRate = state.usageUsdToCnyRate,
            registryReady = state.registryReady,
            registryUpdatedAt = state.registryUpdatedAt,
            prepared = prepared,
            streamingPrefix = builder.currentPrefix(),
        )
    }

    fun consumeIfMatches(
        conversation: Conversation?,
        streamId: String?,
        state: ChatUiState,
    ): PreparedChat? = consumeForPreparation(conversation, streamId, state)?.prepared

    internal fun consumeForPreparation(
        conversation: Conversation?,
        streamId: String?,
        state: ChatUiState,
    ): ConsumedPrewarm? {
        if (conversation == null) return null
        val current = entry ?: return null
        if (current.providers != state.providers ||
            current.usageConvertToCny != state.usageConvertToCny ||
            current.usageUsdToCnyRate != state.usageUsdToCnyRate ||
            current.registryReady != state.registryReady ||
            current.registryUpdatedAt != state.registryUpdatedAt
        ) {
            return null
        }
        val exactMatch = (current.conversation === conversation || current.conversation == conversation) &&
            current.streamId == streamId
        val streamingDeltaMatch = !exactMatch &&
            current.conversation.id == conversation.id &&
            current.streamingPrefix?.matchingTail(conversation, streamId, DEFAULT_VISIBLE_MESSAGE_WINDOW) != null
        if (!exactMatch && !streamingDeltaMatch) {
            return null
        }
        entry = null
        return ConsumedPrewarm(
            prepared = current.prepared,
            conversation = current.conversation,
            streamId = current.streamId,
            streamingPrefix = current.streamingPrefix,
        )
    }

    fun clear() {
        entry = null
    }
}

// Conversation updates replace only the changed node. Reuse the fully rendered prefix
// while the same assistant is streaming, including the final update that adds its footer.
internal class StreamingPrefix(
    private val original: Conversation,
    private val tail: ChatMessage,
    val branches: Map<String, BranchInfo>,
    val items: List<ChatListItem>,
    val visibleLimit: Int = DEFAULT_VISIBLE_MESSAGE_WINDOW,
    val hiddenOlderMessageCount: Int = 0,
) {
    fun matchingTail(
        next: Conversation,
        streamId: String?,
        requestedLimit: Int = visibleLimit,
    ): ChatMessage? {
        if (requestedLimit != visibleLimit) return null
        if (next.id != original.id || (streamId != null && streamId != tail.id)) return null
        if (next.selectedChildByParent !== original.selectedChildByParent ||
            next.nodes.size != original.nodes.size) return null
        val updated = next.nodes[tail.id] ?: return null
        if (updated.parentId != tail.parentId || updated.role != MessageRole.ASSISTANT) return null
        for ((id, node) in original.nodes) {
            if (id != tail.id && node !== next.nodes[id]) return null
        }
        return updated
    }
}

private suspend fun prewarmFirstScreenProseAsts(prepared: PreparedChat) {
    val items = prepared.items
    if (items.isEmpty()) return
    val anchorIdx = if (prepared.lastUserIndex >= 0) prepared.lastUserIndex else 0
    val endIdx = minOf(items.size, anchorIdx + PREWARM_VISIBLE_ITEM_WINDOW)
    val startIdx = if (endIdx - anchorIdx < PREWARM_VISIBLE_ITEM_WINDOW) {
        (endIdx - PREWARM_VISIBLE_ITEM_WINDOW).coerceAtLeast(0)
    } else {
        anchorIdx
    }
    val chunks = ArrayList<String>(endIdx - startIdx)
    for (idx in startIdx until endIdx) {
        val prose = when (val item = items[idx]) {
            is ChatListItem.AssistantChunk -> item.chunk as? ChatContentChunk.Prose
            is ChatListItem.AgentImBubbleChunk -> item.chunk as? ChatContentChunk.Prose
            else -> null
        }
        if (prose != null && !prose.isStreaming) {
            chunks.add(prose.markdown)
        }
    }
    if (chunks.isEmpty()) return
    // Check cancellation between chunks so rapid conversation switching never wastes CPU.
    for (chunk in chunks) {
        currentCoroutineContext().ensureActive()
        prewarmMarkdownAstCache(listOf(chunk))
    }
}

private class ChatBuilder(
    private val state: ChatUiState,
    private val actions: ChatActions,
    initialPrefix: StreamingPrefix? = null,
) {
    private var prefix: StreamingPrefix? = initialPrefix

    fun currentPrefix(): StreamingPrefix? = prefix

    suspend fun build(
        conversation: Conversation,
        streamId: String?,
        visibleMessageLimit: Int = DEFAULT_VISIBLE_MESSAGE_WINDOW,
    ): PreparedChat {
        val cached = prefix
        val tail = cached?.matchingTail(conversation, streamId, visibleMessageLimit)
        if (cached != null && tail != null) {
            val suffix = items(listOf(tail), cached.branches, streamId, conversation.isRhoAgent)
            if (streamId == null) prefix = null
            return PreparedChat(
                items = cached.items + suffix,
                hasMessages = true,
                hiddenOlderMessageCount = cached.hiddenOlderMessageCount,
            )
        }
        val fullPath = conversation.activeMessages()
        val (visiblePath, hiddenCount) = sliceVisibleMessageWindow(fullPath, visibleMessageLimit)
        val branches = conversation.branchInfoMap(visiblePath)
        val builtItems = items(visiblePath, branches, streamId, conversation.isRhoAgent)
        val result = if (hiddenCount > 0) {
            ArrayList<ChatListItem>(builtItems.size + 1).apply {
                add(ChatListItem.LoadEarlierBanner(remainingCount = hiddenCount))
                addAll(builtItems)
            }
        } else {
            builtItems
        }
        val last = visiblePath.lastOrNull()
        prefix = if (last != null && last.id == streamId && last.role == MessageRole.ASSISTANT) {
            StreamingPrefix(
                original = conversation,
                tail = last,
                branches = branches,
                items = result.dropLastWhile { it.messageId == streamId },
                visibleLimit = visibleMessageLimit,
                hiddenOlderMessageCount = hiddenCount,
            )
        } else null
        val prepared = PreparedChat(
            items = result,
            hasMessages = fullPath.isNotEmpty(),
            hiddenOlderMessageCount = hiddenCount,
        )
        prewarmFirstScreenProseAsts(prepared)
        return prepared
    }

    private suspend fun items(
        path: List<ChatMessage>,
        branches: Map<String, BranchInfo>,
        streamId: String?,
        isRhoAgent: Boolean,
    ) =
        buildChatListItems(
            messages = path,
            providers = state.providers,
            branchInfoMap = branches,
            streamingMessageId = streamId,
            lastAssistantIndex = path.indexOfLast { it.role == MessageRole.ASSISTANT },
            options = ChatListBuildOptions(
                lookupCapabilities = actions.lookupCapabilities,
                resolveMessagePricing = actions.resolveMessagePricing,
                usageConvertToCny = state.usageConvertToCny,
                usageUsdToCnyRate = state.usageUsdToCnyRate,
                isRhoAgentImStyle = isRhoAgent,
            ),
        )
}

@Composable
internal fun rememberChatPreparation(
    state: ChatUiState,
    actions: ChatActions,
    prewarmedStore: PrewarmedChatStore? = null,
): ChatPreparation {
    val conversation = state.activeConversation
    val result = remember(conversation?.id) {
        val consumed = prewarmedStore?.consumeForPreparation(
            conversation = conversation,
            streamId = state.streamingMessageId,
            state = state,
        )
        ChatPreparation().apply {
            if (consumed != null && conversation != null) {
                content = consumed.prepared
                prewarmedSignature = consumed.conversation to consumed.streamId
                initialStreamingPrefix = consumed.streamingPrefix
            }
        }
    }
    if (conversation == null) return result
    val current by rememberUpdatedState(Triple(conversation, state.streamingMessageId, result.visibleMessageLimit))
    LaunchedEffect(
        result, result.attempt, state.providers, state.usageConvertToCny, state.usageUsdToCnyRate,
        state.registryReady, state.registryUpdatedAt, actions.lookupCapabilities, actions.resolveMessagePricing,
    ) {
        val builder = ChatBuilder(state, actions, initialPrefix = result.initialStreamingPrefix)
        result.initialStreamingPrefix = null
        var skippedPrewarmed = result.prewarmedSignature
        // Conflate tokens instead of cancelling every parse and starving a fast stream.
        snapshotFlow { current }.conflate().collect { (next, streamId, visibleLimit) ->
            val prewarmed = skippedPrewarmed
            if (prewarmed != null) {
                skippedPrewarmed = null
                result.prewarmedSignature = null
                if ((prewarmed.first === next || prewarmed.first == next) &&
                    prewarmed.second == streamId &&
                    visibleLimit == DEFAULT_VISIBLE_MESSAGE_WINDOW
                ) {
                    return@collect
                }
            }
            try {
                val prepared = withContext(Dispatchers.Default) {
                    builder.build(next, streamId, visibleLimit)
                }
                if (next.selectedChildByParent == current.first.selectedChildByParent) {
                    result.content = prepared
                    result.failed = false
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                result.failed = true
            }
        }
    }
    return result
}
