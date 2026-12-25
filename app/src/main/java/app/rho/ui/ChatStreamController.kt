package app.rho.ui

import app.rho.core.data.RhoRepository
import app.rho.core.data.StreamReplyOptions
import app.rho.core.model.Attachment
import app.rho.core.model.BuiltInToolDefinitions
import app.rho.core.model.ChatMessage
import app.rho.core.model.ContentBlock
import app.rho.core.model.Conversation
import app.rho.core.model.MessageRole
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProviderConfig
import app.rho.core.model.TokenUsage
import app.rho.core.model.ToolCallStatus
import app.rho.core.protocol.LlmStreamEvent
import app.rho.core.protocol.ToolCallExecutionResult
import app.rho.core.protocol.ToolCallInvocation
import app.rho.core.protocol.ToolLoopExchange
import app.rho.core.protocol.VirtualCliToolDefinition
import app.rho.core.protocol.extractToolLoopResumeState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

private const val STREAM_UI_THROTTLE_MS = 50L
private const val STREAM_PERSIST_THROTTLE_MS = 500L

internal enum class StreamFinishReason {
    COMPLETED,
    ERROR,
}

/**
 * Coordinates per-conversation concurrent streaming LLM replies, multi-round built-in tool execution,
 * in-place round retries with preserved tool history, throttled persistence, and foreground keep-alive hooks.
 */
