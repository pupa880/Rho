package app.rho.core.protocol

import app.rho.core.model.ChatMessage
import app.rho.core.model.CoreJson
import app.rho.core.model.MessageRole
import app.rho.core.model.Modality
import app.rho.core.model.ModelCapabilities
import app.rho.core.model.ReasoningEffort
import app.rho.core.model.asObjectOrNull
import app.rho.core.model.asPrimitiveOrNull
import app.rho.core.model.str
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Response

internal object ProtocolJson {
    val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    fun extractErrorMessage(body: String, statusCode: Int, json: Json = CoreJson.Default): String {
        val parsed = CoreJson.parseObjectOrNull(body, json)
        val msg = parsed?.get("error")?.extractMessage()
            ?: parsed?.str("message")
            ?: parsed?.str("msg")
            ?: parsed?.str("detail")
        return msg?.takeIf { it.isNotBlank() } ?: "HTTP $statusCode 请求失败"
    }

    fun JsonElement.extractMessage(): String? = when (this) {
        is JsonObject -> this.str("message") ?: this.str("msg")
        is JsonPrimitive -> this.contentOrNull
        else -> null
    }

    fun collectIntDetails(
        obj: JsonObject?,
        skipKeys: Set<String>,
        target: MutableMap<String, Int>,
    ) {
        obj?.forEach { (key, value) ->
            if (key in skipKeys) return@forEach
            val intVal = value.asPrimitiveOrNull()?.intOrNull ?: return@forEach
            if (intVal > 0) target[key] = intVal
        }
    }

    fun resolveEffortValue(effort: ReasoningEffort, capabilities: ModelCapabilities): String? {
        if (effort == ReasoningEffort.AUTO) return null
        val effective = capabilities.effectiveDisplayEffort(effort)
        return effective.apiValue
    }

    fun parseToolParametersJson(raw: String, json: Json = CoreJson.Default): JsonElement =
        CoreJson.parseElementOrNull(raw, json) ?: buildJsonObject { put("type", "object") }

    /**
     * Binds an OkHttp [Call] to the current coroutine's cancellation lifecycle while executing [block].
     * Prevents blocked streaming/non-streaming reads from leaking IO threads after coroutine cancellation.
     */
    suspend inline fun <T> executeCancellable(call: Call, block: (Response) -> T): T {
        val handle = currentCoroutineContext().job.invokeOnCompletion { cause ->
            if (cause != null) {
                try {
                    call.cancel()
                } catch (_: Throwable) {
                }
            }
        }
        return try {
            call.execute().use(block)
        } finally {
            handle.dispose()
        }
    }

    fun JsonElement?.safeObject(): JsonObject? = this.asObjectOrNull()

    data class ResolvedUserMessageParts(
        val combinedText: String,
        val imageDataUrls: List<String>,
    )

    fun resolveUserMessageParts(
        message: ChatMessage,
        request: LlmChatRequest,
    ): ResolvedUserMessageParts {
        val baseText = message.plainText
        if (message.role != MessageRole.USER || message.attachments.isEmpty()) {
            return ResolvedUserMessageParts(combinedText = baseText, imageDataUrls = emptyList())
        }

        val supportsVision = request.model.capabilities.supportsVision
        val imageUrls = ArrayList<String>()
        val extraSections = ArrayList<String>()

        for (att in message.attachments) {
            when (att.modality) {
                Modality.IMAGE -> {
                    if (!supportsVision) {
                        extraSections.add("[图片「${att.displayName}」因当前模型不支持图片输入，未发送图片内容]")
                    } else {
                        val url = request.attachmentDataUrlResolver(att)
                        if (url != null) {
                            imageUrls.add(url)
                        } else {
                            extraSections.add("[图片「${att.displayName}」无法读取，未附带图片内容]")
                        }
                    }
                }

                Modality.FILE -> {
                    val content = request.attachmentTextResolver(att)
                    if (content != null) {
                        extraSections.add(formatTextAttachment(att.displayName, content))
                    } else {
                        extraSections.add("[附件「${att.displayName}」无法读取，未附带文件内容]")
                    }
                }

                Modality.AUDIO,
                Modality.TEXT,
                -> Unit
            }
        }

        val combinedText = buildList {
            if (baseText.isNotEmpty()) add(baseText)
            addAll(extraSections)
        }.joinToString("\n\n")

        return ResolvedUserMessageParts(
            combinedText = combinedText,
            imageDataUrls = imageUrls,
        )
    }

    private fun formatTextAttachment(displayName: String, content: String): String {
        val safeName = displayName.replace("\"", "'").ifBlank { "file.txt" }
        return "<attachment name=\"$safeName\">\n$content\n</attachment>"
    }
}
