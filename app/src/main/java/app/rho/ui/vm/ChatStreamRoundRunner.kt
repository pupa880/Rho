package app.rho.ui.vm

import app.rho.core.data.RhoRepository
import app.rho.core.data.StreamReplyOptions
import app.rho.core.model.Attachment
import app.rho.core.model.BuiltInToolDefinitions
import app.rho.core.model.BuiltInToolId
import app.rho.core.model.ChatMessage
import app.rho.core.model.ContentBlock
import app.rho.core.model.Conversation
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProviderConfig
import app.rho.core.model.TokenUsage
import app.rho.core.model.ToolCallStatus
import app.rho.core.model.ToolDefinition
import app.rho.core.protocol.agent.extractToolLoopResumeState
import app.rho.core.protocol.cli.VirtualCliToolDefinition
import app.rho.core.protocol.llm.LlmStreamEvent
import app.rho.core.protocol.llm.ToolCallExecutionResult
import app.rho.core.protocol.llm.ToolCallInvocation
import app.rho.core.protocol.llm.ToolLoopExchange
import app.rho.core.protocol.llm.TransientStreamRetryPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val STREAM_UI_THROTTLE_MS = 50L
private const val STREAM_PERSIST_THROTTLE_MS = 2500L
private const val TOOL_PROGRESS_THROTTLE_MS = 200L

private class QueueBoundaryPreemptException :
    CancellationException("Preempted at step boundary for queued user message")

internal data class ActivityGroupResumeState(
    val groupDurations: Map<String, Long> = emptyMap(),
    val activeGroupId: String? = null,
    val trailingActive: Boolean = false,
)

internal data class StreamInitialState(
    val blocks: List<ContentBlock> = emptyList(),
    val toolExchanges: List<ToolLoopExchange> = emptyList(),
    val usage: TokenUsage? = null,
    val durationMs: Long = 0L,
    val activityGroups: ActivityGroupResumeState = ActivityGroupResumeState(),
    val forceStateless: Boolean = false,
)

internal data class StreamJobParams(
    val requestConv: Conversation,
    val requestMessages: List<ChatMessage>,
    val assistantMsgId: String,
    val provider: ProviderConfig,
    val model: ModelConfig,
    val initialState: StreamInitialState = StreamInitialState(),
)

internal data class StreamRunnerCallbacks(
    val encodeAttachmentToDataUrl: (Attachment) -> String?,
    val resolveAttachmentText: (Attachment) -> String?,
    val hasQueuedMessages: (conversationId: String) -> Boolean,
    val onStatusBanner: (String) -> Unit,
)

private data class PreparedStreamConfig(
    val enabledTools: Set<BuiltInToolId>,
    val enabledConnectors: Set<app.rho.core.model.ConnectorId>,
    val workspaceEnabled: Boolean,
    val readImageEnabled: Boolean,
    val availableTools: List<ToolDefinition>,
    val effectiveSystemPrompt: String?,
    val systemPromptFingerprint: String?,
) {
    val allowedToolNames: Set<String> = availableTools.map { it.name }.toSet()
}

private class StreamRoundAccumulator {
    val text = StringBuilder()
    val reasoning = StringBuilder()
    val toolOrder = mutableListOf<String>()
    val toolNames = mutableMapOf<String, String>()
    val toolArgs = mutableMapOf<String, StringBuilder>()
    var responseId: String? = null
    var usage: TokenUsage? = null
    var error: String? = null
    var hasEmittedVisibleText: Boolean = false
}

private sealed interface StreamRoundOutcome {
    data object Completed : StreamRoundOutcome
    data object Preempted : StreamRoundOutcome
    data class ExecuteTools(
        val calls: List<ToolCallInvocation>,
        val assistantText: String,
        val reasoningContent: String?,
        val roundResponseId: String?,
    ) : StreamRoundOutcome
}

