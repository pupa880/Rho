package app.rho.ui

import app.rho.core.data.RhoRepository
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID

private const val STREAM_UI_THROTTLE_MS = 50L
private const val STREAM_PERSIST_THROTTLE_MS = 500L

/**
 * Coordinates streaming LLM replies, multi-round built-in tool execution,
 * throttled persistence, and clean cancellation handling.
 */
internal class ChatStreamController(
    private val repository: RhoRepository,
    private val scope: CoroutineScope,
    private val encodeAttachmentToDataUrl: (Attachment) -> String?,
    private val onStatusBanner: (String) -> Unit,
) {
    private val _streamingMessageId = MutableStateFlow<String?>(null)
    val streamingMessageId: StateFlow<String?> = _streamingMessageId.asStateFlow()

    private var streamJob: Job? = null

    fun stopStreaming(activeConversation: Conversation?) {
        val jobToCancel = streamJob
        streamJob = null
        jobToCancel?.cancel()

        val streamingId = _streamingMessageId.value ?: return
        _streamingMessageId.value = null
        val conv = activeConversation ?: return
        val updated = conv.updateMessage(streamingId) { msg ->
            msg.copy(
                blocks = finalizeBlocks(msg.blocks, cancelled = true),
                isInterrupted = true,
            )
        }
        repository.upsertConversation(updated)
    }

    fun launchStream(
        requestConv: Conversation,
        requestMessages: List<ChatMessage>,
        replyParentId: String?,
        provider: ProviderConfig,
        model: ModelConfig,
    ) {
        stopStreaming(repository.conversations.value.firstOrNull { it.id == requestConv.id })
        val assistantMsgId = UUID.randomUUID().toString()
        val startMs = System.currentTimeMillis()
        var currentThinkingStartMs: Long? = null
        val toolStartMsMap = mutableMapOf<String, Long>()

        val placeholder = ChatMessage(
            id = assistantMsgId,
            parentId = replyParentId,
            role = MessageRole.ASSISTANT,
            blocks = emptyList(),
            providerId = provider.id,
            modelId = model.id,
            createdAt = startMs,
        )

        repository.upsertConversation(
            requestConv.appendMessage(placeholder).copy(updatedAt = startMs)
        )
        _streamingMessageId.value = assistantMsgId

        streamJob = scope.launch {
            val streamScope = this
            var currentBlocks = emptyList<ContentBlock>()
            var responseId: String? = null
            var usage = placeholder.usage
            var errorMsg: String? = null
            var lastUiFlushAtMs = 0L
            var lastPersistAtMs = 0L
            var pendingUiFlushJob: Job? = null
            var wasCancelled = false

            val activeWeb = repository.activeWebProvider()
            val modelSupportsTools = repository.effectiveSupportsTools(provider, model)
            val enabledConnectors = if (modelSupportsTools) requestConv.enabledConnectors else emptySet()
            val availableTools = if (modelSupportsTools) {
                buildList {
                    addAll(BuiltInToolDefinitions.forEnabledTools(requestConv.enabledTools, activeWeb))
                    if (enabledConnectors.isNotEmpty()) {
                        add(VirtualCliToolDefinition.RUN_COMMAND)
                    }
                }
            } else {
                emptyList()
            }
            val connectorPrompt = if (enabledConnectors.isNotEmpty()) {
                repository.buildConnectorSystemPrompt(enabledConnectors)
            } else {
                ""
            }
            val effectiveSystemPrompt = listOf(requestConv.systemPrompt.trim(), connectorPrompt.trim())
                .filter { it.isNotEmpty() }
                .joinToString("\n\n")
            val toolExchanges = mutableListOf<ToolLoopExchange>()
            var roundPrevResponseId: String? = null

            fun flushMessage(done: Boolean = false, cancelled: Boolean = false) {
                pendingUiFlushJob?.cancel()
                pendingUiFlushJob = null
                val conv = repository.conversations.value.firstOrNull { it.id == requestConv.id } ?: return
                val now = System.currentTimeMillis()
                lastUiFlushAtMs = now
                val finalizedBlocks = if (done) {
                    finalizeBlocks(currentBlocks, cancelled = cancelled)
                } else {
                    currentBlocks
                }
                val updatedConv = conv.updateMessage(assistantMsgId) { msg ->
                    msg.copy(
                        blocks = finalizedBlocks,
                        responseId = responseId,
                        usage = usage,
                        durationMs = now - startMs,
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
                        attachmentDataUrlResolver = encodeAttachmentToDataUrl,
                        tools = availableTools,
                        toolExchanges = toolExchanges.toList(),
                        systemPromptOverride = effectiveSystemPrompt,
                        previousResponseIdOverride = roundPrevResponseId,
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
                                    list.add(ContentBlock.ThinkingBlock(text = event.text, isStreaming = true))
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

                    roundUsage?.let { usage = mergeUsage(usage, it) }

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
                    val execResults = mutableListOf<ToolCallExecutionResult>()
                    for (call in executableCalls) {
                        val callStart = toolStartMsMap.getOrPut(call.id) { System.currentTimeMillis() }
                        val executed = repository.executeBuiltInTool(
                            invocation = call,
                            enabledConnectors = enabledConnectors,
                        )
                        val callEnd = System.currentTimeMillis()
                        execResults.add(executed.protocolResult)

                        val list = currentBlocks.toMutableList()
                        val idx = list.indexOfFirst { it is ContentBlock.ToolCallBlock && it.id == call.id }
                        if (idx >= 0) {
                            val blk = list[idx] as ContentBlock.ToolCallBlock
                            list[idx] = blk.copy(
                                result = executed.displayResult,
                                durationMs = (callEnd - callStart).coerceAtLeast(1L),
                                status = if (executed.isError) ToolCallStatus.ERROR else ToolCallStatus.DONE,
                            )
                            currentBlocks = list
                            flushMessage(done = false)
                        }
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
                }
            } catch (ce: CancellationException) {
                wasCancelled = true
                throw ce
            } finally {
                if (_streamingMessageId.value == assistantMsgId) {
                    _streamingMessageId.value = null
                }
                flushMessage(done = true, cancelled = wasCancelled)
            }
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