internal class ChatStreamController(
    private val repository: RhoRepository,
    private val scope: CoroutineScope,
    private val encodeAttachmentToDataUrl: (Attachment) -> String?,
    private val resolveAttachmentText: (Attachment) -> String? = { null },
    private val onStatusBanner: (String) -> Unit,
    private val onActiveStreamCountChanged: (Int) -> Unit = {},
    private val onStreamFinished: (conversationId: String, reason: StreamFinishReason) -> Unit = { _, _ -> },
) {
    /** Map of `conversationId -> actively streaming assistantMessageId`. */
    private val _streamingMessageIds = MutableStateFlow<Map<String, String>>(emptyMap())
    val streamingMessageIds: StateFlow<Map<String, String>> = _streamingMessageIds.asStateFlow()

    private val activeJobs = ConcurrentHashMap<String, Job>()

    fun isConversationStreaming(conversationId: String?): Boolean =
        conversationId != null && _streamingMessageIds.value.containsKey(conversationId)

    fun stopStreaming(conversationId: String?) {
        if (conversationId == null) return
        val jobToCancel = activeJobs.remove(conversationId)
        val streamingMsgId = _streamingMessageIds.value[conversationId]
        if (streamingMsgId != null) {
            removeStreamingEntry(conversationId, streamingMsgId)
        }
        jobToCancel?.cancel()

        if (streamingMsgId != null) {
            val conv = repository.conversations.value.firstOrNull { it.id == conversationId } ?: return
            val updated = conv.updateMessage(streamingMsgId) { msg ->
                msg.copy(
                    blocks = finalizeBlocks(msg.blocks, cancelled = true),
                    isInterrupted = true,
                )
            }
            repository.upsertConversation(updated)
        }
    }

    fun stopAllStreams() {
        val convIds = activeJobs.keys.toList()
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
        repository.upsertConversation(
            latestConv.appendMessage(placeholder).copy(updatedAt = startMs)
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
        val primaryGroupId = firstActivityGroupId(resumeState.preservedBlocks)
        val preservedGroupDurations = if (resumeState.hasCompletedToolRounds && primaryGroupId != null) {
            val preservedGroupIds = collectActivityGroupIds(resumeState.preservedBlocks)
            val totalPreservedMs = targetMessage.activityGroupDurations
                .filterKeys { it in preservedGroupIds }
                .values
                .sum()
            if (totalPreservedMs > 0L) mapOf(primaryGroupId to totalPreservedMs) else emptyMap()
        } else {
            emptyMap()
        }
        val now = System.currentTimeMillis()
        val latestConv = repository.conversations.value.firstOrNull { it.id == requestConv.id } ?: requestConv
        repository.upsertConversation(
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
            }.copy(updatedAt = now)
        )
        startStreamJob(
            StreamJobParams(
                requestConv = requestConv,
                requestMessages = requestMessages,
                assistantMsgId = targetMessage.id,
                provider = provider,
                model = model,
                initialBlocks = resumeState.preservedBlocks,
                initialToolExchanges = resumeState.toolExchanges,
                initialUsage = if (resumeState.hasCompletedToolRounds) targetMessage.usage else null,
                initialDurationMs = if (resumeState.hasCompletedToolRounds) (targetMessage.durationMs ?: 0L) else 0L,
                initialGroupDurations = preservedGroupDurations,
                initialPrimaryGroupId = primaryGroupId,
                initialTrailingActive = primaryGroupId != null && hasTrailingActivity(resumeState.preservedBlocks),
                forceInitialStateless = resumeState.hasCompletedToolRounds,
            )
        )
    }

    private data class StreamJobParams(
        val requestConv: Conversation,
        val requestMessages: List<ChatMessage>,
        val assistantMsgId: String,
        val provider: ProviderConfig,
        val model: ModelConfig,
        val initialBlocks: List<ContentBlock> = emptyList(),
        val initialToolExchanges: List<ToolLoopExchange> = emptyList(),
        val initialUsage: TokenUsage? = null,
        val initialDurationMs: Long = 0L,
        val initialGroupDurations: Map<String, Long> = emptyMap(),
        val initialPrimaryGroupId: String? = null,
        val initialTrailingActive: Boolean = false,
        val forceInitialStateless: Boolean = false,
    )

    private fun startStreamJob(params: StreamJobParams) {
        val requestConv = params.requestConv
        val requestMessages = params.requestMessages
        val assistantMsgId = params.assistantMsgId
        val provider = params.provider
        val model = params.model
        val initialBlocks = params.initialBlocks
        val initialToolExchanges = params.initialToolExchanges
        val initialUsage = params.initialUsage
        val initialDurationMs = params.initialDurationMs
        val forceInitialStateless = params.forceInitialStateless
        val convId = requestConv.id
        val startMs = System.currentTimeMillis()
        var currentThinkingStartMs: Long? = null
        val toolStartMsMap = mutableMapOf<String, Long>()
        val groupDurations = LinkedHashMap(params.initialGroupDurations)
        var primaryGroupId: String? = params.initialPrimaryGroupId
        var activeGroupBaseMs: Long = primaryGroupId?.let { groupDurations[it] ?: 0L } ?: 0L
        var activeGroupStartMs: Long? = if (params.initialTrailingActive && primaryGroupId != null) startMs else null

        fun ensureActiveGroup(blockId: String, now: Long) {
            val id = primaryGroupId ?: blockId.also { primaryGroupId = it }
            if (activeGroupStartMs == null) {
                activeGroupBaseMs = groupDurations[id] ?: 0L
                activeGroupStartMs = now
            }
        }

        fun updateActiveGroupDuration(now: Long) {
            val id = primaryGroupId ?: return
            val started = activeGroupStartMs ?: return
            groupDurations[id] = activeGroupBaseMs + (now - started).coerceAtLeast(0L)
        }

        fun pauseActiveGroup(now: Long) {
            updateActiveGroupDuration(now)
            activeGroupBaseMs = primaryGroupId?.let { groupDurations[it] ?: 0L } ?: 0L
            activeGroupStartMs = null
        }

        putStreamingEntry(convId, assistantMsgId)

        val job = scope.launch {
            val streamScope = this
            var currentBlocks = initialBlocks
            var responseId: String? = null
            var usage = initialUsage
            var errorMsg: String? = null
            var lastUiFlushAtMs = 0L
            var lastPersistAtMs = 0L
            var pendingUiFlushJob: Job? = null
            var wasCancelled = false

            val activeWeb = repository.activeWebProvider()
            val modelSupportsTools = repository.effectiveSupportsTools(provider, model)
            val enabledTools = if (modelSupportsTools) requestConv.enabledTools else emptySet()
            val enabledConnectors = if (modelSupportsTools) requestConv.enabledConnectors else emptySet()
            val availableTools = if (modelSupportsTools) {
                buildList {
                    addAll(
                        BuiltInToolDefinitions.forEnabledTools(
                            enabledTools = enabledTools,
                            activeProvider = activeWeb,
                            quickJsConfig = repository.settings.value.quickJsConfig,
                            curlConfig = repository.settings.value.curlConfig,
                            enabledConnectors = enabledConnectors,
                            supportsVision = model.capabilities.supportsVision,
                        )
                    )
                    if (enabledConnectors.isNotEmpty()) {
                        add(VirtualCliToolDefinition.RUN_COMMAND)
                    }
                }
            } else {
                emptyList()
            }
            val effectiveSystemPrompt = repository.composeEffectiveSystemPrompt(
                conversationSystemPrompt = requestConv.systemPrompt,
                enabledTools = enabledTools,
                enabledConnectors = enabledConnectors,
                includeToolsPrompts = modelSupportsTools,
            )
            val toolExchanges = if (initialToolExchanges.isNotEmpty() &&
                initialBlocks.any { it is ContentBlock.ToolCallBlock && it.images.isNotEmpty() }
            ) {
                withContext(Dispatchers.IO) {
                    extractToolLoopResumeState(
                        blocks = initialBlocks,
                        imageResolver = repository::loadToolImageAttachment,
                    ).toolExchanges
                }
            } else {
                initialToolExchanges
            }.toMutableList()
            var roundPrevResponseId: String? = null
            var forceStatelessRound = forceInitialStateless

            fun flushMessage(done: Boolean = false, cancelled: Boolean = false) {
                pendingUiFlushJob?.cancel()
                pendingUiFlushJob = null
                val conv = repository.conversations.value.firstOrNull { it.id == convId } ?: return
                val now = System.currentTimeMillis()
                lastUiFlushAtMs = now
                val finalizedBlocks = if (done) {
                    finalizeBlocks(currentBlocks, cancelled = cancelled)
                } else {
                    currentBlocks
                }
                if (done) pauseActiveGroup(now) else updateActiveGroupDuration(now)
                val snapshotGroupDurations = if (groupDurations.isEmpty()) emptyMap() else LinkedHashMap(groupDurations)
                val updatedConv = conv.updateMessage(assistantMsgId) { msg ->
                    msg.copy(
                        blocks = finalizedBlocks,
                        responseId = responseId,
                        usage = usage,
                        durationMs = initialDurationMs + (now - startMs),
                        activityGroupDurations = snapshotGroupDurations,
                        errorMessage = errorMsg,
                        isInterrupted = if (done) cancelled else msg.isInterrupted,
                    )
                }.copy(updatedAt = now)
                // Throttle JSON disk writes to at most every 500ms (plus always on completion).
                val shouldPersist = done || (now - lastPersistAtMs >= STREAM_PERSIST_THROTTLE_MS)
                if (shouldPersist) lastPersistAtMs = now
                repository.upsertConversation(updatedConv, persist = shouldPersist)
            }

            fun flushMessageThrottled() {
                val elapsed = System.currentTimeMillis() - lastUiFlushAtMs
                if (elapsed >= STREAM_UI_THROTTLE_MS) {
                    flushMessage(done = false)
                } else if (pendingUiFlushJob == null) {
                    val waitMs = (STREAM_UI_THROTTLE_MS - elapsed).coerceAtLeast(1L)
                    pendingUiFlushJob = streamScope.launch {
                        delay(waitMs)
                        pendingUiFlushJob = null
                        flushMessage(done = false)
                    }
                }
            }

            try {
                val allowedToolNames = availableTools.map { it.name }.toSet()

                while (true) {
                    val roundText = StringBuilder()
                    val roundReasoning = StringBuilder()
                    val roundToolOrder = mutableListOf<String>()
                    val roundToolNames = mutableMapOf<String, String>()
                    val roundToolArgs = mutableMapOf<String, StringBuilder>()
                    var roundResponseId: String? = null
                    var roundUsage: TokenUsage? = null
                    var roundError: String? = null

                    repository.streamReply(
                        conversation = requestConv,
                        provider = provider,
                        model = model,
                        messages = requestMessages,
                        options = StreamReplyOptions(
                            attachmentDataUrlResolver = encodeAttachmentToDataUrl,
                            attachmentTextResolver = resolveAttachmentText,
                            toolImageResolver = repository::loadToolImageAttachment,
                            tools = availableTools,
                            toolExchanges = toolExchanges.toList(),
                            systemPromptOverride = effectiveSystemPrompt,
                            previousResponseIdOverride = roundPrevResponseId,
                            forceStateless = forceStatelessRound,
                        ),
                    ).collect { event ->
                        val now = System.currentTimeMillis()
                        when (event) {
                            is LlmStreamEvent.ResponseStarted -> {
                                roundResponseId = event.responseId
                                responseId = event.responseId
                            }

                            is LlmStreamEvent.FallbackToStateless -> {
                                onStatusBanner("有状态会话不可用，已自动回退无状态重发")
                            }

                            is LlmStreamEvent.ReasoningDelta -> {
                                roundReasoning.append(event.text)
                                val list = currentBlocks.toMutableList()
                                val last = list.lastOrNull()
                                if (last is ContentBlock.ThinkingBlock && last.isStreaming) {
                                    val elapsed = currentThinkingStartMs?.let { now - it } ?: last.durationMs
                                    list[list.lastIndex] = last.copy(text = last.text + event.text, durationMs = elapsed)
                                } else {
                                    currentThinkingStartMs = now
                                    val newBlock = ContentBlock.ThinkingBlock(text = event.text, isStreaming = true)
                                    ensureActiveGroup(newBlock.id, now)
                                    list.add(newBlock)
                                }
                                currentBlocks = list
                                flushMessageThrottled()
                            }

                            is LlmStreamEvent.ToolCallDelta -> {
                                if (event.id !in roundToolOrder) roundToolOrder.add(event.id)
                                if (event.name != null) roundToolNames[event.id] = event.name
                                if (event.argumentsDelta.isNotEmpty()) {
                                    roundToolArgs.getOrPut(event.id) { StringBuilder() }.append(event.argumentsDelta)
                                }
                                val isClientTool = (roundToolNames[event.id] ?: event.name) in allowedToolNames
                                val displayStatus = if (isClientTool) ToolCallStatus.RUNNING else event.status

                                val list = currentBlocks.toMutableList()
                                val lastIdx = list.lastIndex
                                if (lastIdx >= 0 && list[lastIdx] is ContentBlock.ThinkingBlock) {
                                    val tb = list[lastIdx] as ContentBlock.ThinkingBlock
                                    if (tb.isStreaming) {
                                        list[lastIdx] = tb.copy(
                                            isStreaming = false,
                                            durationMs = currentThinkingStartMs?.let { now - it } ?: tb.durationMs,
                                        )
                                        currentThinkingStartMs = null
                                    }
                                }
                                val existingIdx = list.indexOfFirst { it is ContentBlock.ToolCallBlock && it.id == event.id }
                                if (existingIdx >= 0) {
                                    val existing = list[existingIdx] as ContentBlock.ToolCallBlock
                                    val startedAt = toolStartMsMap.getOrPut(event.id) { now }
                                    list[existingIdx] = existing.copy(
                                        name = event.name ?: existing.name,
                                        arguments = existing.arguments + event.argumentsDelta,
                                        status = displayStatus,
                                        durationMs = now - startedAt,
                                    )
                                } else {
                                    toolStartMsMap[event.id] = now
                                    ensureActiveGroup(event.id, now)
                                    list.add(
                                        ContentBlock.ToolCallBlock(
                                            id = event.id,
                                            name = event.name ?: "tool",
                                            arguments = event.argumentsDelta,
                                            status = displayStatus,
                                        )
                                    )
                                }
                                currentBlocks = list
                                flushMessage()
                            }

                            is LlmStreamEvent.TextDelta -> {
                                roundText.append(event.text)
                                val list = currentBlocks.toMutableList()
                                val lastIdx = list.lastIndex
                                if (lastIdx >= 0 && list[lastIdx] is ContentBlock.ThinkingBlock) {
                                    val tb = list[lastIdx] as ContentBlock.ThinkingBlock
                                    if (tb.isStreaming) {
                                        list[lastIdx] = tb.copy(
                                            isStreaming = false,
                                            durationMs = currentThinkingStartMs?.let { now - it } ?: tb.durationMs,
                                        )
                                        currentThinkingStartMs = null
                                    }
                                }
                                for (idx in list.indices) {
                                    val blk = list[idx]
                                    if (blk is ContentBlock.ToolCallBlock &&
                                        blk.status == ToolCallStatus.RUNNING &&
                                        blk.name !in allowedToolNames
                                    ) {
                                        val started = toolStartMsMap[blk.id] ?: now
                                        list[idx] = blk.copy(status = ToolCallStatus.DONE, durationMs = now - started)
                                    }
                                }
                                val tail = list.lastOrNull()
                                if (tail is ContentBlock.TextBlock) {
                                    list[list.lastIndex] = tail.copy(text = tail.text + event.text)
                                } else {
                                    pauseActiveGroup(now)
                                    list.add(ContentBlock.TextBlock(text = event.text))
                                }
                                currentBlocks = list
                                flushMessageThrottled()
                            }

                            is LlmStreamEvent.UsageReported -> {
                                roundUsage = event.usage
                            }

                            is LlmStreamEvent.Completed -> {
                                if (event.responseId != null) {
                                    roundResponseId = event.responseId
                                    responseId = event.responseId
                                }
                            }

                            is LlmStreamEvent.Error -> {
                                roundError = event.message
                                errorMsg = event.message
                            }
                        }
                    }

                    roundUsage?.let {
                        usage = mergeUsage(usage, it)
                        if (!repository.modelRegistry.cacheReady.value) {
                            withContext(Dispatchers.IO) { repository.modelRegistry.ensureCacheLoaded() }
                        }
                        repository.recordLlmUsage(
                            conversationId = convId,
                            conversationTitle = requestConv.title,
                            provider = provider,
                            model = model,
                            usage = it,
                        )
                    }

                    val closedNow = System.currentTimeMillis()
                    if (currentBlocks.lastOrNull() is ContentBlock.ThinkingBlock) {
                        val list = currentBlocks.toMutableList()
                        val tb = list.last() as ContentBlock.ThinkingBlock
                        if (tb.isStreaming) {
                            list[list.lastIndex] = tb.copy(
                                isStreaming = false,
                                durationMs = currentThinkingStartMs?.let { closedNow - it } ?: tb.durationMs,
                            )
                            currentThinkingStartMs = null
                            currentBlocks = list
                        }
                    }

                    val executableCalls = roundToolOrder.mapNotNull { callId ->
                        val name = roundToolNames[callId] ?: return@mapNotNull null
                        if (name !in allowedToolNames) return@mapNotNull null
                        ToolCallInvocation(
                            id = callId,
                            name = name,
                            arguments = roundToolArgs[callId]?.toString().orEmpty(),
                        )
                    }

                    if (roundError != null || executableCalls.isEmpty()) {
                        flushMessage(done = true, cancelled = false)
                        break
                    }

                    flushMessage(done = false)
                    val blocksMutex = Mutex()
                    val execResults = coroutineScope {
                        executableCalls.map { call ->
                            async {
                                val callStart = toolStartMsMap.getOrPut(call.id) { System.currentTimeMillis() }
                                var lastProgressFlushAtMs = 0L
                                val executed = repository.executeBuiltInTool(
                                    invocation = call,
                                    enabledTools = enabledTools,
                                    enabledConnectors = enabledConnectors,
                                    conversationId = convId,
                                    conversationTitle = requestConv.title,
                                    onProgress = { progressText ->
                                        val now = System.currentTimeMillis()
                                        if (now - lastProgressFlushAtMs >= 200L) {
                                            lastProgressFlushAtMs = now
                                            streamScope.launch {
                                                blocksMutex.withLock {
                                                    val list = currentBlocks.toMutableList()
                                                    val idx = list.indexOfFirst { it is ContentBlock.ToolCallBlock && it.id == call.id }
                                                    if (idx >= 0) {
                                                        val blk = list[idx] as ContentBlock.ToolCallBlock
                                                        if (blk.status == ToolCallStatus.RUNNING) {
                                                            list[idx] = blk.copy(
                                                                result = progressText,
                                                                durationMs = (now - callStart).coerceAtLeast(1L),
                                                            )
                                                            currentBlocks = list
                                                            flushMessageThrottled()
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    },
                                )
                                val callEnd = System.currentTimeMillis()
                                blocksMutex.withLock {
                                    val list = currentBlocks.toMutableList()
                                    val idx = list.indexOfFirst { it is ContentBlock.ToolCallBlock && it.id == call.id }
                                    if (idx >= 0) {
                                        val blk = list[idx] as ContentBlock.ToolCallBlock
                                        list[idx] = blk.copy(
                                            result = executed.displayResult,
                                            protocolOutput = executed.protocolResult.output,
                                            images = executed.persistedImages,
                                            durationMs = (callEnd - callStart).coerceAtLeast(1L),
                                            status = if (executed.isError) ToolCallStatus.ERROR else ToolCallStatus.DONE,
                                        )
                                        currentBlocks = list
                                        flushMessage(done = false)
                                    }
                                }
                                executed.protocolResult
                            }
                        }.awaitAll()
                    }

                    toolExchanges.add(
                        ToolLoopExchange(
                            assistantText = roundText.toString(),
                            reasoningContent = roundReasoning.toString().takeIf { it.isNotEmpty() },
                            calls = executableCalls,
                            results = execResults,
                        )
                    )
                    roundPrevResponseId = roundResponseId
                    forceStatelessRound = roundResponseId == null && forceStatelessRound
                }
            } catch (ce: CancellationException) {
                wasCancelled = true
                throw ce
            } finally {
                removeStreamingEntry(convId, assistantMsgId)
                val wasActiveJob = activeJobs.remove(convId, coroutineContext[Job])
                flushMessage(done = true, cancelled = wasCancelled)
                if (wasActiveJob && !wasCancelled) {
                    val finishReason = if (errorMsg != null) StreamFinishReason.ERROR else StreamFinishReason.COMPLETED
                    onStreamFinished(convId, finishReason)
                }
            }
        }
        activeJobs[convId] = job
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
            if (block is ContentBlock.TextBlock) {
                inGroup = false
            } else if (!inGroup) {
                ids.add(contentBlockId(block))
                inGroup = true
            }
        }
        return ids
    }

    private fun firstActivityGroupId(blocks: List<ContentBlock>): String? =
        blocks.firstNotNullOfOrNull { block ->
            when (block) {
                is ContentBlock.ThinkingBlock -> block.id
                is ContentBlock.ToolCallBlock -> block.id
                is ContentBlock.TextBlock,
                is ContentBlock.QuoteBlock,
                -> null
            }
        }

    private fun hasTrailingActivity(blocks: List<ContentBlock>): Boolean {
        val last = blocks.lastOrNull() ?: return false
        return last is ContentBlock.ThinkingBlock || last is ContentBlock.ToolCallBlock
    }

    private fun mergeUsage(base: TokenUsage?, next: TokenUsage): TokenUsage {
        if (base == null) return next
        fun sumOpt(a: Int?, b: Int?): Int? = if (a == null && b == null) null else (a ?: 0) + (b ?: 0)
        val extras = LinkedHashMap(base.extraDetails)
        next.extraDetails.forEach { (k, v) -> extras[k] = (extras[k] ?: 0) + v }
        return TokenUsage(
            inputTokens = sumOpt(base.inputTokens, next.inputTokens),
            outputTokens = sumOpt(base.outputTokens, next.outputTokens),
            reasoningTokens = sumOpt(base.reasoningTokens, next.reasoningTokens),
            totalTokens = sumOpt(base.totalTokens, next.totalTokens),
            cachedInputTokens = sumOpt(base.cachedInputTokens, next.cachedInputTokens),
            cacheMissTokens = sumOpt(base.cacheMissTokens, next.cacheMissTokens),
            extraDetails = extras,
        )
    }
}
