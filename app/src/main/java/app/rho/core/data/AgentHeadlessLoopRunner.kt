package app.rho.core.data

import app.rho.core.model.BuiltInToolDefinitions
import app.rho.core.model.BuiltInToolId
import app.rho.core.model.ChatMessage
import app.rho.core.model.ConnectorId
import app.rho.core.model.ContentBlock
import app.rho.core.model.Conversation
import app.rho.core.model.MessageRole
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProactiveMessageMeta
import app.rho.core.model.ProviderConfig
import app.rho.core.model.TokenUsage
import app.rho.core.model.ToolCallStatus
import app.rho.core.model.ToolDefinition
import app.rho.core.model.UsageEvent
import app.rho.core.protocol.agent.RhoAgentPrompt
import app.rho.core.protocol.cli.VirtualCliToolDefinition
import app.rho.core.protocol.llm.LlmStreamEvent
import app.rho.core.protocol.llm.ToolCallExecutionResult
import app.rho.core.protocol.llm.ToolCallInvocation
import app.rho.core.protocol.llm.ToolLoopExchange
import app.rho.core.protocol.llm.TransientStreamRetryPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.UUID

internal data class HeadlessLoopOutcome(
    val message: ChatMessage?,
    val hitToolRoundLimit: Boolean = false,
    val maxToolRounds: Int = 0,
)

/**
 * Stage 2 (LLM) runner for `rho agent`: executes a bounded, headless (non-interactive)
 * streaming + parallel tool-calling loop and appends the resulting proactive message
 * to `rho agent`'s conversation timeline.
 */
