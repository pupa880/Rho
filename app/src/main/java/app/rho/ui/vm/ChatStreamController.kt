package app.rho.ui.vm

import app.rho.core.data.RhoRepository
import app.rho.core.model.Attachment
import app.rho.core.model.ChatMessage
import app.rho.core.model.ContentBlock
import app.rho.core.model.Conversation
import app.rho.core.model.MessageRole
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProviderConfig
import app.rho.core.model.StreamFinishReason
import app.rho.core.model.ToolCallStatus
import app.rho.core.protocol.agent.extractToolLoopResumeState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Coordinates per-conversation concurrent streaming LLM replies, multi-round built-in tool execution,
 * in-place round retries with preserved tool history, throttled persistence, and foreground keep-alive hooks.
 */
internal class ChatStreamController(
    private val repository: RhoRepository,
    private val scope: CoroutineScope,
    private val encodeAttachmentToDataUrl: (Attachment) -> String?,
    private val resolveAttachmentText: (Attachment) -> String? = { null },
    private val hasQueuedMessages: (conversationId: String) -> Boolean = { false },
    private val onStatusBanner: (String) -> Unit,
    private val onActiveStreamCountChanged: (Int) -> Unit = {},
    private val onStreamFinished: (conversationId: String, reason: StreamFinishReason) -> Unit = { _, _ -> },
) {
    /** Map of `conversationId -> actively streaming assistantMessageId`. */
    private val _streamingMessageIds = MutableStateFlow<Map<String, String>>(emptyMap())
    val streamingMessageIds: StateFlow<Map<String, String>> = _streamingMessageIds.asStateFlow()

    private class ActiveStreamHandle(
        val generation: Long,
        val messageId: String,
        val accumulator: StreamingMessageAccumulator,
    ) {
        lateinit var job: Job
    }

    private val streamGeneration = AtomicLong(0L)
    private val activeStreams = ConcurrentHashMap<String, ActiveStreamHandle>()

    fun isConversationStreaming(conversationId: String?): Boolean =
        conversationId != null && _streamingMessageIds.value.containsKey(conversationId)

    fun stopStreaming(conversationId: String?) {
        if (conversationId == null) return
        val handle = activeStreams.remove(conversationId)
        val streamingMsgId = handle?.messageId ?: _streamingMessageIds.value[conversationId]

        // Write finalized interrupted state BEFORE clearing _streamingMessageIds so UI
        // never observes an intermediate (non-finalized conv, streamId = null) frame.
        if (streamingMsgId != null) {
            val conv = repository.conversations.value.firstOrNull { it.id == conversationId }
            if (conv != null) {
                val now = System.currentTimeMillis()
                val updated = conv.updateMessage(streamingMsgId) { msg ->
                    val finalizedBlocks = handle?.accumulator
                        ?.snapshotBlocks(finalized = true, cancelled = true)
                        ?.takeIf { it.isNotEmpty() }
                        ?: finalizeBlocks(msg.blocks, cancelled = true)
                    val latestDurations = handle?.accumulator
                        ?.snapshotGroupDurations(now, pause = true)
                        ?.takeIf { it.isNotEmpty() }
                        ?: msg.activityGroupDurations
                    msg.copy(
                        blocks = finalizedBlocks,
                        activityGroupDurations = latestDurations,
                        isInterrupted = true,
                    )
                }
                repository.conversationStore.upsertConversation(updated)
            }
            removeStreamingEntry(conversationId, streamingMsgId)
        }
        handle?.job?.cancel()
    }

    fun stopAllStreams() {
        val convIds = activeStreams.keys.toList()
        for (id in convIds) {
            stopStreaming(id)
        }
    }

    fun launchStream(
        requestConv: Conversation,
        requestMessages: List<ChatMessage>,
        replyParentId: String?,
        provider: ProviderConfig,
        model: ModelConfig,
    ) {
        stopStreaming(requestConv.id)
        val assistantMsgId = UUID.randomUUID().toString()
        val startMs = System.currentTimeMillis()
        val placeholder = ChatMessage(
            id = assistantMsgId,
            parentId = replyParentId,
            role = MessageRole.ASSISTANT,
            blocks = emptyList(),
            providerId = provider.id,
            modelId = model.id,
            createdAt = startMs,
        )
        val latestConv = repository.conversations.value.firstOrNull { it.id == requestConv.id } ?: requestConv
        repository.conversationStore.upsertConversation(
            latestConv.appendMessage(placeholder).copy(updatedAt = requestConv.updatedAt)
        )
        startStreamJob(
            StreamJobParams(
                requestConv = requestConv,
                requestMessages = requestMessages,
                assistantMsgId = assistantMsgId,
                provider = provider,
                model = model,
            )
        )
    }

    /**
     * Retries only the failed/interrupted round in place on [targetMessage], keeping all previously
     * completed thinking and tool-call rounds intact and resending their full protocol outputs.
     */
    fun retryCurrentRound(
        requestConv: Conversation,
        requestMessages: List<ChatMessage>,
        targetMessage: ChatMessage,
        provider: ProviderConfig,
        model: ModelConfig,
    ) {
        stopStreaming(requestConv.id)
        val resumeState = extractToolLoopResumeState(targetMessage.blocks)
        val preservedGroupIds = collectActivityGroupIds(resumeState.preservedBlocks)
        val preservedGroupDurations = if (resumeState.hasCompletedToolRounds) {
            targetMessage.activityGroupDurations.filterKeys { it in preservedGroupIds }
        } else {
            emptyMap()
        }
        val trailingGroupId = trailingActivityGroupId(resumeState.preservedBlocks)
        val latestConv = repository.conversations.value.firstOrNull { it.id == requestConv.id } ?: requestConv
        repository.conversationStore.upsertConversation(
            latestConv.updateMessage(targetMessage.id) { msg ->
                msg.copy(
                    blocks = resumeState.preservedBlocks,
                    providerId = provider.id,
                    modelId = model.id,
                    responseId = null,
                    activityGroupDurations = preservedGroupDurations,
                    errorMessage = null,
                    isInterrupted = false,
                )
            }.copy(updatedAt = requestConv.updatedAt)
        )
        startStreamJob(
            StreamJobParams(
                requestConv = requestConv,
                requestMessages = requestMessages,
                assistantMsgId = targetMessage.id,
                provider = provider,
                model = model,
                initialState = StreamInitialState(
                    blocks = resumeState.preservedBlocks,
                    toolExchanges = resumeState.toolExchanges,
                    usage = if (resumeState.hasCompletedToolRounds) targetMessage.usage else null,
                    durationMs = if (resumeState.hasCompletedToolRounds) (targetMessage.durationMs ?: 0L) else 0L,
                    activityGroups = ActivityGroupResumeState(
                        groupDurations = preservedGroupDurations,
                        activeGroupId = trailingGroupId,
                        trailingActive = trailingGroupId != null,
                    ),
                    forceStateless = resumeState.hasCompletedToolRounds,
                ),
            )
        )
    }

    private fun startStreamJob(params: StreamJobParams) {
        val convId = params.requestConv.id
        val assistantMsgId = params.assistantMsgId
        val initial = params.initialState
        val startMs = System.currentTimeMillis()
        val accumulator = StreamingMessageAccumulator(
            initialBlocks = initial.blocks,
            initialGroupDurations = initial.activityGroups.groupDurations,
            initialActiveGroupId = initial.activityGroups.activeGroupId,
            initialTrailingActive = initial.activityGroups.trailingActive,
            startMs = startMs,
        )

        val handle = ActiveStreamHandle(
            generation = streamGeneration.incrementAndGet(),
            messageId = assistantMsgId,
            accumulator = accumulator,
        )
        activeStreams[convId] = handle
        putStreamingEntry(convId, assistantMsgId)

        val callbacks = StreamRunnerCallbacks(
            encodeAttachmentToDataUrl = encodeAttachmentToDataUrl,
            resolveAttachmentText = resolveAttachmentText,
            hasQueuedMessages = hasQueuedMessages,
            onStatusBanner = onStatusBanner,
        )

        val job = scope.launch(start = CoroutineStart.LAZY) {
            val runner = ChatStreamRoundRunner(
                repository = repository,
                streamScope = this,
                params = params,
                accumulator = accumulator,
                startMs = startMs,
                callbacks = callbacks,
                isActiveOwner = { activeStreams[convId] === handle },
            )
            var wasCancelled = false
            try {
                runner.run()
            } catch (ce: CancellationException) {
                wasCancelled = true
                throw ce
            } finally {
                val isOwner = activeStreams.remove(convId, handle)
                if (isOwner) {
                    // Flush finalized conversation BEFORE clearing streamingMessageId so UI
                    // receives the final blocks before footer/prefix transition triggers.
                    runner.flushFinal(cancelled = wasCancelled)
                    removeStreamingEntry(convId, assistantMsgId)
                    if (!wasCancelled) {
                        val finishReason = if (runner.errorMessage != null) {
                            StreamFinishReason.ERROR
                        } else {
                            StreamFinishReason.COMPLETED
                        }
                        onStreamFinished(convId, finishReason)
                    }
                }
            }
        }
        handle.job = job
        job.start()
    }

    private fun putStreamingEntry(conversationId: String, messageId: String) {
        var nextCount = 0
        _streamingMessageIds.update { current ->
            val next = LinkedHashMap(current)
            next[conversationId] = messageId
            nextCount = next.size
            next
        }
        onActiveStreamCountChanged(nextCount)
    }

    private fun removeStreamingEntry(conversationId: String, messageId: String) {
        var changed = false
        var nextCount = 0
        _streamingMessageIds.update { current ->
            if (current[conversationId] != messageId) {
                nextCount = current.size
                return@update current
            }
            changed = true
            val next = LinkedHashMap(current)
            next.remove(conversationId)
            nextCount = next.size
            next
        }
        if (changed) {
            onActiveStreamCountChanged(nextCount)
        }
    }

    private fun finalizeBlocks(blocks: List<ContentBlock>, cancelled: Boolean): List<ContentBlock> =
        blocks.map { blk ->
            when (blk) {
                is ContentBlock.ThinkingBlock -> if (blk.isStreaming) blk.copy(isStreaming = false) else blk
                is ContentBlock.ToolCallBlock -> if (blk.status == ToolCallStatus.RUNNING) {
                    if (cancelled) {
                        blk.copy(
                            status = ToolCallStatus.CANCELLED,
                            result = blk.result ?: "已停止",
                        )
                    } else {
                        blk.copy(status = ToolCallStatus.DONE)
                    }
                } else {
                    blk
                }
                is ContentBlock.TextBlock,
                is ContentBlock.QuoteBlock,
                -> blk
            }
        }

    private fun contentBlockId(block: ContentBlock): String = when (block) {
        is ContentBlock.ThinkingBlock -> block.id
        is ContentBlock.ToolCallBlock -> block.id
        is ContentBlock.TextBlock -> block.id
        is ContentBlock.QuoteBlock -> block.id
    }

    private fun collectActivityGroupIds(blocks: List<ContentBlock>): Set<String> {
        val ids = HashSet<String>()
        var inGroup = false
        for (block in blocks) {
            when (block) {
                is ContentBlock.TextBlock -> if (block.text.isNotBlank()) inGroup = false
                is ContentBlock.ThinkingBlock,
                is ContentBlock.ToolCallBlock,
                -> if (!inGroup) {
                    ids.add(contentBlockId(block))
                    inGroup = true
                }
                is ContentBlock.QuoteBlock -> Unit
            }
        }
        return ids
    }

    private fun trailingActivityGroupId(blocks: List<ContentBlock>): String? {
        var currentGroupId: String? = null
        for (block in blocks) {
            when (block) {
                is ContentBlock.TextBlock -> if (block.text.isNotBlank()) currentGroupId = null
                is ContentBlock.ThinkingBlock,
                is ContentBlock.ToolCallBlock,
                -> if (currentGroupId == null) {
                    currentGroupId = contentBlockId(block)
                }
                is ContentBlock.QuoteBlock -> Unit
            }
        }
        return currentGroupId
    }
}
