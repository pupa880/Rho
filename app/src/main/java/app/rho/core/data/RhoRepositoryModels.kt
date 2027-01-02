package app.rho.core.data

import app.rho.core.model.TokenUsage
import app.rho.core.model.ToolDefinition
import app.rho.core.model.ToolImageRef
import app.rho.core.protocol.llm.AttachmentDataUrlResolver
import app.rho.core.protocol.llm.AttachmentTextResolver
import app.rho.core.protocol.llm.ToolCallExecutionResult
import app.rho.core.protocol.llm.ToolImageResolver
import app.rho.core.protocol.llm.ToolLoopExchange
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

data class ModelTestResult(
    val modelId: String,
    val replyPreview: String,
    val durationMs: Long,
    val usage: TokenUsage? = null,
    val fellBackToStateless: Boolean = false,
)

data class ExecutedToolResult(
    val protocolResult: ToolCallExecutionResult,
    val isError: Boolean,
    val displayResult: String,
    val persistedImages: List<ToolImageRef> = emptyList(),
)

data class InjectedSystemPromptSection(
    val id: String,
    val title: String,
    val sourceHint: String,
    val enabled: Boolean,
    val content: String,
    val locked: Boolean = false,
)

data class StreamReplyOptions(
    val attachmentDataUrlResolver: AttachmentDataUrlResolver = { null },
    val attachmentTextResolver: AttachmentTextResolver = { null },
    val toolImageResolver: ToolImageResolver? = null,
    val tools: List<ToolDefinition> = emptyList(),
    val toolExchanges: List<ToolLoopExchange> = emptyList(),
    val systemPromptOverride: String? = null,
    val systemPromptFingerprint: String? = null,
    val previousResponseIdOverride: String? = null,
    val forceStateless: Boolean = false,
    val workspaceEnabled: Boolean = false,
    val readImageEnabled: Boolean = false,
)

internal fun shortHash(input: String): String {
    val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
    val sb = StringBuilder(16)
    for (i in 0 until minOf(8, bytes.size)) {
        val b = bytes[i].toInt() and 0xFF
        sb.append("0123456789abcdef"[b ushr 4])
        sb.append("0123456789abcdef"[b and 0xF])
    }
    return sb.toString()
}

/**
 * Serialized async persistence scheduler shared across repository coordinators.
 * When [persistDispatcher] is null (e.g. unit tests), writes execute synchronously inline.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class PersistenceScheduler(
    persistDispatcher: CoroutineDispatcher?,
) {
    private val serializedDispatcher: CoroutineDispatcher? = persistDispatcher?.limitedParallelism(1)
    private val persistScope: CoroutineScope? = serializedDispatcher?.let { CoroutineScope(SupervisorJob() + it) }

    fun schedule(pendingFlag: AtomicBoolean, writeAction: () -> Unit) {
        val scope = persistScope
        if (scope == null) {
            writeAction()
            return
        }
        if (pendingFlag.compareAndSet(false, true)) {
            scope.launch {
                pendingFlag.set(false)
                writeAction()
            }
        }
    }

    fun runOrLaunch(action: () -> Unit) {
        val scope = persistScope
        if (scope != null) {
            scope.launch { action() }
        } else {
            action()
        }
    }

    fun launchSuspendIo(action: suspend CoroutineScope.() -> Unit) {
        val scope = persistScope
        if (scope != null) {
            scope.launch(block = action)
        } else {
            CoroutineScope(Dispatchers.IO).launch(block = action)
        }
    }

    suspend fun flush(beforeFlush: () -> Unit) {
        beforeFlush()
        val dispatcher = serializedDispatcher ?: return
        withContext(dispatcher) { }
    }
}
