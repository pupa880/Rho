package app.rho.core.protocol.llm

import app.rho.core.model.CoreJson
import app.rho.core.model.MessageRole
import app.rho.core.model.ModelCapabilities
import app.rho.core.model.ReasoningEffort
import app.rho.core.model.TokenUsage
import app.rho.core.model.ToolCallStatus
import app.rho.core.model.asArrayOrNull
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
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import app.rho.core.protocol.agent.decomposeAssistantMessageForProtocol
class OpenAiChatAdapter(
    private val httpClient: OkHttpClient,
    private val json: Json = CoreJson.Default,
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
            .post(bodyJson.toRequestBody(ProtocolJson.JSON_MEDIA_TYPE))
            .build()

        val call = httpClient.newCall(httpRequest)
        try {
            return ProtocolJson.executeCancellable(call) { response ->
                if (!response.isSuccessful) {
                    val errorBody = response.body.string()
                    if (response.code == 400 && errorBody.contains("stream_options", ignoreCase = true)) {
                        return@executeCancellable AttemptResult.RetryWithoutStreamOptions
                    }
                    emitEvent(
                        LlmStreamEvent.Error(
                            message = ProtocolJson.extractErrorMessage(errorBody, response.code, json),
                            statusCode = response.code,
                            rawBody = errorBody.take(2000),
                        )
                    )
                    return@executeCancellable AttemptResult.Done
                }

                val body = response.body

                val toolIndexToId = mutableMapOf<Int, String>()
                var finished = false
                var emittedAny = false
                var encounteredError = false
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
                        when (ev) {
                            is LlmStreamEvent.Completed -> finishReason = ev.finishReason
                            is LlmStreamEvent.Error -> {
                                encounteredError = true
                                emitEvent(ev)
                                return@readEvents false
                            }
                            else -> {
                                emittedAny = true
                                emitEvent(ev)
                            }
                        }
                    }
                    true
                }

                if (!encounteredError && (finished || emittedAny)) {
                    emitEvent(LlmStreamEvent.Completed(finishReason = finishReason))
                }
                AttemptResult.Done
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
            ProtocolJson.resolveEffortValue(request.reasoningEffort, request.model.capabilities)?.let { effort ->
                put("reasoning_effort", effort)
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
                                    put(
                                        "function",
                                        buildJsonObject {
                                            put("name", tool.name)
                                            put("description", tool.description)
                                            put("parameters", paramsObj)
                                        }
                                    )
                                }
                            )
                        }
                    }
                )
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
        val supportsVision = request.model.capabilities.supportsVision
        for (message in request.messages) {
            if (message.role == MessageRole.ASSISTANT) {
                val history = decomposeAssistantMessageForProtocol(
                    blocks = message.blocks,
                    includeImages = supportsVision,
                    imageResolver = request.toolImageResolver,
                )
                for (exchange in history.toolExchanges) {
                    appendToolExchange(exchange, supportsVision)
                }
                if (history.trailingText.isNotEmpty()) {
                    add(
                        buildJsonObject {
                            put("role", "assistant")
                            put("content", history.trailingText)
                        }
                    )
                }
                continue
            }

            val role = when (message.role) {
                MessageRole.SYSTEM -> "system"
                MessageRole.USER -> "user"
                MessageRole.ASSISTANT -> error("Handled above")
            }
            val resolved = ProtocolJson.resolveUserMessageParts(message, request)
            val text = resolved.combinedText
            val resolvedImageUrls = resolved.imageDataUrls

            if (resolvedImageUrls.isNotEmpty()) {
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
                                for (dataUrl in resolvedImageUrls) {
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
            } else if (text.isNotEmpty()) {
                add(
                    buildJsonObject {
                        put("role", role)
                        put("content", text)
                    }
                )
            }
        }
        for (exchange in request.toolExchanges) {
            appendToolExchange(exchange, supportsVision)
        }
    }

    private fun JsonArrayBuilder.appendToolExchange(
        exchange: ToolLoopExchange,
        supportsVision: Boolean,
    ) {
        add(
            buildJsonObject {
                put("role", "assistant")
                if (exchange.assistantText.isNotEmpty()) {
                    put("content", exchange.assistantText)
                } else {
                    put("content", JsonNull)
                }
                if (!exchange.reasoningContent.isNullOrEmpty()) {
                    put("reasoning_content", exchange.reasoningContent)
                }
                put(
                    "tool_calls",
                    buildJsonArray {
                        for (call in exchange.calls) {
                            add(
                                buildJsonObject {
                                    put("id", call.id)
                                    put("type", "function")
                                    put(
                                        "function",
                                        buildJsonObject {
                                            put("name", call.name)
                                            put("arguments", call.arguments.ifBlank { "{}" })
                                        }
                                    )
                                }
                            )
                        }
                    }
                )
            }
        )
        for (result in exchange.results) {
            add(
                buildJsonObject {
                    put("role", "tool")
                    put("tool_call_id", result.callId)
                    put("content", result.output)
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
                                            put("type", "text")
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
                                            put("type", "image_url")
                                            put(
                                                "image_url",
                                                buildJsonObject {
                                                    put("url", img.dataUrl)
                                                    if (img.detail in setOf("low", "high")) {
                                                        put("detail", img.detail)
                                                    }
                                                }
                                            )
                                        }
                                    )
                                } else {
                                    add(
                                        buildJsonObject {
                                            put("type", "text")
                                            put("text", "Attached ${attachedImages.size} images from tool call(s):")
                                        }
                                    )
                                    attachedImages.forEachIndexed { idx, (_, img) ->
                                        val label = img.sourceLabel.trim()
                                        if (label.isNotEmpty()) {
                                            add(
                                                buildJsonObject {
                                                    put("type", "text")
                                                    put("text", "[${idx + 1}/${attachedImages.size}] $label")
                                                }
                                            )
                                        }
                                        add(
                                            buildJsonObject {
                                                put("type", "image_url")
                                                put(
                                                    "image_url",
                                                    buildJsonObject {
                                                        put("url", img.dataUrl)
                                                        if (img.detail in setOf("low", "high")) {
                                                            put("detail", img.detail)
                                                        }
                                                    }
                                                )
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

    internal fun parseChunk(
        data: String,
        toolIndexToId: MutableMap<Int, String> = mutableMapOf(),
    ): List<LlmStreamEvent> {
        val root = CoreJson.parseObjectOrNull(data, json) ?: return emptyList()
        val out = ArrayList<LlmStreamEvent>()

        root["error"]?.let { errElem ->
            val msg = errElem.extractMessage() ?: "上游返回错误"
            out.add(LlmStreamEvent.Error(message = msg, rawBody = data.take(1000)))
            return out
        }

        root["choices"].asArrayOrNull()?.firstOrNull().asObjectOrNull()?.let { choice ->
            val delta = choice["delta"].asObjectOrNull()
            if (delta != null) {
                val reasoning = delta.str("reasoning_content") ?: delta.str("reasoning")
                if (!reasoning.isNullOrEmpty()) {
                    out.add(LlmStreamEvent.ReasoningDelta(reasoning))
                }

                val content = delta.str("content")
                if (!content.isNullOrEmpty()) {
                    out.add(LlmStreamEvent.TextDelta(content))
                }

                delta["tool_calls"].asArrayOrNull()?.forEach { tcElem ->
                    val tc = tcElem.asObjectOrNull() ?: return@forEach
                    val index = tc.int("index") ?: 0
                    val explicitId = tc.str("id")
                    val id = explicitId ?: toolIndexToId[index] ?: "tool_$index"
                    toolIndexToId[index] = id

                    val fn = tc["function"].asObjectOrNull()
                    val name = fn?.str("name")
                    val args = fn?.str("arguments").orEmpty()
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

            choice.str("finish_reason")?.let { reason ->
                if (reason != "null" && reason.isNotBlank()) {
                    out.add(LlmStreamEvent.Completed(finishReason = reason))
                }
            }
        }

        root["usage"].asObjectOrNull()?.let { usageObj ->
            val input = usageObj.int("prompt_tokens")
            val output = usageObj.int("completion_tokens")
            val total = usageObj.int("total_tokens")
            val promptDetails = usageObj["prompt_tokens_details"].asObjectOrNull()
            val completionDetails = usageObj["completion_tokens_details"].asObjectOrNull()
            val reasoning = completionDetails?.int("reasoning_tokens") ?: usageObj.int("reasoning_tokens")
            val cachedInput = promptDetails?.int("cached_tokens") ?: usageObj.int("prompt_cache_hit_tokens")
            val cacheMiss = usageObj.int("prompt_cache_miss_tokens")
            val extras = linkedMapOf<String, Int>()
            ProtocolJson.collectIntDetails(promptDetails, setOf("cached_tokens"), extras)
            ProtocolJson.collectIntDetails(completionDetails, setOf("reasoning_tokens"), extras)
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

    companion object {
        internal fun resolveEffortValue(effort: ReasoningEffort, capabilities: ModelCapabilities): String? =
            ProtocolJson.resolveEffortValue(effort, capabilities)
    }
}
