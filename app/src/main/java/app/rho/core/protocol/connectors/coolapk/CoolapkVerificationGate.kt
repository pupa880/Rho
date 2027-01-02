package app.rho.core.protocol.connectors.coolapk

import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import app.rho.core.protocol.cli.HeadlessBackgroundExecution
import app.rho.core.protocol.cli.VerificationWaitBudget

/** Hold failed reads until verification finishes; concurrent readers share one prompt and result. */
class CoolapkVerificationGate(
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val cooldownMs: Long = 5 * 60_000L,
    private val timeoutMs: Long = 10 * 60_000L,
) {
    private class Pending(val result: CompletableDeferred<Boolean> = CompletableDeferred(), var readers: Int = 0)
    private val lock = Any()
    private val _requested = MutableStateFlow(false)
    val requested = _requested.asStateFlow()
    private var pending: Pending? = null
    private var declinedAt: Long? = null
    private var verifying = false

    suspend fun awaitVerification(): Boolean {
        if (coroutineContext[HeadlessBackgroundExecution] != null) return false
        val request = synchronized(lock) {
            if (pending == null && !verifying && declinedAt?.let { clockMs() - it < cooldownMs } == true) return false
            (pending ?: Pending().also { pending = it; _requested.value = !verifying }).also { it.readers++ }
        }
        return try {
            val wait: suspend () -> Boolean = { withTimeoutOrNull(timeoutMs) { request.result.await() } ?: false }
            coroutineContext[VerificationWaitBudget]?.waitForUser(wait) ?: wait()
        } finally {
            synchronized(lock) {
                request.readers--
                if (pending === request && request.readers == 0) {
                    pending = null
                    _requested.value = false
                }
            }
        }
    }

    fun begin() = synchronized(lock) { verifying = true; _requested.value = false }
    fun dismiss() = resolve(false)
    fun succeed() = resolve(true)
    fun finish() {
        synchronized(lock) { verifying = false }
        resolve(false)
    }

    private fun resolve(success: Boolean) {
        val result = synchronized(lock) {
            if (!success) declinedAt = clockMs()
            _requested.value = false
            pending?.result.also { pending = null }
        }
        result?.complete(success)
    }
}
