package app.rho.ui.vm

import android.content.Context
import app.rho.core.data.RhoRepository
import app.rho.core.model.Attachment
import app.rho.core.model.ChatMessage
import app.rho.core.model.ContentBlock
import app.rho.core.model.Conversation
import app.rho.core.model.MessageRole
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProviderConfig
import app.rho.core.model.StreamFinishReason
import app.rho.platform.AndroidAttachmentHelper
import app.rho.platform.ReplyNotificationHelper
import app.rho.platform.RhoStreamService
import app.rho.ui.screens.chat.ComposerRestoreRequest
import app.rho.ui.screens.chat.DrawerConversationItem
import app.rho.ui.screens.chat.QueuedChatMessage
import app.rho.ui.screens.chat.mergeQueuedMessages
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class ChatStreamingBridge(
    private val appContext: Context,
    private val repository: RhoRepository,
    private val scope: CoroutineScope,
    attachmentHelper: AndroidAttachmentHelper,
    private val session: ChatSessionController,
    private val onStatusBanner: (String) -> Unit,
    private val tryAutoCompactAgentBeforeSend: (
        baseConv: Conversation,
        provider: ProviderConfig,
        model: ModelConfig,
        onCompacted: (Conversation) -> Unit,
    ) -> Boolean,
) {
    /** In-memory queued follow-up messages keyed by conversation ID while that conversation is streaming. */
    private val _queuedMessagesByConv = MutableStateFlow<Map<String, List<QueuedChatMessage>>>(emptyMap())
    val activeQueuedMessages: StateFlow<List<QueuedChatMessage>> = combine(
        _queuedMessagesByConv,
        session.activeConversationId,
    ) { map, convId ->
        if (convId == null) emptyList() else map[convId].orEmpty()
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** Pending composer restore payloads (from queue removal, manual stop, or stream error) keyed by conversation ID. */
    private val _pendingComposerRestores = MutableStateFlow<Map<String, ComposerRestoreRequest>>(emptyMap())
    val activeComposerRestore: StateFlow<ComposerRestoreRequest?> = combine(
        _pendingComposerRestores,
        session.activeConversationId,
    ) { map, convId ->
        if (convId == null) null else map[convId]
    }.stateIn(scope, SharingStarted.Eagerly, null)

    /** Guards against duplicate sends while draft attachments are promoted on Dispatchers.IO. */
    private val pendingAttachmentSendConvIds = mutableSetOf<String>()
    private var pendingNewConversationAttachmentSend = false

    private val streamController = ChatStreamController(
        repository = repository,
        scope = scope,
        encodeAttachmentToDataUrl = attachmentHelper::encodeImageToDataUrl,
        resolveAttachmentText = attachmentHelper::resolveTextContent,
        hasQueuedMessages = { convId -> !_queuedMessagesByConv.value[convId].isNullOrEmpty() },
        onStatusBanner = onStatusBanner,
        onActiveStreamCountChanged = { count ->
            RhoStreamService.syncActiveStreams(appContext, count)
        },
        onStreamFinished = ::handleStreamFinished,
    )

    val streamingMessageIds: StateFlow<Map<String, String>> = streamController.streamingMessageIds
    val streamingMessageId: StateFlow<String?> = combine(
        streamController.streamingMessageIds,
        session.activeConversationId,
    ) { map, convId ->
        if (convId == null) null else map[convId]
    }.distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, null)

    /**
     * Lightweight, distinct-filtered drawer summary stream so background conversation streaming
     * tokens never trigger foreground ChatScreen recompositions unless titles, order, or streaming
     * badges actually change.
     */
    val drawerConversations: StateFlow<List<DrawerConversationItem>> = combine(
        repository.conversations,
        streamController.streamingMessageIds,
    ) { list, streaming ->
        list.filterNot { it.isRhoAgent }.map { conv ->
            DrawerConversationItem(
                id = conv.id,
                title = conv.title,
                isStreaming = streaming.containsKey(conv.id),
                updatedAt = conv.updatedAt,
            )
        }
    }.distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    fun streamingMessageIdFor(conversationId: String): String? =
        streamController.streamingMessageIds.value[conversationId]

    fun isConversationStreaming(conversationId: String?): Boolean =
        streamController.isConversationStreaming(conversationId)

    fun onConversationDeleted(conversationId: String) {
        streamController.stopStreaming(conversationId)
        _queuedMessagesByConv.update { it - conversationId }
        _pendingComposerRestores.update { it - conversationId }
    }

    fun stopAllAndClearQueues() {
        streamController.stopAllStreams()
        _queuedMessagesByConv.value = emptyMap()
        _pendingComposerRestores.value = emptyMap()
    }

    fun onCleared() {
        streamController.stopAllStreams()
        RhoStreamService.syncActiveStreams(appContext, 0)
    }

    fun sendMessage(blocks: List<ContentBlock>, attachments: List<Attachment>) {
        if (blocks.isEmpty() && attachments.isEmpty()) return
        ReplyNotificationHelper.onRequestNotificationPermission?.invoke()

        val existing = session.activeConversation.value
        if (existing != null && streamController.isConversationStreaming(existing.id)) {
            val queuedItem = QueuedChatMessage(blocks = blocks, attachments = attachments)
            _queuedMessagesByConv.update { current ->
                val list = current[existing.id].orEmpty() + queuedItem
                current + (existing.id to list)
            }
            // Guard against a narrow race where the stream finished right before enqueuing.
            if (!streamController.isConversationStreaming(existing.id)) {
                handleStreamFinished(existing.id, StreamFinishReason.COMPLETED)
            }
            return
        }

        val pair = session.selectedProviderAndModel()
        if (pair == null) {
            onStatusBanner("请先配置提供商和模型")
            return
        }
        val (provider, model) = pair

        val baseConv = (existing ?: Conversation(
            reasoningEffort = session.draftReasoningEffort.value,
            enabledTools = session.draftEnabledTools.value,
            enabledConnectors = session.draftEnabledConnectors.value,
        )).copy(
            selectedProviderId = provider.id,
            selectedModelId = model.id,
        )
        val launchedAutoCompact = tryAutoCompactAgentBeforeSend(baseConv, provider, model) { refreshed ->
            sendPreparedMessage(refreshed, blocks, attachments, provider, model, isNewConversation = false)
        }
        if (launchedAutoCompact) return
        sendPreparedMessage(baseConv, blocks, attachments, provider, model, isNewConversation = existing == null)
    }

    fun removeQueuedMessage(queuedId: String) {
        val convId = session.activeConversationId.value ?: return
        var removed: QueuedChatMessage? = null
        _queuedMessagesByConv.update { current ->
            val list = current[convId].orEmpty()
            val idx = list.indexOfFirst { it.id == queuedId }
            if (idx < 0) return@update current
            removed = list[idx]
            val next = list.toMutableList().apply { removeAt(idx) }
            if (next.isEmpty()) current - convId else current + (convId to next)
        }
        val target = removed ?: return
        requestComposerRestore(
            conversationId = convId,
            blocks = target.blocks,
            attachments = target.attachments,
            focusInput = true,
        )
    }

    fun sendQueuedMessagesNow() {
        val convId = session.activeConversationId.value ?: return
        val queued = popQueuedMessages(convId)
        if (queued.isEmpty()) return
        val (mergedBlocks, mergedAttachments) = mergeQueuedMessages(queued)
        if (mergedBlocks.isEmpty() && mergedAttachments.isEmpty()) return
        streamController.stopStreaming(convId)
        sendMessageForConversation(convId, mergedBlocks, mergedAttachments)
    }

    fun acknowledgeComposerRestore(conversationId: String, requestId: String) {
        _pendingComposerRestores.update { current ->
            if (current[conversationId]?.id == requestId) current - conversationId else current
        }
    }

    private fun handleStreamFinished(conversationId: String, reason: StreamFinishReason) {
        val queued = popQueuedMessages(conversationId)
        if (queued.isNotEmpty()) {
            val (mergedBlocks, mergedAttachments) = mergeQueuedMessages(queued)
            if (mergedBlocks.isNotEmpty() || mergedAttachments.isNotEmpty()) {
                when (reason) {
                    StreamFinishReason.COMPLETED -> {
                        sendMessageForConversation(conversationId, mergedBlocks, mergedAttachments)
                        return
                    }
                    StreamFinishReason.ERROR -> {
                        requestComposerRestore(
                            conversationId = conversationId,
                            blocks = mergedBlocks,
                            attachments = mergedAttachments,
                            focusInput = false,
                        )
                    }
                }
            }
        }
        val conversation = repository.conversations.value.firstOrNull { it.id == conversationId }
        ReplyNotificationHelper.notifyIfBackground(
            context = appContext,
            conversationId = conversationId,
            conversation = conversation,
            reason = reason,
        )
    }

    private fun sendMessageForConversation(
        conversationId: String,
        blocks: List<ContentBlock>,
        attachments: List<Attachment>,
    ) {
        val conv = repository.conversations.value.firstOrNull { it.id == conversationId } ?: return
        val pair = session.resolveProviderAndModelFor(conv)
        if (pair == null) {
            if (session.activeConversationId.value == conversationId) {
                onStatusBanner("请先配置提供商和模型")
            }
            requestComposerRestore(conversationId, blocks, attachments, focusInput = false)
            return
        }
        val (provider, model) = pair
        val preparedConv = conv.copy(
            selectedProviderId = provider.id,
            selectedModelId = model.id,
        )
        sendPreparedMessage(preparedConv, blocks, attachments, provider, model, isNewConversation = false)
    }

    private fun sendPreparedMessage(
        baseConv: Conversation,
        blocks: List<ContentBlock>,
        attachments: List<Attachment>,
        provider: ProviderConfig,
        model: ModelConfig,
        isNewConversation: Boolean,
    ) {
        val hasDraftFiles = attachments.any { it.uri.contains("/_draft/") }
        if (hasDraftFiles) {
            if (isNewConversation) {
                if (pendingNewConversationAttachmentSend) return
                pendingNewConversationAttachmentSend = true
            } else {
                if (!pendingAttachmentSendConvIds.add(baseConv.id)) return
            }
            scope.launch {
                try {
                    val promoted = withContext(Dispatchers.IO) {
                        repository.conversationStore.promoteDraftAttachments(baseConv.id, attachments)
                    }
                    val latestConv = if (isNewConversation) {
                        baseConv
                    } else {
                        // Do not resurrect a conversation that was deleted while promoting draft files.
                        repository.conversations.value.firstOrNull { it.id == baseConv.id }?.copy(
                            selectedProviderId = provider.id,
                            selectedModelId = model.id,
                        ) ?: return@launch
                    }
                    dispatchNewUserMessage(latestConv, blocks, promoted, provider, model, isNewConversation)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    onStatusBanner("附件处理失败：${e.message ?: "请重试"}")
                } finally {
                    if (isNewConversation) {
                        pendingNewConversationAttachmentSend = false
                    } else {
                        pendingAttachmentSendConvIds.remove(baseConv.id)
                    }
                }
            }
        } else {
            dispatchNewUserMessage(baseConv, blocks, attachments, provider, model, isNewConversation)
        }
    }

    private fun popQueuedMessages(conversationId: String): List<QueuedChatMessage> {
        var popped: List<QueuedChatMessage> = emptyList()
        _queuedMessagesByConv.update { current ->
            val list = current[conversationId]
            if (list.isNullOrEmpty()) return@update current
            popped = list
            current - conversationId
        }
        return popped
    }

    private fun restoreAllQueuedToComposer(conversationId: String, focusInput: Boolean) {
        val queued = popQueuedMessages(conversationId)
        if (queued.isEmpty()) return
        val (mergedBlocks, mergedAttachments) = mergeQueuedMessages(queued)
        if (mergedBlocks.isEmpty() && mergedAttachments.isEmpty()) return
        requestComposerRestore(conversationId, mergedBlocks, mergedAttachments, focusInput)
    }

    private fun requestComposerRestore(
        conversationId: String,
        blocks: List<ContentBlock>,
        attachments: List<Attachment>,
        focusInput: Boolean,
    ) {
        _pendingComposerRestores.update { current ->
            val existing = current[conversationId]
            val merged = if (existing == null) {
                ComposerRestoreRequest(
                    conversationId = conversationId,
                    blocks = blocks,
                    attachments = attachments,
                    focusInput = focusInput,
                )
            } else {
                val (combinedBlocks, combinedAttachments) = mergeQueuedMessages(
                    listOf(
                        QueuedChatMessage(blocks = existing.blocks, attachments = existing.attachments),
                        QueuedChatMessage(blocks = blocks, attachments = attachments),
                    )
                )
                ComposerRestoreRequest(
                    conversationId = conversationId,
                    blocks = combinedBlocks,
                    attachments = combinedAttachments,
                    focusInput = existing.focusInput || focusInput,
                )
            }
            current + (conversationId to merged)
        }
    }

    private fun dispatchNewUserMessage(
        baseConv: Conversation,
        blocks: List<ContentBlock>,
        attachments: List<Attachment>,
        provider: ProviderConfig,
        model: ModelConfig,
        isNewConversation: Boolean = false,
    ) {
        val parentId = baseConv.activeMessages().lastOrNull()?.id
        val userMsg = ChatMessage(
            parentId = parentId,
            role = MessageRole.USER,
            blocks = blocks,
            attachments = attachments,
        )
        val updatedConv = baseConv
            .appendMessage(userMsg)
            .copy(updatedAt = System.currentTimeMillis())
        session.onNewUserMessageDispatched(
            conversationId = updatedConv.id,
            userMessageId = userMsg.id,
            isNewConversation = isNewConversation,
        )
        // Update in-memory state first so UI and launchStream see the user message;
        // launchStream persists user message + assistant placeholder together in one disk write.
        repository.conversationStore.upsertConversation(updatedConv, persist = false)
        streamController.launchStream(
            requestConv = updatedConv,
            requestMessages = updatedConv.pathTo(userMsg.id),
            replyParentId = userMsg.id,
            provider = provider,
            model = model,
        )
    }

    fun editAndResendMessage(
        messageId: String,
        blocks: List<ContentBlock>,
        attachments: List<Attachment>,
    ) {
        if (blocks.isEmpty() && attachments.isEmpty()) return
        val conv = session.activeConversation.value ?: return
        if (conv.isRhoAgent) return
        val target = conv.nodes[messageId] ?: return

        val pair = session.selectedProviderAndModel()
        if (pair == null) {
            onStatusBanner("请先配置提供商和模型")
            return
        }
        val (provider, model) = pair

        val convId = conv.id
        streamController.stopStreaming(convId)
        restoreAllQueuedToComposer(convId, focusInput = false)
        // Re-read the conversation AFTER stopStreaming so we keep the interrupted assistant's finalized state.
        val postStopConv = repository.conversations.value.firstOrNull { it.id == convId } ?: return
        val hasDraftFiles = attachments.any { it.uri.contains("/_draft/") }
        if (hasDraftFiles) {
            if (!pendingAttachmentSendConvIds.add(convId)) return
            scope.launch {
                try {
                    val promoted = withContext(Dispatchers.IO) {
                        repository.conversationStore.promoteDraftAttachments(convId, attachments)
                    }
                    val latestConv = repository.conversations.value.firstOrNull { it.id == convId } ?: return@launch
                    dispatchEditedUserMessage(latestConv, target.parentId, blocks, promoted, provider, model)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    onStatusBanner("附件处理失败：${e.message ?: "请重试"}")
                } finally {
                    pendingAttachmentSendConvIds.remove(convId)
                }
            }
        } else {
            dispatchEditedUserMessage(postStopConv, target.parentId, blocks, attachments, provider, model)
        }
    }

    private fun dispatchEditedUserMessage(
        conv: Conversation,
        parentId: String?,
        blocks: List<ContentBlock>,
        attachments: List<Attachment>,
        provider: ProviderConfig,
        model: ModelConfig,
    ) {
        val updatedUserMsg = ChatMessage(
            parentId = parentId,
            role = MessageRole.USER,
            blocks = blocks,
            attachments = attachments,
        )
        val updatedConv = conv
            .appendMessage(updatedUserMsg)
            .copy(
                selectedProviderId = provider.id,
                selectedModelId = model.id,
                updatedAt = System.currentTimeMillis(),
            )
        session.clearScrollStateForConversation(updatedConv.id)
        // Update in-memory state; launchStream persists both the edited user node and assistant placeholder together.
        repository.conversationStore.upsertConversation(updatedConv, persist = false)
        session.setScrollToUserMessageId(updatedUserMsg.id)
        streamController.launchStream(
            requestConv = updatedConv,
            requestMessages = updatedConv.pathTo(updatedUserMsg.id),
            replyParentId = updatedUserMsg.id,
            provider = provider,
            model = model,
        )
    }

    fun retryFromUserMessage(userMessageId: String) {
        val conv = session.activeConversation.value ?: return
        if (conv.isRhoAgent) return
        val userMsg = conv.nodes[userMessageId] ?: return
        if (userMsg.role != MessageRole.USER) return
        editAndResendMessage(
            messageId = userMsg.id,
            blocks = userMsg.blocks,
            attachments = userMsg.attachments,
        )
    }

    fun regenerateAssistantMessage(assistantMessageId: String) {
        val conv = session.activeConversation.value ?: return
        if (conv.isRhoAgent) return
        val target = conv.nodes[assistantMessageId] ?: return
        launchReplyFromParent(conv, replyParentId = target.parentId)
    }

    private fun launchReplyFromParent(
        conv: Conversation,
        replyParentId: String?,
        scrollToUserMsgId: String? = null,
    ) {
        val pair = session.selectedProviderAndModel()
        if (pair == null) {
            onStatusBanner("请先配置提供商和模型")
            return
        }
        val (provider, model) = pair

        streamController.stopStreaming(conv.id)
        restoreAllQueuedToComposer(conv.id, focusInput = false)
        val requestMessages = conv.pathTo(replyParentId)
        val preparedConv = conv.copy(
            selectedProviderId = provider.id,
            selectedModelId = model.id,
            updatedAt = System.currentTimeMillis(),
        )
        session.clearScrollStateForConversation(preparedConv.id, scrollToUserMsgId)
        streamController.launchStream(
            requestConv = preparedConv,
            requestMessages = requestMessages,
            replyParentId = replyParentId,
            provider = provider,
            model = model,
        )
    }

    fun retryCurrentRound(assistantMessageId: String) {
        val conv = session.activeConversation.value ?: return
        val target = conv.nodes[assistantMessageId] ?: return
        val replyParentId = target.parentId

        val pair = session.selectedProviderAndModel()
        if (pair == null) {
            onStatusBanner("请先配置提供商和模型")
            return
        }
        val (provider, model) = pair

        val requestMessages = conv.pathTo(replyParentId)
        val preparedConv = conv.copy(
            selectedProviderId = provider.id,
            selectedModelId = model.id,
            updatedAt = System.currentTimeMillis(),
        )
        session.clearScrollStateForConversation(preparedConv.id)
        streamController.retryCurrentRound(
            requestConv = preparedConv,
            requestMessages = requestMessages,
            targetMessage = target,
            provider = provider,
            model = model,
        )
    }

    fun switchBranch(targetMessageId: String) {
        val conv = session.activeConversation.value ?: return
        if (streamController.isConversationStreaming(conv.id)) return
        if (!conv.nodes.containsKey(targetMessageId)) return
        session.clearScrollStateForConversation(conv.id)
        repository.conversationStore.upsertConversation(conv.switchBranch(targetMessageId))
    }

    fun stopStreaming() {
        val convId = session.activeConversationId.value ?: return
        streamController.stopStreaming(convId)
        restoreAllQueuedToComposer(convId, focusInput = false)
    }
}
