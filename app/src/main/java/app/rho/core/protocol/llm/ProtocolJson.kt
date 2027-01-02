package app.rho.core.protocol.llm

import app.rho.core.model.ChatMessage
import app.rho.core.model.CoreJson
import app.rho.core.model.MessageRole
import app.rho.core.model.Modality
import app.rho.core.model.ModelCapabilities
import app.rho.core.model.ReasoningEffort
import app.rho.core.model.asObjectOrNull
import app.rho.core.model.asPrimitiveOrNull
import app.rho.core.model.str
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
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
import app.rho.core.protocol.workspace.WorkspaceFs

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
        val ctx = currentCoroutineContext()
        ctx.ensureActive()
        val finished = AtomicBoolean(false)
        val cancelWatcher = CoroutineScope(ctx).launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                if (!finished.get()) {
                    try {
                        call.cancel()
                    } catch (_: Throwable) {
                    }
                }
            }
        }
        return try {
            call.execute().use(block)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            ctx.ensureActive()
            throw t
        } finally {
            finished.set(true)
            cancelWatcher.cancel()
        }
    }

    /** Like [runCatching], but rethrows [CancellationException] so structured concurrency is preserved. */
    inline fun <T> cancellableRunCatching(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Result.failure(t)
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
        val useWorkspaceOnDemand = request.workspaceEnabled
        val imageUrls = ArrayList<String>()
        val extraSections = ArrayList<String>()
        val workspaceLines = ArrayList<String>()

        for (att in message.attachments) {
            val wsPath = att.workspacePath?.takeIf { it.isNotBlank() }
            if (useWorkspaceOnDemand && wsPath != null) {
                workspaceLines.add(formatWorkspaceAttachmentLine(att, wsPath))
                // Safety fallback: if vision model has workspace ON but read_image was manually disabled,
                // keep image inline so the model can still see it while knowing its workspace path.
                if (att.modality == Modality.IMAGE && supportsVision && !request.readImageEnabled) {
                    request.attachmentDataUrlResolver(att)?.let { imageUrls.add(it) }
                }
                continue
            }

            when (att.modality) {
                Modality.IMAGE -> {
                    if (!supportsVision) {
                        extraSections.add("[Image \"${att.displayName}\" omitted: current model does not support image input.]")
                    } else {
                        val url = request.attachmentDataUrlResolver(att)
                        if (url != null) {
                            imageUrls.add(url)
                        } else {
                            extraSections.add("[Image \"${att.displayName}\" could not be read.]")
                        }
                    }
                }

                Modality.FILE -> {
                    val content = request.attachmentTextResolver(att)
                    if (content != null) {
                        extraSections.add(formatTextAttachment(att.displayName, content))
                    } else {
                        val sizePart = att.sizeBytes?.let { ", ${WorkspaceFs.formatHumanSize(it)}" }.orEmpty()
                        extraSections.add("[Attachment \"${att.displayName}\" (${att.mimeType.ifBlank { "application/octet-stream" }}$sizePart) cannot be inlined as text.]")
                    }
                }

                Modality.AUDIO,
                Modality.TEXT,
                -> Unit
            }
        }

        if (workspaceLines.isNotEmpty()) {
            extraSections.add(
                0,
                buildString {
                    appendLine("[Workspace attachments]")
                    for (line in workspaceLines) appendLine(line)
                }.trimEnd(),
            )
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

    private fun formatWorkspaceAttachmentLine(att: app.rho.core.model.Attachment, wsPath: String): String {
        val meta = ArrayList<String>()
        att.mimeType.takeIf { it.isNotBlank() }?.let { meta.add(it) }
        if (att.width != null && att.height != null && att.width > 0 && att.height > 0) {
            meta.add("${att.width}x${att.height}")
        }
        att.durationMs?.takeIf { it > 0L }?.let { ms ->
            val sec = (ms + 500L) / 1000L
            meta.add("${sec}s")
        }
        att.pageCount?.takeIf { it > 0 }?.let { meta.add("$it pages") }
        att.lineCount?.takeIf { it > 0 }?.let { meta.add("$it lines") }
        att.sizeBytes?.let { meta.add(WorkspaceFs.formatHumanSize(it)) }
        val metaSuffix = if (meta.isEmpty()) "" else " (${meta.joinToString(", ")})"
        return "- $wsPath$metaSuffix"
    }

    private fun formatTextAttachment(displayName: String, content: String): String {
        val safeName = displayName.replace("\"", "'").ifBlank { "file.txt" }
        return "<attachment name=\"$safeName\">\n$content\n</attachment>"
    }
}
