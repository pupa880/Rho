package app.rho.core.protocol.llm

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okio.BufferedSource

data class SseEvent(
    val event: String? = null,
    val data: String,
)

/**
 * Minimal spec-compliant SSE reader over an Okio [BufferedSource].
 * Emits each SSE event immediately via a `suspend` callback so tokens stream in real time.
 */
object SseReader {
    suspend fun readEvents(source: BufferedSource, onEvent: suspend (SseEvent) -> Boolean) {
        var currentEvent: String? = null
        val dataLines = ArrayList<String>()

        suspend fun dispatch(): Boolean {
            if (dataLines.isEmpty()) {
                currentEvent = null
                return true
            }
            val payload = dataLines.joinToString("\n")
            val eventType = currentEvent
            currentEvent = null
            dataLines.clear()
            return onEvent(SseEvent(event = eventType, data = payload))
        }

        while (true) {
            currentCoroutineContext().ensureActive()
            val line = source.readUtf8Line() ?: break
            when {
                line.isEmpty() -> {
                    if (!dispatch()) return
                }

                line.startsWith(":") -> {
                    // Comment / keep-alive heartbeat.
                }

                line.startsWith("event:") -> {
                    currentEvent = line.substring(6).removePrefix(" ")
                }

                line.startsWith("data:") -> {
                    dataLines.add(line.substring(5).removePrefix(" "))
                }
            }
        }
        // Flush trailing event if the stream ended without a final blank line.
        dispatch()
    }
}
