package app.rho.core.protocol.connectors.device

import app.rho.core.model.AgentBackgroundScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.util.ArrayDeque
import java.util.UUID
import kotlin.coroutines.coroutineContext
import app.rho.core.protocol.cli.HeadlessBackgroundExecution
import app.rho.core.protocol.cli.VerificationWaitBudget
sealed interface DevicePendingPrompt {
    val id: String

    data class ActionApproval(
        override val id: String,
        val title: String,
        val summary: String,
        val details: List<Pair<String, String>> = emptyList(),
        val confirmLabel: String = "允许执行",
        val isDestructive: Boolean = false,
        /** Non-null scope ID for foreground actions that support user opt-in "always allow". */
        val approvalScope: String? = null,
    ) : DevicePendingPrompt

    data class PermissionRequest(
        override val id: String,
        val permissions: List<DeviceOsPermission>,
        val reason: String,
    ) : DevicePendingPrompt
}

/**
 * Serialized user-interaction gate for device connector operations.
 * Holds tool calls while waiting for user approval or Android runtime permission grant.
 * Integrates with [VerificationWaitBudget] so `run_js` timeouts exclude human wait time.
 */
class DeviceInteractionGate(
    private val timeoutMs: Long = 5 * 60_000L,
    private val isScopeAutoApproved: (String) -> Boolean = { false },
    private val onScopeAutoApproved: (String) -> Unit = {},
) {
    private class Entry(
        val prompt: DevicePendingPrompt,
        val result: CompletableDeferred<Boolean> = CompletableDeferred(),
    )

    private val lock = Any()
    private val queue = ArrayDeque<Entry>()
    private val _currentPrompt = MutableStateFlow<DevicePendingPrompt?>(null)
    val currentPrompt: StateFlow<DevicePendingPrompt?> = _currentPrompt.asStateFlow()

    suspend fun requestActionApproval(
        title: String,
        summary: String,
        details: List<Pair<String, String>> = emptyList(),
        confirmLabel: String = "允许执行",
        isDestructive: Boolean = false,
        backgroundScope: AgentBackgroundScope? = null,
        approvalScope: String? = null,
    ): Boolean {
        val headless = coroutineContext[HeadlessBackgroundExecution]
        if (headless == null && approvalScope != null && isScopeAutoApproved(approvalScope)) {
            return true
        }
        return enqueue(
            prompt = DevicePendingPrompt.ActionApproval(
                id = UUID.randomUUID().toString(),
                title = title,
                summary = summary,
                details = details,
                confirmLabel = confirmLabel,
                isDestructive = isDestructive,
                approvalScope = approvalScope,
            ),
            backgroundScope = backgroundScope,
        )
    }

    suspend fun requestPermission(
        permissions: List<DeviceOsPermission>,
        reason: String,
    ): Boolean {
        if (permissions.isEmpty()) return true
        return enqueue(
            DevicePendingPrompt.PermissionRequest(
                id = UUID.randomUUID().toString(),
                permissions = permissions.distinct(),
                reason = reason,
            )
        )
    }

    fun resolve(promptId: String, accepted: Boolean, alwaysAllow: Boolean = false) {
        val target: Entry?
        synchronized(lock) {
            val head = queue.peekFirst()
            if (head != null && head.prompt.id == promptId) {
                target = queue.removeFirst()
                _currentPrompt.value = queue.peekFirst()?.prompt
            } else {
                target = queue.firstOrNull { it.prompt.id == promptId }?.also { queue.remove(it) }
            }
        }
        val approval = target?.prompt as? DevicePendingPrompt.ActionApproval
        if (accepted && alwaysAllow && approval != null && approval.approvalScope != null) {
            onScopeAutoApproved(approval.approvalScope)
        }
        target?.result?.complete(accepted)
    }

    private suspend fun enqueue(
        prompt: DevicePendingPrompt,
        backgroundScope: AgentBackgroundScope? = null,
    ): Boolean {
        val headless = coroutineContext[HeadlessBackgroundExecution]
        if (headless != null) {
            return backgroundScope != null && headless.tryConsumeQuota(backgroundScope)
        }
        val entry = Entry(prompt)
        synchronized(lock) {
            queue.addLast(entry)
            if (queue.size == 1) {
                _currentPrompt.value = prompt
            }
        }
        return try {
            val wait: suspend () -> Boolean = {
                withTimeoutOrNull(timeoutMs) { entry.result.await() } ?: false
            }
            coroutineContext[VerificationWaitBudget]?.waitForUser(wait) ?: wait()
        } finally {
            synchronized(lock) {
                val removed = queue.remove(entry)
                if (removed) {
                    _currentPrompt.value = queue.peekFirst()?.prompt
                }
            }
        }
    }
}