internal class ChatStreamRoundRunner(
    private val repository: RhoRepository,
    private val streamScope: CoroutineScope,
    private val params: StreamJobParams,
    private val accumulator: StreamingMessageAccumulator,
    private val startMs: Long,
    private val callbacks: StreamRunnerCallbacks,
    private val isActiveOwner: () -> Boolean,
) {
    private val convId: String = params.requestConv.id
    private val assistantMsgId: String = params.assistantMsgId
    private val initialDurationMs: Long = params.initialState.durationMs

    private var responseId: String? = null
    private var usage: TokenUsage? = params.initialState.usage
    private var systemPromptFingerprint: String? = null
    private var lastUiFlushAtMs: Long = 0L
    private var lastPersistAtMs: Long = 0L
    private var pendingUiFlushJob: Job? = null

    var errorMessage: String? = null
        private set

    suspend fun run() {
        val config = prepareStreamConfig()
        systemPromptFingerprint = config.systemPromptFingerprint
        val toolExchanges = loadInitialToolExchanges().toMutableList()
        var roundPrevResponseId: String? = null
        var forceStatelessRound = params.initialState.forceStateless

        while (true) {
            val outcome = processStreamRound(
                config = config,
                toolExchanges = toolExchanges,
                prevResponseId = roundPrevResponseId,
                forceStateless = forceStatelessRound,
            )
            when (outcome) {
                StreamRoundOutcome.Preempted -> {
                    // Clear responseId because the server-side stream was cut before tool execution;
                    // the next queued user turn replays clean stateless history.
                    responseId = null
                    flushMessage(done = true, cancelled = false)
                    break
                }

                StreamRoundOutcome.Completed -> {
                    flushMessage(done = true, cancelled = false)
                    break
                }

                is StreamRoundOutcome.ExecuteTools -> {
                    flushMessage(done = false)
                    val execResults = executeToolBatch(config, outcome.calls)
                    if (callbacks.hasQueuedMessages(convId)) {
                        // Hand off right after the current tool batch completes instead of running
                        // another assistant round; clear responseId so Responses API replays the
                        // completed tool exchange plus the new user message statelessly.
                        responseId = null
                        flushMessage(done = true, cancelled = false)
                        break
                    }
                    toolExchanges.add(
                        ToolLoopExchange(
                            assistantText = outcome.assistantText,
                            reasoningContent = outcome.reasoningContent,
                            calls = outcome.calls,
                            results = execResults,
                        )
                    )
                    roundPrevResponseId = outcome.roundResponseId
                    forceStatelessRound = outcome.roundResponseId == null && forceStatelessRound
                }
            }
        }
    }

    fun flushFinal(cancelled: Boolean) {
        flushMessage(done = true, cancelled = cancelled, bypassOwnerCheck = true)
    }

    private suspend fun prepareStreamConfig(): PreparedStreamConfig {
        val requestConv = params.requestConv
        val provider = params.provider
        val model = params.model
        val activeWeb = repository.providerStore.activeWebProvider()
        val modelSupportsTools = repository.providerStore.effectiveSupportsTools(provider, model)
        val enabledTools = if (modelSupportsTools) requestConv.enabledTools else emptySet()
        val enabledConnectors = if (modelSupportsTools) requestConv.enabledConnectors else emptySet()
        val workspaceEnabled = modelSupportsTools && BuiltInToolId.WORKSPACE in enabledTools
        val httpEnabled = modelSupportsTools && BuiltInToolId.CURL in enabledTools
        val webEnabled = modelSupportsTools && activeWeb != null && activeWeb.isConfigured && (
            (BuiltInToolId.WEB_SEARCH in enabledTools && activeWeb.supportsSearch) ||
                (BuiltInToolId.WEB_FETCH in enabledTools && activeWeb.supportsFetch) ||
                (BuiltInToolId.WEB_IMAGE_SEARCH in enabledTools && activeWeb.supportsImageSearch)
            )
        val readImageEnabled = modelSupportsTools &&
            model.capabilities.supportsVision &&
            BuiltInToolId.READ_IMAGE in enabledTools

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
            repository.promptComposer.composeEffectiveSystemPrompt(
                conversationSystemPrompt = requestConv.systemPrompt,
                enabledTools = enabledTools,
                enabledConnectors = enabledConnectors,
                includeToolsPrompts = modelSupportsTools,
                isRhoAgent = requestConv.isRhoAgent,
            )
        }
        val fingerprint = repository.promptComposer.computePromptFingerprint(effectiveSystemPrompt)

        return PreparedStreamConfig(
            enabledTools = enabledTools,
            enabledConnectors = enabledConnectors,
            workspaceEnabled = workspaceEnabled,
            readImageEnabled = readImageEnabled,
            availableTools = availableTools,
            effectiveSystemPrompt = effectiveSystemPrompt,
            systemPromptFingerprint = fingerprint,
        )
    }

    private suspend fun loadInitialToolExchanges(): List<ToolLoopExchange> {
        val initial = params.initialState
        val needsImageResolution = initial.toolExchanges.isNotEmpty() &&
            initial.blocks.any { it is ContentBlock.ToolCallBlock && it.images.isNotEmpty() }
        if (!needsImageResolution) return initial.toolExchanges
        return withContext(Dispatchers.IO) {
            extractToolLoopResumeState(
                blocks = initial.blocks,
                imageResolver = repository.conversationStore::loadToolImageAttachment,
            ).toolExchanges
        }
    }

    private suspend fun processStreamRound(
        config: PreparedStreamConfig,
        toolExchanges: List<ToolLoopExchange>,
        prevResponseId: String?,
        forceStateless: Boolean,
    ): StreamRoundOutcome {
        val round = StreamRoundAccumulator()
        var preemptedBeforeTool = false

        try {
            TransientStreamRetryPolicy.streamWithRetry(
                onRetry = { attempt, maxRetries, _, _ ->
                    callbacks.onStatusBanner("上游连接波动，正在第 $attempt/$maxRetries 次重试…")
                },
            ) {
                repository.streamReply(
                    conversation = params.requestConv,
                    provider = params.provider,
                    model = params.model,
                    messages = params.requestMessages,
                    options = StreamReplyOptions(
                        attachmentDataUrlResolver = callbacks.encodeAttachmentToDataUrl,
                        attachmentTextResolver = callbacks.resolveAttachmentText,
                        toolImageResolver = repository.conversationStore::loadToolImageAttachment,
                        tools = config.availableTools,
                        toolExchanges = toolExchanges.toList(),
                        systemPromptOverride = config.effectiveSystemPrompt,
                        systemPromptFingerprint = config.systemPromptFingerprint,
                        previousResponseIdOverride = prevResponseId,
                        forceStateless = forceStateless,
                        workspaceEnabled = config.workspaceEnabled,
                        readImageEnabled = config.readImageEnabled,
                    ),
                )
            }.collect { event ->
                handleStreamEvent(event, round, config.allowedToolNames)
            }
        } catch (_: QueueBoundaryPreemptException) {
            preemptedBeforeTool = true
        }

        round.usage?.let { recordRoundUsage(it) }
        accumulator.closeTrailingThinking(System.currentTimeMillis())

        if (preemptedBeforeTool) return StreamRoundOutcome.Preempted

        val executableCalls = round.toolOrder.mapNotNull { callId ->
            val name = round.toolNames[callId] ?: return@mapNotNull null
            if (name !in config.allowedToolNames) return@mapNotNull null
            ToolCallInvocation(
                id = callId,
                name = name,
                arguments = round.toolArgs[callId]?.toString().orEmpty(),
            )
        }
        if (round.error != null || executableCalls.isEmpty()) {
            return StreamRoundOutcome.Completed
        }

        return StreamRoundOutcome.ExecuteTools(
            calls = executableCalls,
            assistantText = round.text.toString(),
            reasoningContent = round.reasoning.toString().takeIf { it.isNotEmpty() },
            roundResponseId = round.responseId,
        )
    }

    private fun handleStreamEvent(
        event: LlmStreamEvent,
        round: StreamRoundAccumulator,
        allowedToolNames: Set<String>,
    ) {
        val now = System.currentTimeMillis()
        when (event) {
            is LlmStreamEvent.ResponseStarted -> {
                round.responseId = event.responseId
                responseId = event.responseId
            }

            is LlmStreamEvent.FallbackToStateless -> {
                callbacks.onStatusBanner("有状态会话不可用，已自动回退无状态重发")
            }

            is LlmStreamEvent.ReasoningDelta -> {
                round.reasoning.append(event.text)
                accumulator.appendReasoning(event.text, now)
                flushMessageThrottled()
            }

            is LlmStreamEvent.ToolCallDelta -> {
                // If non-thinking text in this round just finished and the user has queued a
                // follow-up, hand off immediately before starting a new tool call.
                if (round.toolOrder.isEmpty() &&
                    round.hasEmittedVisibleText &&
                    callbacks.hasQueuedMessages(convId)
                ) {
                    throw QueueBoundaryPreemptException()
                }
                if (event.id !in round.toolOrder) round.toolOrder.add(event.id)
                if (event.name != null) round.toolNames[event.id] = event.name
                if (event.argumentsDelta.isNotEmpty()) {
                    round.toolArgs.getOrPut(event.id) { StringBuilder() }.append(event.argumentsDelta)
                }
                val isClientTool = (round.toolNames[event.id] ?: event.name) in allowedToolNames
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
                round.text.append(event.text)
                if (!round.hasEmittedVisibleText && event.text.any { !it.isWhitespace() }) {
                    round.hasEmittedVisibleText = true
                }
                accumulator.appendText(event.text, allowedToolNames, now)
                flushMessageThrottled()
            }

            is LlmStreamEvent.UsageReported -> {
                round.usage = event.usage
            }

            is LlmStreamEvent.Completed -> {
                if (event.responseId != null) {
                    round.responseId = event.responseId
                    responseId = event.responseId
                }
            }

            is LlmStreamEvent.Error -> {
                round.error = event.message
                errorMessage = event.message
            }
        }
    }

    private suspend fun recordRoundUsage(roundUsage: TokenUsage) {
        usage = TokenUsage.merge(usage, roundUsage)
        if (!repository.modelRegistry.cacheReady.value) {
            withContext(Dispatchers.IO) { repository.modelRegistry.ensureCacheLoaded() }
        }
        repository.usageStore.recordLlmUsage(
            conversationId = convId,
            conversationTitle = params.requestConv.title,
            provider = params.provider,
            model = params.model,
            usage = roundUsage,
        )
    }

    private suspend fun executeToolBatch(
        config: PreparedStreamConfig,
        executableCalls: List<ToolCallInvocation>,
    ): List<ToolCallExecutionResult> = coroutineScope {
        executableCalls.map { call ->
            async { executeSingleTool(config, call) }
        }.awaitAll()
    }

    private suspend fun executeSingleTool(
        config: PreparedStreamConfig,
        call: ToolCallInvocation,
    ): ToolCallExecutionResult {
        val callStart = accumulator.markToolExecutionStarted(call.id, System.currentTimeMillis())
        var lastProgressFlushAtMs = 0L
        val executed = withContext(Dispatchers.IO) {
            repository.executeBuiltInTool(
                invocation = call,
                enabledTools = config.enabledTools,
                enabledConnectors = config.enabledConnectors,
                conversationId = convId,
                conversationTitle = params.requestConv.title,
                onProgress = { progressText ->
                    val now = System.currentTimeMillis()
                    if (now - lastProgressFlushAtMs >= TOOL_PROGRESS_THROTTLE_MS) {
                        lastProgressFlushAtMs = now
                        reportToolProgress(call.id, progressText, callStart, now)
                    }
                },
            )
        }
        val callEnd = System.currentTimeMillis()
        val updated = accumulator.finishToolExecution(
            callId = call.id,
            displayResult = executed.displayResult,
            protocolOutput = executed.protocolResult.output,
            images = executed.persistedImages,
            durationMs = (callEnd - callStart).coerceAtLeast(1L),
            isError = executed.isError,
        )
        if (updated) {
            flushMessage(done = false, forcePersist = true)
        }
        return executed.protocolResult
    }

    private fun reportToolProgress(
        callId: String,
        progressText: String,
        callStartMs: Long,
        now: Long,
    ) {
        streamScope.launch {
            if (accumulator.updateToolProgress(callId, progressText, callStartMs, now)) {
                flushMessageThrottled()
            }
        }
    }

    private fun flushMessage(
        done: Boolean = false,
        cancelled: Boolean = false,
        forcePersist: Boolean = false,
        bypassOwnerCheck: Boolean = false,
    ) {
        pendingUiFlushJob?.cancel()
        pendingUiFlushJob = null
        if (!bypassOwnerCheck && !isActiveOwner()) return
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
                errorMessage = errorMessage,
                isInterrupted = if (done) cancelled else msg.isInterrupted,
            )
        }
        // Throttle JSON disk writes to at most every 2.5s (plus immediately on tool state transitions and completion).
        val shouldPersist = done || forcePersist || (now - lastPersistAtMs >= STREAM_PERSIST_THROTTLE_MS)
        if (shouldPersist) lastPersistAtMs = now
        repository.conversationStore.upsertConversation(updatedConv, persist = shouldPersist)
    }

    private fun flushMessageThrottled() {
        val elapsed = System.currentTimeMillis() - lastUiFlushAtMs
        if (elapsed >= STREAM_UI_THROTTLE_MS) {
            flushMessage(done = false)
            return
        }
        if (pendingUiFlushJob != null) return
        val waitMs = (STREAM_UI_THROTTLE_MS - elapsed).coerceAtLeast(1L)
        pendingUiFlushJob = streamScope.launch {
            delay(waitMs)
            pendingUiFlushJob = null
            flushMessage(done = false)
        }
    }
}
