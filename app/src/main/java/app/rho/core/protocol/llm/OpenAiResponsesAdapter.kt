package app.rho.core.protocol.llm

import app.rho.core.model.ChatMessage
import app.rho.core.model.CoreJson
import app.rho.core.model.MessageRole
import app.rho.core.model.TokenUsage
import app.rho.core.model.ToolCallStatus
import app.rho.core.model.asObjectOrNull
import app.rho.core.model.int
import app.rho.core.model.str
import app.rho.core.protocol.llm.ProtocolJson.extractMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonArrayBuilder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import app.rho.core.protocol.agent.decomposeAssistantMessageForProtocol
/**
 * OpenAI Responses API adapter (`/responses`).
 *
 * Stateful by default: when [ProviderConfig.statefulResponses] is true and a valid `previousResponseId`
 * is available, sends only the new user turn with `previous_response_id`. If the server rejects that
 * request (or errors before emitting any content), automatically falls back to stateless full-history
 * mode (`store: false`).
 */
class OpenAiResponsesAdapter(
    private val httpClient: OkHttpClient,
    private val json: Json = CoreJson.Default,
) : LlmProtocolAdapter {

    override fun streamChat(request: LlmChatRequest): Flow<LlmStreamEvent> = flow {
        val url = UrlNormalizer.buildEndpointUrl(request.provider.baseUrl, "responses")
        val headers = HeaderBuilder.build(
            provider = request.provider,
            defaultUserAgent = request.defaultUserAgent,
            acceptEventStream = true,
        )

        val useStateful = request.provider.statefulResponses && !request.previousResponseId.isNullOrBlank()
        if (useStateful) {
            val statefulBody = buildRequestBody(request, stateful = true)
            val outcome = executeStream(url, headers, statefulBody, allowFallback = true) { emit(it) }
            if (outcome is StreamOutcome.ShouldFallback) {
                emit(LlmStreamEvent.FallbackToStateless(outcome.reason))
                val statelessBody = buildRequestBody(request, stateful = false)
                executeStream(url, headers, statelessBody, allowFallback = false) { emit(it) }
            }
        } else {
            val statelessBody = buildRequestBody(request, stateful = false)
            executeStream(url, headers, statelessBody, allowFallback = false) { emit(it) }
        }
    }.flowOn(Dispatchers.IO)

    private sealed interface StreamOutcome {
        data object Finished : StreamOutcome
        data class ShouldFallback(val reason: String) : StreamOutcome
    }

    private suspend fun executeStream(
        url: String,
        headers: okhttp3.Headers,
        bodyJson: String,
        allowFallback: Boolean,
        emitEvent: suspend (LlmStreamEvent) -> Unit,
    ): StreamOutcome {
        val httpRequest = Request.Builder()
            .url(url)
            .headers(headers)
            .post(bodyJson.toRequestBody(ProtocolJson.JSON_MEDIA_TYPE))
            .build()

        val call = httpClient.newCall(httpRequest)
        try {
            return ProtocolJson.executeCancellable(call) { response ->
                if (!response.isSuccessful) {
                    val errorBody = response.body.string()
                    val message = ProtocolJson.extractErrorMessage(errorBody, response.code, json)
                    if (allowFallback) {
                        return@executeCancellable StreamOutcome.ShouldFallback("HTTP ${response.code}: $message")
                    }
                    emitEvent(
                        LlmStreamEvent.Error(
                            message = message,
                            statusCode = response.code,
                            rawBody = errorBody.take(2000),
                        )
                    )
                    return@executeCancellable StreamOutcome.Finished
                }

                val body = response.body

                val itemIdToCallId = mutableMapOf<String, String>()
                var emittedVisibleContent = false
                // Defer emitting ResponseStarted while fallback is still possible so a failed attempt never leaks its id.
                var pendingResponseStarted: LlmStreamEvent.ResponseStarted? = null
                var completedEvent: LlmStreamEvent.Completed? = null
                var errorEvent: LlmStreamEvent.Error? = null
                var shouldFallback = false

                suspend fun flushPendingStart() {
                    pendingResponseStarted?.let {
                        pendingResponseStarted = null
                        emitEvent(it)
                    }
                }

                SseReader.readEvents(body.source()) { sse ->
                    val data = sse.data.trim()
                    if (data == "[DONE]") return@readEvents false
                    if (data.isEmpty()) return@readEvents true

                    val parsed = parseSseEvent(sse.event, data, itemIdToCallId)
                    for (ev in parsed) {
                        when (ev) {
                            is LlmStreamEvent.ResponseStarted -> {
                                if (allowFallback && !emittedVisibleContent) {
                                    pendingResponseStarted = ev
                                } else {
                                    emitEvent(ev)
                                }
                            }

                            is LlmStreamEvent.TextDelta,
                            is LlmStreamEvent.ReasoningDelta,
                            is LlmStreamEvent.ToolCallDelta,
                            -> {
                                emittedVisibleContent = true
                                flushPendingStart()
                                emitEvent(ev)
                            }

                            is LlmStreamEvent.Completed -> completedEvent = ev
                            is LlmStreamEvent.Error -> {
                                errorEvent = ev
                                if (!emittedVisibleContent && allowFallback) {
                                    shouldFallback = true
                                }
                            }

                            else -> {
                                flushPendingStart()
                                emitEvent(ev)
                            }
                        }
                    }
                    errorEvent == null
                }

                if (shouldFallback) {
                    return@executeCancellable StreamOutcome.ShouldFallback(errorEvent?.message ?: "有状态请求返回错误")
                }

                val err = errorEvent
                if (err != null) {
                    emitEvent(err)
                } else if (completedEvent != null || emittedVisibleContent) {
                    flushPendingStart()
                    emitEvent(completedEvent ?: LlmStreamEvent.Completed())
                }
                StreamOutcome.Finished
            }
        } catch (e: Exception) {
            if (!call.isCanceled()) {
                if (allowFallback) return StreamOutcome.ShouldFallback(e.message ?: "有状态请求异常")
                emitEvent(LlmStreamEvent.Error(e.message ?: "网络请求失败"))
            }
            return StreamOutcome.Finished
        }
    }

    internal fun buildRequestBody(request: LlmChatRequest, stateful: Boolean): String {
        val isStatefulContinuation = stateful && !request.previousResponseId.isNullOrBlank()
        val inputMessages = if (isStatefulContinuation) {
            if (request.toolExchanges.isNotEmpty()) {
                emptyList()
            } else {
                val lastAssistantIdx = request.messages.indexOfLast { it.role == MessageRole.ASSISTANT }
                if (lastAssistantIdx >= 0) request.messages.drop(lastAssistantIdx + 1) else request.messages
            }
        } else {
            request.messages
        }

        val payload = buildJsonObject {
            put("model", request.model.id)
            put("stream", true)
            if (isStatefulContinuation) {
                put("previous_response_id", request.previousResponseId)
                put("store", true)
            } else {
                put("store", request.provider.statefulResponses)
            }
            if (request.systemPrompt.isNotBlank()) {
                put("instructions", request.systemPrompt)
            }
            ProtocolJson.resolveEffortValue(request.reasoningEffort, request.model.capabilities)?.let { effort ->
                put("reasoning", buildJsonObject { put("effort", effort) })
            }
            if (request.tools.isNotEmpty()) {
                put(
                    "tools",
                    buildJsonArray {
                        for (tool in request.tools) {
                            val paramsObj = ProtocolJson.parseToolParametersJson(tool.parametersJson, json)
                            add(
                                buildJsonObject {
                                    put("type", "function")
                                    put("name", tool.name)
                                    put("description", tool.description)
                                    put("parameters", paramsObj)
                                }
                            )
                        }
                    }
                )
            }
            put("input", buildInputJson(inputMessages, request, isStatefulContinuation))
        }
        return json.encodeToString(JsonObject.serializer(), payload)
    }

    private fun buildInputJson(
        messages: List<ChatMessage>,
        request: LlmChatRequest,
        statefulContinuation: Boolean,
    ): JsonArray = buildJsonArray {
        val supportsVision = request.model.capabilities.supportsVision
        for (message in messages) {
            if (message.role == MessageRole.ASSISTANT) {
                val history = decomposeAssistantMessageForProtocol(
                    blocks = message.blocks,
                    includeImages = supportsVision,
                    imageResolver = request.toolImageResolver,
                )
                for (exchange in history.toolExchanges) {
                    appendToolExchange(exchange, supportsVision, includeCalls = true)
                }
                if (history.trailingText.isNotEmpty()) {
                    add(
                        buildJsonObject {
                            put("role", "assistant")
                            put(
                                "content",
                                buildJsonArray {
                                    add(
                                        buildJsonObject {
                                            put("type", "output_text")
                                            put("text", history.trailingText)
                                        }
                                    )
                                }
                            )
                        }
                    )
                }
                continue
            }

            val role = when (message.role) {
                MessageRole.SYSTEM -> "developer"
                MessageRole.USER -> "user"
                MessageRole.ASSISTANT -> error("Handled above")
            }
            val resolved = ProtocolJson.resolveUserMessageParts(message, request)
            val text = resolved.combinedText
            val resolvedImageUrls = resolved.imageDataUrls

            if (text.isNotEmpty() || resolvedImageUrls.isNotEmpty()) {
                add(
                    buildJsonObject {
                        put("role", role)
                        put(
                            "content",
                            buildJsonArray {
                                if (text.isNotEmpty()) {
                                    add(
                                        buildJsonObject {
                                            put("type", "input_text")
                                            put("text", text)
                                        }
                                    )
                                }
                                for (dataUrl in resolvedImageUrls) {
                                    add(
                                        buildJsonObject {
                                            put("type", "input_image")
                                            put("image_url", dataUrl)
                                        }
                                    )
                                }
                            }
                        )
                    }
                )
            }
        }
        val exchangesToSend = if (statefulContinuation && request.toolExchanges.isNotEmpty()) {
            listOf(request.toolExchanges.last())
        } else {
            request.toolExchanges
        }
        for (exchange in exchangesToSend) {
            appendToolExchange(exchange, supportsVision, includeCalls = !statefulContinuation)
        }
    }

    private fun JsonArrayBuilder.appendToolExchange(
        exchange: ToolLoopExchange,
        supportsVision: Boolean,
        includeCalls: Boolean,
    ) {
        if (includeCalls) {
            if (exchange.assistantText.isNotEmpty()) {
                add(
                    buildJsonObject {
                        put("role", "assistant")
                        put(
                            "content",
                            buildJsonArray {
                                add(
                                    buildJsonObject {
                                        put("type", "output_text")
                                        put("text", exchange.assistantText)
                                    }
                                )
                            }
                        )
                    }
                )
            }
            for (call in exchange.calls) {
                add(
                    buildJsonObject {
                        put("type", "function_call")
                        put("call_id", call.id)
                        put("name", call.name)
                        put("arguments", call.arguments.ifBlank { "{}" })
                    }
                )
            }
        }
        for (result in exchange.results) {
            add(
                buildJsonObject {
                    put("type", "function_call_output")
                    put("call_id", result.callId)
                    put("output", result.output)
                }
            )
        }
        if (supportsVision) {
            val attachedImages = exchange.results.flatMap { r ->
                r.images.map { img -> r.callId to img }
            }
            if (attachedImages.isNotEmpty()) {
                add(
                    buildJsonObject {
                        put("role", "user")
                        put(
                            "content",
                            buildJsonArray {
                                if (attachedImages.size == 1) {
                                    add(
                                        buildJsonObject {
                                            put("type", "input_text")
                                            val label = attachedImages.first().second.sourceLabel.trim()
                                            val note = if (label.isNotEmpty()) {
                                                "Attached image(s) from tool call(s) ($label):"
                                            } else {
                                                "Attached image(s) from tool call(s):"
                                            }
                                            put("text", note)
                                        }
                                    )
                                    val img = attachedImages.first().second
                                    add(
                                        buildJsonObject {
                                            put("type", "input_image")
                                            put("image_url", img.dataUrl)
                                            if (img.detail in setOf("low", "high")) {
                                                put("detail", img.detail)
                                            }
                                        }
                                    )
                                } else {
                                    add(
                                        buildJsonObject {
                                            put("type", "input_text")
                                            put("text", "Attached ${attachedImages.size} images from tool call(s):")
                                        }
                                    )
                                    attachedImages.forEachIndexed { idx, (_, img) ->
                                        val label = img.sourceLabel.trim()
                                        if (label.isNotEmpty()) {
                                            add(
                                                buildJsonObject {
                                                    put("type", "input_text")
                                                    put("text", "[${idx + 1}/${attachedImages.size}] $label")
                                                }
                                            )
                                        }
                                        add(
                                            buildJsonObject {
                                                put("type", "input_image")
                                                put("image_url", img.dataUrl)
                                                if (img.detail in setOf("low", "high")) {
                                                    put("detail", img.detail)
                                                }
                                            }
                                        )
                                    }
                                }
                            }
                        )
                    }
                )
            }
        }
    }

    internal fun parseSseEvent(
        eventName: String?,
        data: String,
        itemIdToCallId: MutableMap<String, String> = mutableMapOf(),
    ): List<LlmStreamEvent> {
        val root = CoreJson.parseObjectOrNull(data, json) ?: return emptyList()
        val type = eventName?.takeIf { it.isNotBlank() }
            ?: root.str("type")
            ?: return emptyList()

        return when (type) {
            "response.created" -> {
                val id = root["response"].asObjectOrNull()?.str("id")
                if (!id.isNullOrBlank()) listOf(LlmStreamEvent.ResponseStarted(id)) else emptyList()
            }

            "response.output_text.delta" -> {
                val delta = root.str("delta")
                if (!delta.isNullOrEmpty()) listOf(LlmStreamEvent.TextDelta(delta)) else emptyList()
            }

            "response.reasoning_summary_text.delta",
            "response.reasoning_text.delta",
            -> {
                val delta = root.str("delta")
                if (!delta.isNullOrEmpty()) listOf(LlmStreamEvent.ReasoningDelta(delta)) else emptyList()
            }

            "response.output_item.added" -> {
                val item = root["item"].asObjectOrNull() ?: return emptyList()
                val itemType = item.str("type")
                val itemId = item.str("id")
                if (itemType == "function_call" || itemType == "web_search_call") {
                    val callId = item.str("call_id") ?: itemId ?: return emptyList()
                    if (itemId != null) itemIdToCallId[itemId] = callId
                    val name = item.str("name") ?: itemType
                    listOf(LlmStreamEvent.ToolCallDelta(id = callId, name = name, status = ToolCallStatus.RUNNING))
                } else {
                    emptyList()
                }
            }

            "response.function_call_arguments.delta" -> {
                val itemId = root.str("item_id") ?: return emptyList()
                val callId = itemIdToCallId[itemId] ?: itemId
                val delta = root.str("delta").orEmpty()
                listOf(LlmStreamEvent.ToolCallDelta(id = callId, argumentsDelta = delta, status = ToolCallStatus.RUNNING))
            }

            "response.output_item.done" -> {
                val item = root["item"].asObjectOrNull() ?: return emptyList()
                val itemType = item.str("type")
                val itemId = item.str("id")
                if (itemType == "function_call" || itemType == "web_search_call") {
                    val callId = item.str("call_id")
                        ?: (itemId?.let { itemIdToCallId[it] })
                        ?: itemId
                        ?: return emptyList()
                    val name = item.str("name") ?: itemType
                    listOf(LlmStreamEvent.ToolCallDelta(id = callId, name = name, status = ToolCallStatus.DONE))
                } else {
                    emptyList()
                }
            }

            "response.completed" -> {
                val resp = root["response"].asObjectOrNull()
                val id = resp?.str("id")
                val status = resp?.str("status")
                val out = ArrayList<LlmStreamEvent>()
                resp?.get("usage").asObjectOrNull()?.let { usageObj ->
                    val input = usageObj.int("input_tokens")
                    val output = usageObj.int("output_tokens")
                    val total = usageObj.int("total_tokens")
                    val inputDetails = usageObj["input_tokens_details"].asObjectOrNull()
                    val outputDetails = usageObj["output_tokens_details"].asObjectOrNull()
                    val reasoning = outputDetails?.int("reasoning_tokens")
                    val cachedInput = inputDetails?.int("cached_tokens")
                    val extras = linkedMapOf<String, Int>()
                    ProtocolJson.collectIntDetails(inputDetails, setOf("cached_tokens"), extras)
                    ProtocolJson.collectIntDetails(outputDetails, setOf("reasoning_tokens"), extras)
                    val usage = TokenUsage(
                        inputTokens = input,
                        outputTokens = output,
                        reasoningTokens = reasoning,
                        totalTokens = total,
                        cachedInputTokens = cachedInput,
                        extraDetails = extras,
                    )
                    if (usage.hasAnyValue) out.add(LlmStreamEvent.UsageReported(usage))
                }
                out.add(LlmStreamEvent.Completed(finishReason = status, responseId = id))
                out
            }

            "response.failed" -> {
                val err = root["response"].asObjectOrNull()?.get("error")
                val msg = err?.extractMessage() ?: "Responses 请求失败"
                listOf(LlmStreamEvent.Error(message = msg, rawBody = data.take(1000)))
            }

            "error" -> {
                val msg = root["error"]?.extractMessage()
                    ?: root.str("message")
                    ?: "Responses 返回错误"
                listOf(LlmStreamEvent.Error(message = msg, rawBody = data.take(1000)))
            }

            else -> emptyList()
        }
    }
}
