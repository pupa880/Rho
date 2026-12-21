package app.rho.core.protocol

import app.rho.core.model.ChatMessage
import app.rho.core.model.MessageRole
import app.rho.core.model.Modality
import app.rho.core.model.ReasoningEffort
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
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

class OpenAiChatAdapter(
    private val httpClient: OkHttpClient,
    private val json: Json = DefaultJson,
) : LlmProtocolAdapter {

    override fun streamChat(request: LlmChatRequest): Flow<LlmStreamEvent> = flow {
        val url = UrlNormalizer.buildEndpointUrl(request.provider.baseUrl, "chat/completions")
        val headers = HeaderBuilder.build(
            provider = request.provider,
            defaultUserAgent = request.defaultUserAgent,
            acceptEventStream = true,
        )

        // Try with stream_options.include_usage=true first; some relays reject unknown fields with 400.
        val firstPayload = buildRequestBody(request, includeUsage = true)
        val firstResult = executeStream(url, headers, firstPayload) { emit(it) }

        if (firstResult is AttemptResult.RetryWithoutStreamOptions) {
            val fallbackPayload = buildRequestBody(request, includeUsage = false)
            executeStream(url, headers, fallbackPayload) { emit(it) }
        }
    }.flowOn(Dispatchers.IO)

    private sealed interface AttemptResult {
        data object Done : AttemptResult
        data object RetryWithoutStreamOptions : AttemptResult
    }

    private suspend fun executeStream(
        url: String,
        headers: okhttp3.Headers,
        bodyJson: String,
        emitEvent: suspend (LlmStreamEvent) -> Unit,
    ): AttemptResult {
        val httpRequest = Request.Builder()
            .url(url)
            .headers(headers)
            .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val call = httpClient.newCall(httpRequest)
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    val errorBody = response.body?.string().orEmpty()
                    if (response.code == 400 && errorBody.contains("stream_options", ignoreCase = true)) {
                        return AttemptResult.RetryWithoutStreamOptions
                    }
                    emitEvent(
                        LlmStreamEvent.Error(
                            message = extractErrorMessage(errorBody, response.code),
                            statusCode = response.code,
                            rawBody = errorBody.take(2000),
                        )
                    )
                    return AttemptResult.Done
                }

                val body = response.body ?: run {
                    emitEvent(LlmStreamEvent.Error("响应体为空", response.code))
                    return AttemptResult.Done
                }

                val toolIndexToId = mutableMapOf<Int, String>()
                var finished = false
                var emittedAny = false
                var finishReason: String? = null

                SseReader.readEvents(body.source()) { sse ->
                    val data = sse.data.trim()
                    if (data == "[DONE]") {
                        finished = true
                        return@readEvents false
                    }
                    if (data.isEmpty()) return@readEvents true
                    val events = parseChunk(data, toolIndexToId)
                    for (ev in events) {
                        if (ev is LlmStreamEvent.Completed) {
                            finishReason = ev.finishReason
                        } else {
                            emittedAny = true
                            emitEvent(ev)
                        }
                    }
                    true
                }

                if (finished || emittedAny) {
                    emitEvent(LlmStreamEvent.Completed(finishReason = finishReason))
                }
                return AttemptResult.Done
            }
        } catch (e: Exception) {
            if (!call.isCanceled()) {
                emitEvent(LlmStreamEvent.Error(e.message ?: "网络请求失败"))
            }
            return AttemptResult.Done
        }
    }

    internal fun buildRequestBody(request: LlmChatRequest, includeUsage: Boolean): String {
        val payload = buildJsonObject {
            put("model", request.model.id)
            put("stream", true)
            if (includeUsage) {
                put(
                    "stream_options",
                    buildJsonObject { put("include_usage", true) },
                )
            }
            resolveEffortValue(request.reasoningEffort, request.model.capabilities.reasoningEfforts)?.let { effort ->
                if (request.model.capabilities.supportsReasoning || request.model.capabilities.supportsEffortControl) {
                    put("reasoning_effort", effort)
                }
            }
            put("messages", buildMessagesJson(request))
        }
        return json.encodeToString(JsonObject.serializer(), payload)
    }

    private fun buildMessagesJson(request: LlmChatRequest): JsonArray = buildJsonArray {
        if (request.systemPrompt.isNotBlank()) {
            add(
                buildJsonObject {
                    put("role", "system")
                    put("content", request.systemPrompt)
                }
            )
        }
        for (message in request.messages) {
            val role = when (message.role) {
                MessageRole.SYSTEM -> "system"
                MessageRole.USER -> "user"
                MessageRole.ASSISTANT -> "assistant"
            }
            val text = message.plainText
            val imageAttachments = if (request.model.capabilities.supportsVision) {
                message.attachments.filter { it.modality == Modality.IMAGE }
            } else {
                emptyList()
            }

            if (imageAttachments.isNotEmpty() && message.role == MessageRole.USER) {
                add(
                    buildJsonObject {
                        put("role", role)
                        put(
                            "content",
                            buildJsonArray {
                                if (text.isNotEmpty()) {
                                    add(
                                        buildJsonObject {
                                            put("type", "text")
                                            put("text", text)
                                        }
                                    )
                                }
                                for (att in imageAttachments) {
                                    val dataUrl = request.attachmentDataUrlResolver(att) ?: continue
                                    add(
                                        buildJsonObject {
                                            put("type", "image_url")
                                            put("image_url", buildJsonObject { put("url", dataUrl) })
                                        }
                                    )
                                }
                            }
                        )
                    }
                )
            } else if (text.isNotEmpty() || message.role == MessageRole.ASSISTANT) {
                if (text.isNotEmpty()) {
                    add(
                        buildJsonObject {
                            put("role", role)
                            put("content", text)
                        }
                    )
                }
            }
        }
    }

    internal fun parseChunk(
        data: String,
        toolIndexToId: MutableMap<Int, String> = mutableMapOf(),
    ): List<LlmStreamEvent> {
        val root = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull()
            ?: return emptyList()
        val out = ArrayList<LlmStreamEvent>()

        root["error"]?.let { errElem ->
            val msg = errElem.extractMessage() ?: "上游返回错误"
            out.add(LlmStreamEvent.Error(message = msg, rawBody = data.take(1000)))
            return out
        }

        root["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.let { choice ->
            val delta = choice["delta"]?.jsonObject
            if (delta != null) {
                val reasoning = delta["reasoning_content"]?.jsonPrimitive?.contentOrNull
                    ?: delta["reasoning"]?.jsonPrimitive?.contentOrNull
                if (!reasoning.isNullOrEmpty()) {
                    out.add(LlmStreamEvent.ReasoningDelta(reasoning))
                }

                val content = delta["content"]?.jsonPrimitive?.contentOrNull
                if (!content.isNullOrEmpty()) {
                    out.add(LlmStreamEvent.TextDelta(content))
                }

                delta["tool_calls"]?.jsonArray?.forEach { tcElem ->
                    val tc = tcElem.jsonObject
                    val index = tc["index"]?.jsonPrimitive?.intOrNull ?: 0
                    val explicitId = tc["id"]?.jsonPrimitive?.contentOrNull
                    val id = explicitId ?: toolIndexToId[index] ?: "tool_$index"
                    toolIndexToId[index] = id

                    val fn = tc["function"]?.jsonObject
                    val name = fn?.get("name")?.jsonPrimitive?.contentOrNull
                    val args = fn?.get("arguments")?.jsonPrimitive?.contentOrNull.orEmpty()
                    out.add(
                        LlmStreamEvent.ToolCallDelta(
                            id = id,
                            name = name,
                            argumentsDelta = args,
                            status = ToolCallStatus.RUNNING,
                        )
                    )
                }
            }

            choice["finish_reason"]?.jsonPrimitive?.contentOrNull?.let { reason ->
                if (reason != "null" && reason.isNotBlank()) {
                    out.add(LlmStreamEvent.Completed(finishReason = reason))
                }
            }
        }

        root["usage"]?.takeIf { it is JsonObject }?.jsonObject?.let { usageObj ->
            val input = usageObj["prompt_tokens"]?.jsonPrimitive?.intOrNull
            val output = usageObj["completion_tokens"]?.jsonPrimitive?.intOrNull
            val total = usageObj["total_tokens"]?.jsonPrimitive?.intOrNull
            val promptDetails = usageObj["prompt_tokens_details"]?.takeIf { it is JsonObject }?.jsonObject
            val completionDetails = usageObj["completion_tokens_details"]?.takeIf { it is JsonObject }?.jsonObject
            val reasoning = completionDetails?.get("reasoning_tokens")?.jsonPrimitive?.intOrNull
                ?: usageObj["reasoning_tokens"]?.jsonPrimitive?.intOrNull
            val cachedInput = promptDetails?.get("cached_tokens")?.jsonPrimitive?.intOrNull
                ?: usageObj["prompt_cache_hit_tokens"]?.jsonPrimitive?.intOrNull
            val cacheMiss = usageObj["prompt_cache_miss_tokens"]?.jsonPrimitive?.intOrNull
            val extras = linkedMapOf<String, Int>()
            collectIntDetails(promptDetails, setOf("cached_tokens"), extras)
            collectIntDetails(completionDetails, setOf("reasoning_tokens"), extras)
            val usage = TokenUsage(
                inputTokens = input,
                outputTokens = output,
                reasoningTokens = reasoning,
                totalTokens = total,
                cachedInputTokens = cachedInput,
                cacheMissTokens = cacheMiss,
                extraDetails = extras,
            )
            if (usage.hasAnyValue) out.add(LlmStreamEvent.UsageReported(usage))
        }

        return out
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

    companion object {
        internal val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        internal val DefaultJson = Json {
            ignoreUnknownKeys = true
            isLenient = true
            encodeDefaults = false
        }

        internal fun collectIntDetails(
            obj: JsonObject?,
            skipKeys: Set<String>,
            target: MutableMap<String, Int>,
        ) {
            obj?.forEach { (key, value) ->
                if (key in skipKeys) return@forEach
                val intVal = (value as? JsonPrimitive)?.intOrNull ?: return@forEach
                if (intVal > 0) target[key] = intVal
            }
        }

        internal fun resolveEffortValue(effort: ReasoningEffort, supportedEfforts: List<String>): String? {
            if (effort == ReasoningEffort.AUTO) return null
            if (effort == ReasoningEffort.MAX) {
                return when {
                    "max" in supportedEfforts -> "max"
                    "xhigh" in supportedEfforts -> "xhigh"
                    else -> "max"
                }
            }
            return effort.apiValue
        }
    }
}
