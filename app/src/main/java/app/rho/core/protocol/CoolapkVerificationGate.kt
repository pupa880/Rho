package app.rho.core.protocol

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Coalesce concurrent tool failures and keep declined verification from repeatedly interrupting the user. */
class CoolapkVerificationGate(
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val cooldownMs: Long = 5 * 60_000L,
) {
    private val lock = Any()
    private val _requested = MutableStateFlow(false)
    val requested = _requested.asStateFlow()
    private var lastPromptAt: Long? = null
    private var verifying = false

    fun request() = synchronized(lock) {
        val now = clockMs()
        if (!verifying && !_requested.value && (lastPromptAt == null || now - lastPromptAt!! >= cooldownMs)) {
            lastPromptAt = now
            _requested.value = true
        }
    }
    fun dismiss() = synchronized(lock) { _requested.value = false }
    fun begin() = synchronized(lock) { verifying = true; lastPromptAt = clockMs(); _requested.value = false }
    fun finish() = synchronized(lock) { verifying = false }
}