internal class AgentHeadlessLoopRunner(
    private val repository: RhoRepository,
    private val nowProvider: () -> Long,
) {
    private data class HeadlessLoopContext(
        val conversation: Conversation,
        val enabledTools: Set<BuiltInToolId>,
        val enabledConnectors: Set<ConnectorId>,
        val workspaceEnabled: Boolean,
        val readImageEnabled: Boolean,
        val tools: List<ToolDefinition>,
        val allowedToolNames: Set<String>,
        val systemPrompt: String,
    )

    private data class StreamedRound(
        val text: String,
        val reasoning: String,
        val invocations: List<ToolCallInvocation>,
        val error: String?,
        val usage: TokenUsage?,
    )

    suspend fun runHeadlessAgentLoop(
        provider: ProviderConfig,
        model: ModelConfig,
        triggerPrompt: String,
        proactiveMeta: ProactiveMessageMeta,
        suppressIfNoAction: Boolean = false,
    ): Result<HeadlessLoopOutcome> = runCatching {
        val agentCfg = repository.agentSettings.value.normalized()
        withContext(Dispatchers.IO) {
            withTimeout(agentCfg.taskTimeoutSeconds * 1_000L) {
                val loopCtx = prepareLoopContext(
                    conv = repository.agentStore.ensureRhoAgentConversation(),
                    provider = provider,
                    model = model,
                )

                val requestMessages = listOf(ChatMessage.user(triggerPrompt))
                val blocks = mutableListOf<ContentBlock>()
                val toolExchanges = mutableListOf<ToolLoopExchange>()
                var totalUsage: TokenUsage? = null
                val startMs = nowProvider()
                var finishedNaturally = false

                for (round in 0 until agentCfg.maxTaskToolRounds) {
                    val streamed = streamRound(
                        loopCtx = loopCtx,
                        provider = provider,
                        model = model,
                        requestMessages = requestMessages,
                        toolExchanges = toolExchanges.toList(),
                    )

                    streamed.usage?.let {
                        totalUsage = TokenUsage.merge(totalUsage, it)
                        repository.usageStore.recordLlmUsage(
                            conversationId = Conversation.RHO_AGENT_ID,
                            conversationTitle = Conversation.RHO_AGENT_TITLE,
                            provider = provider,
                            model = model,
                            usage = it,
                            source = UsageEvent.SOURCE_AGENT_TASK,
                        )
                    }

                    val roundError = streamed.error
                    if (roundError != null && streamed.text.isEmpty() && streamed.invocations.isEmpty()) {
                        error(roundError)
                    }

                    if (streamed.reasoning.isNotEmpty()) {
                        blocks.add(ContentBlock.ThinkingBlock(text = streamed.reasoning, isStreaming = false))
                    }
                    if (streamed.text.isNotEmpty()) {
                        blocks.add(ContentBlock.TextBlock(text = streamed.text))
                    }

                    if (streamed.invocations.isEmpty()) {
                        finishedNaturally = true
                        break
                    }

                    val executed = executeToolInvocations(
                        invocations = streamed.invocations,
                        loopCtx = loopCtx,
                    )

                    for ((inv, res, elapsed) in executed) {
                        blocks.add(
                            ContentBlock.ToolCallBlock(
                                id = inv.id,
                                name = inv.name,
                                arguments = inv.arguments,
                                result = res.displayResult,
                                protocolOutput = res.protocolResult.output,
                                images = res.persistedImages,
                                durationMs = elapsed,
                                status = if (res.isError) ToolCallStatus.ERROR else ToolCallStatus.DONE,
                            )
                        )
                    }

                    toolExchanges.add(
                        ToolLoopExchange(
                            assistantText = streamed.text,
                            reasoningContent = streamed.reasoning.takeIf { it.isNotEmpty() },
                            calls = streamed.invocations,
                            results = executed.map { it.second.protocolResult },
                        )
                    )
                }

                val hitToolRoundLimit = !finishedNaturally
                if (hitToolRoundLimit) {
                    val limitErr = "已达到后台任务最大工具调用轮次上限（${agentCfg.maxTaskToolRounds} 轮），任务未完成"
                    val message = persistProactiveMessage(
                        blocks = blocks.toList(),
                        provider = provider,
                        model = model,
                        proactiveMeta = proactiveMeta,
                        totalUsage = totalUsage,
                        startMs = startMs,
                        errorMessage = limitErr,
                    )
                    return@withTimeout HeadlessLoopOutcome(
                        message = message,
                        hitToolRoundLimit = true,
                        maxToolRounds = agentCfg.maxTaskToolRounds,
                    )
                }

                val finalText = blocks.filterIsInstance<ContentBlock.TextBlock>()
                    .lastOrNull { it.text.isNotBlank() }
                    ?.text
                    ?.trim()
                    .orEmpty()

                if (finalText.isEmpty()) {
                    error("模型未返回有效内容")
                }

                if (suppressIfNoAction && isNoActionReply(finalText)) {
                    return@withTimeout HeadlessLoopOutcome(message = null)
                }

                val message = persistProactiveMessage(
                    blocks = blocks.toList(),
                    provider = provider,
                    model = model,
                    proactiveMeta = proactiveMeta,
                    totalUsage = totalUsage,
                    startMs = startMs,
                )
                HeadlessLoopOutcome(message = message)
            }
        }
    }

    private fun prepareLoopContext(
        conv: Conversation,
        provider: ProviderConfig,
        model: ModelConfig,
    ): HeadlessLoopContext {
        val activeWeb = repository.providerStore.activeWebProvider()
        val supportsTools = repository.providerStore.effectiveSupportsTools(provider, model)
        val enabledTools = if (supportsTools) (conv.enabledTools + BuiltInToolId.WORKSPACE) else emptySet()
        val enabledConnectors = if (supportsTools) conv.enabledConnectors else emptySet()
        val workspaceEnabled = supportsTools && BuiltInToolId.WORKSPACE in enabledTools
        val httpEnabled = supportsTools && BuiltInToolId.CURL in enabledTools
        val webEnabled = supportsTools && activeWeb != null && activeWeb.isConfigured && (
            (BuiltInToolId.WEB_SEARCH in enabledTools && activeWeb.supportsSearch) ||
                (BuiltInToolId.WEB_FETCH in enabledTools && activeWeb.supportsFetch) ||
                (BuiltInToolId.WEB_IMAGE_SEARCH in enabledTools && activeWeb.supportsImageSearch)
            )
        val readImageEnabled = supportsTools && model.capabilities.supportsVision && BuiltInToolId.READ_IMAGE in enabledTools

        val tools = if (supportsTools) {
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
                if (workspaceEnabled || httpEnabled || webEnabled || enabledConnectors.isNotEmpty()) {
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

        val systemPrompt = repository.promptComposer.composeEffectiveSystemPrompt(
            conversationSystemPrompt = conv.systemPrompt,
            enabledTools = enabledTools,
            enabledConnectors = enabledConnectors,
            includeToolsPrompts = supportsTools,
            isRhoAgent = true,
        )

        return HeadlessLoopContext(
            conversation = conv,
            enabledTools = enabledTools,
            enabledConnectors = enabledConnectors,
            workspaceEnabled = workspaceEnabled,
            readImageEnabled = readImageEnabled,
            tools = tools,
            allowedToolNames = tools.map { it.name }.toSet(),
            systemPrompt = systemPrompt,
        )
    }

    private suspend fun streamRound(
        loopCtx: HeadlessLoopContext,
        provider: ProviderConfig,
        model: ModelConfig,
        requestMessages: List<ChatMessage>,
        toolExchanges: List<ToolLoopExchange>,
    ): StreamedRound {
        val roundText = StringBuilder()
        val roundReasoning = StringBuilder()
        val toolOrder = mutableListOf<String>()
        val toolNames = mutableMapOf<String, String>()
        val toolArgs = mutableMapOf<String, StringBuilder>()
        var roundError: String? = null
        var roundUsage: TokenUsage? = null

        TransientStreamRetryPolicy.streamWithRetry {
            repository.streamReply(
                conversation = loopCtx.conversation,
                provider = provider,
                model = model,
                messages = requestMessages,
                options = StreamReplyOptions(
                    tools = loopCtx.tools,
                    toolExchanges = toolExchanges,
                    systemPromptOverride = loopCtx.systemPrompt,
                    forceStateless = true,
                    workspaceEnabled = loopCtx.workspaceEnabled,
                    readImageEnabled = loopCtx.readImageEnabled,
                ),
            )
        }.collect { event ->
            when (event) {
                is LlmStreamEvent.TextDelta -> roundText.append(event.text)
                is LlmStreamEvent.ReasoningDelta -> roundReasoning.append(event.text)
                is LlmStreamEvent.ToolCallDelta -> {
                    val id = event.id
                    if (id !in toolNames) {
                        toolOrder.add(id)
                        toolNames[id] = event.name.orEmpty()
                        toolArgs[id] = StringBuilder()
                    } else if (!event.name.isNullOrBlank()) {
                        toolNames[id] = event.name
                    }
                    toolArgs[id]?.append(event.argumentsDelta)
                }
                is LlmStreamEvent.UsageReported -> {
                    roundUsage = event.usage
                }
                is LlmStreamEvent.Error -> {
                    roundError = event.message
                }
                else -> Unit
            }
        }

        val invocations = toolOrder.map { callId ->
            ToolCallInvocation(
                id = callId,
                name = toolNames[callId].orEmpty(),
                arguments = toolArgs[callId]?.toString().orEmpty(),
            )
        }

        return StreamedRound(
            text = roundText.toString(),
            reasoning = roundReasoning.toString(),
            invocations = invocations,
            error = roundError,
            usage = roundUsage,
        )
    }

    private suspend fun executeToolInvocations(
        invocations: List<ToolCallInvocation>,
        loopCtx: HeadlessLoopContext,
    ): List<Triple<ToolCallInvocation, ExecutedToolResult, Long>> = coroutineScope {
        invocations.map { inv ->
            async {
                val t0 = nowProvider()
                val res = if (inv.name !in loopCtx.allowedToolNames) {
                    ExecutedToolResult(
                        protocolResult = ToolCallExecutionResult(
                            callId = inv.id,
                            name = inv.name,
                            output = "ERR [PERMISSION_DENIED]: Tool \"${inv.name}\" is not enabled.",
                        ),
                        isError = true,
                        displayResult = "工具未启用：${inv.name}",
                    )
                } else {
                    repository.executeBuiltInTool(
                        invocation = inv,
                        enabledTools = loopCtx.enabledTools,
                        enabledConnectors = loopCtx.enabledConnectors,
                        conversationId = Conversation.RHO_AGENT_ID,
                        conversationTitle = Conversation.RHO_AGENT_TITLE,
                    )
                }
                val elapsed = (nowProvider() - t0).coerceAtLeast(1L)
                Triple(inv, res, elapsed)
            }
        }.awaitAll()
    }

    private fun persistProactiveMessage(
        blocks: List<ContentBlock>,
        provider: ProviderConfig,
        model: ModelConfig,
        proactiveMeta: ProactiveMessageMeta,
        totalUsage: TokenUsage?,
        startMs: Long,
        errorMessage: String? = null,
    ): ChatMessage {
        val latestConv = repository.agentStore.ensureRhoAgentConversation()
        val parentId = latestConv.activeMessages().lastOrNull()?.id
        val now = nowProvider()
        val message = ChatMessage(
            id = UUID.randomUUID().toString(),
            parentId = parentId,
            role = MessageRole.ASSISTANT,
            blocks = blocks,
            providerId = provider.id,
            modelId = model.id,
            proactiveMeta = proactiveMeta,
            usage = totalUsage,
            durationMs = (now - startMs).coerceAtLeast(1L),
            errorMessage = errorMessage,
            createdAt = now,
        )
        repository.agentStore.appendProactiveAgentMessage(message)
        return message
    }

    companion object {
        internal fun looksLikeNetworkFailure(message: String?): Boolean {
            if (message.isNullOrBlank()) return false
            val lower = message.lowercase()
            return "unable to resolve host" in lower ||
                "unknownhost" in lower ||
                "failed to connect" in lower ||
                "network is unreachable" in lower ||
                "no route to host" in lower ||
                "connection reset" in lower ||
                "sockettimeout" in lower ||
                "网络请求失败" in lower
        }

        internal fun isNoActionReply(raw: String): Boolean {
            val cleaned = raw.trim().trim('`', '"', '\'', '.', '!', '。', '！')
            return cleaned.equals(RhoAgentPrompt.NO_ACTION_SENTINEL, ignoreCase = true)
        }
    }
}
