package app.rho.core.protocol

import app.rho.core.model.ChatMessage
import app.rho.core.model.MessageRole
import app.rho.core.model.Modality
import app.rho.core.model.TokenUsage
import app.rho.core.model.ToolCallStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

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
    private val json: Json = OpenAiChatAdapter.DefaultJson,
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
            .post(bodyJson.toRequestBody(OpenAiChatAdapter.JSON_MEDIA_TYPE))
            .build()

        val call = httpClient.newCall(httpRequest)
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    val errorBody = response.body?.string().orEmpty()
                    val message = extractErrorMessage(errorBody, response.code)
                    if (allowFallback) {
                        return StreamOutcome.ShouldFallback("HTTP ${response.code}: $message")
                    }
                    emitEvent(
                        LlmStreamEvent.Error(
                            message = message,
                            statusCode = response.code,
                            rawBody = errorBody.take(2000),
                        )
                    )
                    return StreamOutcome.Finished
                }

                val body = response.body ?: run {
                    if (allowFallback) return StreamOutcome.ShouldFallback("响应体为空")
                    emitEvent(LlmStreamEvent.Error("响应体为空", response.code))
                    return StreamOutcome.Finished
                }

                val itemIdToCallId = mutableMapOf<String, String>()
                var emittedVisibleContent = false
                var completedEvent: LlmStreamEvent.Completed? = null
                var errorEvent: LlmStreamEvent.Error? = null
                var shouldFallback = false

                SseReader.readEvents(body.source()) { sse ->
                    val data = sse.data.trim()
                    if (data == "[DONE]") return@readEvents false
                    if (data.isEmpty()) return@readEvents true

                    val parsed = parseSseEvent(sse.event, data, itemIdToCallId)
                    for (ev in parsed) {
                        when (ev) {
                            is LlmStreamEvent.TextDelta,
                            is LlmStreamEvent.ReasoningDelta,
                            is LlmStreamEvent.ToolCallDelta,
                            -> {
                                emittedVisibleContent = true
                                emitEvent(ev)
                            }

                            is LlmStreamEvent.Completed -> completedEvent = ev
                            is LlmStreamEvent.Error -> {
                                errorEvent = ev
                                if (!emittedVisibleContent && allowFallback) {
                                    shouldFallback = true
                                }
                            }

                            else -> emitEvent(ev)
                        }
                    }
                    errorEvent == null
                }

                if (shouldFallback) {
                    return StreamOutcome.ShouldFallback(errorEvent?.message ?: "有状态请求返回错误")
                }

                val err = errorEvent
                if (err != null) {
                    emitEvent(err)
                } else if (completedEvent != null || emittedVisibleContent) {
                    emitEvent(completedEvent ?: LlmStreamEvent.Completed())
                }
                return StreamOutcome.Finished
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
        val inputMessages = if (stateful) {
            val lastAssistantIdx = request.messages.indexOfLast { it.role == MessageRole.ASSISTANT }
            if (lastAssistantIdx >= 0) request.messages.drop(lastAssistantIdx + 1) else request.messages
        } else {
            request.messages
        }

        val payload = buildJsonObject {
            put("model", request.model.id)
            put("stream", true)
            if (stateful && !request.previousResponseId.isNullOrBlank()) {
                put("previous_response_id", request.previousResponseId)
                put("store", true)
            } else {
                put("store", request.provider.statefulResponses)
            }
            if (request.systemPrompt.isNotBlank()) {
                put("instructions", request.systemPrompt)
            }
            OpenAiChatAdapter.resolveEffortValue(request.reasoningEffort, request.model.capabilities.reasoningEfforts)?.let { effort ->
                if (request.model.capabilities.supportsReasoning || request.model.capabilities.supportsEffortControl) {
                    put("reasoning", buildJsonObject { put("effort", effort) })
                }
            }
            put("input", buildInputJson(inputMessages, request))
        }
        return json.encodeToString(JsonObject.serializer(), payload)
    }

    private fun buildInputJson(messages: List<ChatMessage>, request: LlmChatRequest): JsonArray = buildJsonArray {
        for (message in messages) {
            val role = when (message.role) {
                MessageRole.SYSTEM -> "developer"
                MessageRole.USER -> "user"
                MessageRole.ASSISTANT -> "assistant"
            }
            val text = message.plainText
            val images = if (request.model.capabilities.supportsVision && message.role == MessageRole.USER) {
                message.attachments.filter { it.modality == Modality.IMAGE }
            } else {
                emptyList()
            }

            if (message.role == MessageRole.ASSISTANT) {
                if (text.isNotEmpty()) {
                    add(
                        buildJsonObject {
                            put("role", "assistant")
                            put(
                                "content",
                                buildJsonArray {
                                    add(
                                        buildJsonObject {
                                            put("type", "output_text")
                                            put("text", text)
                                        }
                                    )
                                }
                            )
                        }
                    )
                }
            } else if (text.isNotEmpty() || images.isNotEmpty()) {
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
                                for (att in images) {
                                    val dataUrl = request.attachmentDataUrlResolver(att) ?: continue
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
    }

    internal fun parseSseEvent(
        eventName: String?,
        data: String,
        itemIdToCallId: MutableMap<String, String> = mutableMapOf(),
    ): List<LlmStreamEvent> {
        val root = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull()
            ?: return emptyList()
        val type = eventName?.takeIf { it.isNotBlank() }
            ?: root["type"]?.jsonPrimitive?.contentOrNull
            ?: return emptyList()

        return when (type) {
            "response.created" -> {
                val id = root["response"]?.jsonObject?.get("id")?.jsonPrimitive?.contentOrNull
                if (!id.isNullOrBlank()) listOf(LlmStreamEvent.ResponseStarted(id)) else emptyList()
            }

            "response.output_text.delta" -> {
                val delta = root["delta"]?.jsonPrimitive?.contentOrNull
                if (!delta.isNullOrEmpty()) listOf(LlmStreamEvent.TextDelta(delta)) else emptyList()
            }

            "response.reasoning_summary_text.delta",
            "response.reasoning_text.delta",
            -> {
                val delta = root["delta"]?.jsonPrimitive?.contentOrNull
                if (!delta.isNullOrEmpty()) listOf(LlmStreamEvent.ReasoningDelta(delta)) else emptyList()
            }

            "response.output_item.added" -> {
                val item = root["item"]?.jsonObject ?: return emptyList()
                val itemType = item["type"]?.jsonPrimitive?.contentOrNull
                val itemId = item["id"]?.jsonPrimitive?.contentOrNull
                if (itemType == "function_call" || itemType == "web_search_call") {
                    val callId = item["call_id"]?.jsonPrimitive?.contentOrNull ?: itemId ?: return emptyList()
                    if (itemId != null) itemIdToCallId[itemId] = callId
                    val name = item["name"]?.jsonPrimitive?.contentOrNull ?: itemType
                    listOf(LlmStreamEvent.ToolCallDelta(id = callId, name = name, status = ToolCallStatus.RUNNING))
                } else {
                    emptyList()
                }
            }

            "response.function_call_arguments.delta" -> {
                val itemId = root["item_id"]?.jsonPrimitive?.contentOrNull ?: return emptyList()
                val callId = itemIdToCallId[itemId] ?: itemId
                val delta = root["delta"]?.jsonPrimitive?.contentOrNull.orEmpty()
                listOf(LlmStreamEvent.ToolCallDelta(id = callId, argumentsDelta = delta, status = ToolCallStatus.RUNNING))
            }

            "response.output_item.done" -> {
                val item = root["item"]?.jsonObject ?: return emptyList()
                val itemType = item["type"]?.jsonPrimitive?.contentOrNull
                val itemId = item["id"]?.jsonPrimitive?.contentOrNull
                if (itemType == "function_call" || itemType == "web_search_call") {
                    val callId = item["call_id"]?.jsonPrimitive?.contentOrNull
                        ?: (itemId?.let { itemIdToCallId[it] })
                        ?: itemId
                        ?: return emptyList()
                    val name = item["name"]?.jsonPrimitive?.contentOrNull ?: itemType
                    listOf(LlmStreamEvent.ToolCallDelta(id = callId, name = name, status = ToolCallStatus.DONE))
                } else {
                    emptyList()
                }
            }

            "response.completed" -> {
                val resp = root["response"]?.jsonObject
                val id = resp?.get("id")?.jsonPrimitive?.contentOrNull
                val status = resp?.get("status")?.jsonPrimitive?.contentOrNull
                val out = ArrayList<LlmStreamEvent>()
                resp?.get("usage")?.takeIf { it is JsonObject }?.jsonObject?.let { usageObj ->
                    val input = usageObj["input_tokens"]?.jsonPrimitive?.intOrNull
                    val output = usageObj["output_tokens"]?.jsonPrimitive?.intOrNull
                    val total = usageObj["total_tokens"]?.jsonPrimitive?.intOrNull
                    val inputDetails = usageObj["input_tokens_details"]?.takeIf { it is JsonObject }?.jsonObject
                    val outputDetails = usageObj["output_tokens_details"]?.takeIf { it is JsonObject }?.jsonObject
                    val reasoning = outputDetails?.get("reasoning_tokens")?.jsonPrimitive?.intOrNull
                    val cachedInput = inputDetails?.get("cached_tokens")?.jsonPrimitive?.intOrNull
                    val extras = linkedMapOf<String, Int>()
                    OpenAiChatAdapter.collectIntDetails(inputDetails, setOf("cached_tokens"), extras)
                    OpenAiChatAdapter.collectIntDetails(outputDetails, setOf("reasoning_tokens"), extras)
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
                val err = root["response"]?.jsonObject?.get("error")
                val msg = err?.extractMessage() ?: "Responses 请求失败"
                listOf(LlmStreamEvent.Error(message = msg, rawBody = data.take(1000)))
            }

            "error" -> {
                val msg = root["error"]?.extractMessage()
                    ?: root["message"]?.jsonPrimitive?.contentOrNull
                    ?: "Responses 返回错误"
                listOf(LlmStreamEvent.Error(message = msg, rawBody = data.take(1000)))
            }

            else -> emptyList()
        }
    }

    private fun extractErrorMessage(body: String, statusCode: Int): String {
        val parsed = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
        val msg = parsed?.get("error")?.extractMessage()
            ?: parsed?.get("message")?.jsonPrimitive?.contentOrNull
        return msg?.takeIf { it.isNotBlank() } ?: "HTTP $statusCode 请求失败"
    }

    private fun JsonElement.extractMessage(): String? = when (this) {
        is JsonObject -> this["message"]?.jsonPrimitive?.contentOrNull
        is JsonPrimitive -> this.contentOrNull
        else -> null
    }
}
