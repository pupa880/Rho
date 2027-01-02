package app.rho.ui

import app.rho.core.data.RhoRepository
import app.rho.core.data.StreamReplyOptions
import app.rho.core.model.Attachment
import app.rho.core.model.BuiltInToolDefinitions
import app.rho.core.model.BuiltInToolId
import app.rho.core.model.ChatMessage
import app.rho.core.model.ContentBlock
import app.rho.core.model.Conversation
import app.rho.core.model.MessageRole
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProviderConfig
import app.rho.core.model.TokenUsage
import app.rho.core.model.ToolCallStatus
import app.rho.core.protocol.llm.LlmStreamEvent
import app.rho.core.protocol.llm.ToolCallExecutionResult
import app.rho.core.protocol.llm.ToolCallInvocation
import app.rho.core.protocol.llm.ToolLoopExchange
import app.rho.core.protocol.llm.TransientStreamRetryPolicy
import app.rho.core.protocol.cli.VirtualCliToolDefinition
import app.rho.core.protocol.agent.extractToolLoopResumeState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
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
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

private const val STREAM_UI_THROTTLE_MS = 50L
private const val STREAM_PERSIST_THROTTLE_MS = 2500L

private class QueueBoundaryPreemptException : CancellationException("Preempted at step boundary for queued user message")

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
                repository.upsertConversation(updated)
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
        repository.upsertConversation(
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
            }.copy(updatedAt = requestConv.updatedAt)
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
                initialActiveGroupId = trailingGroupId,
                initialTrailingActive = trailingGroupId != null,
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
        val initialActiveGroupId: String? = null,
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
        val accumulator = StreamingMessageAccumulator(
            initialBlocks = initialBlocks,
            initialGroupDurations = params.initialGroupDurations,
            initialActiveGroupId = params.initialActiveGroupId,
            initialTrailingActive = params.initialTrailingActive,
            startMs = startMs,
        )

        val myGeneration = streamGeneration.incrementAndGet()
        val handle = ActiveStreamHandle(
            generation = myGeneration,
            messageId = assistantMsgId,
            accumulator = accumulator,
        )
        activeStreams[convId] = handle
        putStreamingEntry(convId, assistantMsgId)

        val job = scope.launch(start = CoroutineStart.LAZY) {
            val streamScope = this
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
            val workspaceEnabled = modelSupportsTools && BuiltInToolId.WORKSPACE in enabledTools
            val httpEnabled = modelSupportsTools && BuiltInToolId.CURL in enabledTools
            val webEnabled = modelSupportsTools && activeWeb != null && activeWeb.isConfigured && (
                (BuiltInToolId.WEB_SEARCH in enabledTools && activeWeb.supportsSearch) ||
                    (BuiltInToolId.WEB_FETCH in enabledTools && activeWeb.supportsFetch) ||
                    (BuiltInToolId.WEB_IMAGE_SEARCH in enabledTools && activeWeb.supportsImageSearch)
                )
            val readImageEnabled = modelSupportsTools && model.capabilities.supportsVision && BuiltInToolId.READ_IMAGE in enabledTools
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
                    if (workspaceEnabled || httpEnabled || webEnabled || enabledConnectors.isNotEmpty() || requestConv.isRhoAgent) {
                        add(
                            VirtualCliToolDefinition.runCommand(
                                workspaceEnabled = workspaceEnabled,
                                httpEnabled = httpEnabled,
                                webEnabled = webEnabled,
                                enabledConnectors = enabledConnectors,
                            )
                        )
                    }
                }
            } else {
                emptyList()
            }
            val effectiveSystemPrompt = withContext(Dispatchers.IO) {
                repository.composeEffectiveSystemPrompt(
                    conversationSystemPrompt = requestConv.systemPrompt,
                    enabledTools = enabledTools,
                    enabledConnectors = enabledConnectors,
                    includeToolsPrompts = modelSupportsTools,
                    isRhoAgent = requestConv.isRhoAgent,
                )
            }
            val systemPromptFingerprint = repository.computePromptFingerprint(effectiveSystemPrompt)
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

            fun flushMessage(
                done: Boolean = false,
                cancelled: Boolean = false,
                forcePersist: Boolean = false,
                bypassOwnerCheck: Boolean = false,
            ) {
                pendingUiFlushJob?.cancel()
                pendingUiFlushJob = null
                if (!bypassOwnerCheck && activeStreams[convId] !== handle) return
                val conv = repository.conversations.value.firstOrNull { it.id == convId } ?: return
                val now = System.currentTimeMillis()
                lastUiFlushAtMs = now
                val snapshotBlocks = accumulator.snapshotBlocks(finalized = done, cancelled = cancelled)
                val snapshotGroupDurations = accumulator.snapshotGroupDurations(now, pause = done)
                val updatedConv = conv.updateMessage(assistantMsgId) { msg ->
                    msg.copy(
                        blocks = snapshotBlocks,
                        responseId = responseId,
                        systemPromptFingerprint = systemPromptFingerprint,
                        usage = usage,
                        durationMs = initialDurationMs + (now - startMs),
                        activityGroupDurations = snapshotGroupDurations,
                        errorMessage = errorMsg,
                        isInterrupted = if (done) cancelled else msg.isInterrupted,
                    )
                }
                // Throttle JSON disk writes to at most every 2.5s (plus immediately on tool state transitions and completion).
                val shouldPersist = done || forcePersist || (now - lastPersistAtMs >= STREAM_PERSIST_THROTTLE_MS)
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
                    var hasEmittedVisibleTextInRound = false
                    var preemptedBeforeTool = false

                    try {
                        TransientStreamRetryPolicy.streamWithRetry(
                            onRetry = { attempt, maxRetries, _, _ ->
                                onStatusBanner("上游连接波动，正在第 $attempt/$maxRetries 次重试…")
                            },
                        ) {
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
                                    systemPromptFingerprint = systemPromptFingerprint,
                                    previousResponseIdOverride = roundPrevResponseId,
                                    forceStateless = forceStatelessRound,
                                    workspaceEnabled = workspaceEnabled,
                                    readImageEnabled = readImageEnabled,
                                ),
                            )
                        }.collect { event ->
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
                                    accumulator.appendReasoning(event.text, now)
                                    flushMessageThrottled()
                                }

                                is LlmStreamEvent.ToolCallDelta -> {
                                    // If non-thinking text in this round just finished and the user
                                    // has queued a follow-up, hand off immediately before starting a
                                    // new tool call.
                                    if (roundToolOrder.isEmpty() &&
                                        hasEmittedVisibleTextInRound &&
                                        hasQueuedMessages(convId)
                                    ) {
                                        throw QueueBoundaryPreemptException()
                                    }
                                    if (event.id !in roundToolOrder) roundToolOrder.add(event.id)
                                    if (event.name != null) roundToolNames[event.id] = event.name
                                    if (event.argumentsDelta.isNotEmpty()) {
                                        roundToolArgs.getOrPut(event.id) { StringBuilder() }.append(event.argumentsDelta)
                                    }
                                    val isClientTool = (roundToolNames[event.id] ?: event.name) in allowedToolNames
                                    val displayStatus = if (isClientTool) ToolCallStatus.RUNNING else event.status
                                    val isNewToolOrStatusChanged = accumulator.applyToolCallDelta(
                                        callId = event.id,
                                        name = event.name,
                                        argumentsDelta = event.argumentsDelta,
                                        displayStatus = displayStatus,
                                        now = now,
                                    )
                                    if (isNewToolOrStatusChanged) {
                                        flushMessage(forcePersist = true)
                                    } else {
                                        flushMessageThrottled()
                                    }
                                }

                                is LlmStreamEvent.TextDelta -> {
                                    roundText.append(event.text)
                                    if (!hasEmittedVisibleTextInRound && event.text.any { !it.isWhitespace() }) {
                                        hasEmittedVisibleTextInRound = true
                                    }
                                    accumulator.appendText(event.text, allowedToolNames, now)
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
                    } catch (_: QueueBoundaryPreemptException) {
                        preemptedBeforeTool = true
                    }

                    roundUsage?.let {
                        usage = TokenUsage.merge(usage, it)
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

                    accumulator.closeTrailingThinking(System.currentTimeMillis())

                    if (preemptedBeforeTool) {
                        // Clear responseId because the server-side stream was cut before tool execution;
                        // the next queued user turn replays clean stateless history.
                        responseId = null
                        flushMessage(done = true, cancelled = false)
                        break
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
                    val execResults = coroutineScope {
                        executableCalls.map { call ->
                            async {
                                val callStart = accumulator.markToolExecutionStarted(call.id, System.currentTimeMillis())
                                var lastProgressFlushAtMs = 0L
                                val executed = withContext(Dispatchers.IO) {
                                    repository.executeBuiltInTool(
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
                                                    if (accumulator.updateToolProgress(call.id, progressText, callStart, now)) {
                                                        flushMessageThrottled()
                                                    }
                                                }
                                            }
                                        },
                                    )
                                }
                                val callEnd = System.currentTimeMillis()
                                if (accumulator.finishToolExecution(
                                        callId = call.id,
                                        displayResult = executed.displayResult,
                                        protocolOutput = executed.protocolResult.output,
                                        images = executed.persistedImages,
                                        durationMs = (callEnd - callStart).coerceAtLeast(1L),
                                        isError = executed.isError,
                                    )
                                ) {
                                    flushMessage(done = false, forcePersist = true)
                                }
                                executed.protocolResult
                            }
                        }.awaitAll()
                    }

                    if (hasQueuedMessages(convId)) {
                        // Hand off right after the current tool batch completes instead of running
                        // another assistant round; clear responseId so Responses API replays the
                        // completed tool exchange plus the new user message statelessly.
                        responseId = null
                        flushMessage(done = true, cancelled = false)
                        break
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
                val isOwner = activeStreams.remove(convId, handle)
                if (isOwner) {
                    // Flush finalized conversation BEFORE clearing streamingMessageId so UI
                    // receives the final blocks before footer/prefix transition triggers.
                    flushMessage(done = true, cancelled = wasCancelled, bypassOwnerCheck = true)
                    removeStreamingEntry(convId, assistantMsgId)
                    if (!wasCancelled) {
                        val finishReason = if (errorMsg != null) StreamFinishReason.ERROR else StreamFinishReason.COMPLETED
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
