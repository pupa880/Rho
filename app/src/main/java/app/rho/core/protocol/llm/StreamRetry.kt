package app.rho.core.protocol.llm

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * Minimal, bounded exponential-backoff retry for transient upstream errors occurring BEFORE any
 * visible content, reasoning, or tool call has been emitted in the current request round.
 *
 * Never retries 4xx client errors (except 408/429) or failures after partial output has started.
 */
object TransientStreamRetryPolicy {
    const val DEFAULT_MAX_RETRIES: Int = 2
    val DEFAULT_BACKOFF_DELAYS_MS: List<Long> = listOf(1_500L, 4_000L)

    private val RETRYABLE_HTTP_CODES: Set<Int> = setOf(408, 429, 500, 502, 503, 504, 529)

    private val TRANSIENT_MESSAGE_MARKERS: List<String> = listOf(
        "unable to resolve host",
        "unknownhost",
        "failed to connect",
        "network is unreachable",
        "no route to host",
        "connection reset",
        "connection closed",
        "connection abort",
        "broken pipe",
        "unexpected end of stream",
        "eof",
        "sockettimeout",
        "timed out",
        "timeout",
        "handshake",
        "temporarily unavailable",
        "overloaded",
        "rate limit",
        "too many requests",
        "bad gateway",
        "service unavailable",
        "gateway timeout",
        "网络请求失败",
        "连接超时",
        "请求超时",
    )

    fun isTransientError(statusCode: Int?, message: String?): Boolean {
        if (statusCode != null) {
            return statusCode in RETRYABLE_HTTP_CODES
        }
        val lower = message?.lowercase().orEmpty()
        if (lower.isBlank()) return false
        return TRANSIENT_MESSAGE_MARKERS.any { it in lower }
    }

    fun streamWithRetry(
        maxRetries: Int = DEFAULT_MAX_RETRIES,
        backoffDelaysMs: List<Long> = DEFAULT_BACKOFF_DELAYS_MS,
        onRetry: suspend (attempt: Int, maxRetries: Int, delayMs: Long, reason: String) -> Unit = { _, _, _, _ -> },
        streamFactory: () -> Flow<LlmStreamEvent>,
    ): Flow<LlmStreamEvent> = flow {
        val safeMaxRetries = maxRetries.coerceAtLeast(0)
        var attempt = 0
        while (true) {
            var hasEmittedOutput = false
            var retryableError: LlmStreamEvent.Error? = null

            streamFactory().collect { event ->
                when (event) {
                    is LlmStreamEvent.Error -> {
                        if (!hasEmittedOutput &&
                            attempt < safeMaxRetries &&
                            isTransientError(event.statusCode, event.message)
                        ) {
                            retryableError = event
                        } else {
                            emit(event)
                        }
                    }

                    is LlmStreamEvent.TextDelta -> {
                        if (event.text.isNotEmpty()) hasEmittedOutput = true
                        emit(event)
                    }

                    is LlmStreamEvent.ReasoningDelta -> {
                        if (event.text.isNotEmpty()) hasEmittedOutput = true
                        emit(event)
                    }

                    is LlmStreamEvent.ToolCallDelta -> {
                        hasEmittedOutput = true
                        emit(event)
                    }

                    else -> emit(event)
                }
            }

            val err = retryableError ?: break
            val delayMs = backoffDelaysMs.getOrElse(attempt) {
                backoffDelaysMs.lastOrNull() ?: 4_000L
            }.coerceAtLeast(0L)
            attempt++
            onRetry(attempt, safeMaxRetries, delayMs, err.message)
            if (delayMs > 0L) {
                delay(delayMs)
            }
        }
    }
}
