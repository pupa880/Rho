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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext

internal class PreparedChat(
    val items: List<ChatListItem>,
    val hasMessages: Boolean,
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

    fun retry() {
        failed = false
        attempt++
    }
}

// Conversation updates replace only the changed node. Reuse the fully rendered prefix
// while the same assistant is streaming, including the final update that adds its footer.
internal class StreamingPrefix(
    private val original: Conversation,
    private val tail: ChatMessage,
    val branches: Map<String, BranchInfo>,
    val items: List<ChatListItem>,
) {
    fun matchingTail(next: Conversation, streamId: String?): ChatMessage? {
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

private class ChatBuilder(private val state: ChatUiState, private val actions: ChatActions) {
    private var prefix: StreamingPrefix? = null

    suspend fun build(conversation: Conversation, streamId: String?): PreparedChat {
        val cached = prefix
        val tail = cached?.matchingTail(conversation, streamId)
        if (cached != null && tail != null) {
            val suffix = items(listOf(tail), cached.branches, streamId)
            if (streamId == null) prefix = null
            return PreparedChat(cached.items + suffix, true)
        }
        val path = conversation.activeMessages()
        val branches = conversation.branchInfoMap(path)
        val result = items(path, branches, streamId)
        val last = path.lastOrNull()
        prefix = if (last != null && last.id == streamId && last.role == MessageRole.ASSISTANT) {
            StreamingPrefix(conversation, last, branches, result.dropLastWhile { it.messageId == streamId })
        } else null
        return PreparedChat(result, path.isNotEmpty())
    }

    private suspend fun items(path: List<ChatMessage>, branches: Map<String, BranchInfo>, streamId: String?) =
        buildChatListItems(
            messages = path,
            providers = state.providers,
            branchInfoMap = branches,
            streamingMessageId = streamId,
            lastAssistantIndex = path.indexOfLast { it.role == MessageRole.ASSISTANT },
            lookupCapabilities = actions.lookupCapabilities,
            resolveMessagePricing = actions.resolveMessagePricing,
            usageConvertToCny = state.usageConvertToCny,
            usageUsdToCnyRate = state.usageUsdToCnyRate,
        )
}

@Composable
internal fun rememberChatPreparation(state: ChatUiState, actions: ChatActions): ChatPreparation {
    val conversation = state.activeConversation
    val result = remember(conversation?.id) { ChatPreparation() }
    if (conversation == null) return result
    val current by rememberUpdatedState(conversation to state.streamingMessageId)
    LaunchedEffect(
        result, result.attempt, state.providers, state.usageConvertToCny, state.usageUsdToCnyRate,
        state.registryReady, state.registryUpdatedAt, actions.lookupCapabilities, actions.resolveMessagePricing,
    ) {
        val builder = ChatBuilder(state, actions)
        // Conflate tokens instead of cancelling every parse and starving a fast stream.
        snapshotFlow { current }.conflate().collect { (next, streamId) ->
            try {
                val prepared = withContext(Dispatchers.Default) { builder.build(next, streamId) }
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
