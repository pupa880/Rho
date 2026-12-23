package app.rho.core.protocol

import app.rho.core.model.CoreJson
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
}
