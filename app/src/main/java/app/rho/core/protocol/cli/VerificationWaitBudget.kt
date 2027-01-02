package app.rho.core.protocol.cli

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal class ScriptExecutionTimeout : Exception("Script execution timed out")

/** Exclude only explicit human interaction from a script's time budget, including overlapping readers. */
internal class VerificationWaitBudget(
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<VerificationWaitBudget>
    private val lock = Any()
    private var readers = 0
    private var waitStartedAt = 0L
    private var waitedMs = 0L

    suspend fun <T> waitForUser(block: suspend () -> T): T {
        synchronized(lock) { if (readers++ == 0) waitStartedAt = clockMs() }
        return try { block() } finally {
            synchronized(lock) { if (--readers == 0) waitedMs += clockMs() - waitStartedAt }
        }
    }

    private fun totalWaitMs(): Long = synchronized(lock) {
        waitedMs + if (readers > 0) clockMs() - waitStartedAt else 0L
    }

    suspend fun <T> run(timeoutMs: Long, block: suspend () -> T): T = coroutineScope {
        val startedAt = clockMs()
        val initialWait = totalWaitMs()
        val watchdog = launch {
            while (true) {
                val remaining = timeoutMs - (clockMs() - startedAt - (totalWaitMs() - initialWait))
                if (remaining <= 0) throw ScriptExecutionTimeout()
                delay(remaining.coerceAtMost(100))
            }
        }
        try { block() } finally { watchdog.cancel() }
    }
}
