package app.rho.core.protocol.cli

import app.rho.core.model.AgentBackgroundScope
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Coroutine context marker indicating unattended headless background execution (e.g. WorkManager
 * agent tasks). Interactive user-confirmation gates must never suspend; only narrow scopes
 * explicitly pre-authorized on the task (within per-run quotas) are permitted.
 */
class HeadlessBackgroundExecution(
    val allowedScopes: Set<AgentBackgroundScope> = emptySet(),
) : AbstractCoroutineContextElement(Key) {
    private val consumedByScope = ConcurrentHashMap<AgentBackgroundScope, AtomicInteger>()

    fun tryConsumeQuota(scope: AgentBackgroundScope): Boolean {
        if (scope !in allowedScopes) return false
        val counter = consumedByScope.computeIfAbsent(scope) { AtomicInteger(0) }
        while (true) {
            val current = counter.get()
            if (current >= scope.maxPerRun) return false
            if (counter.compareAndSet(current, current + 1)) return true
        }
    }

    companion object Key : CoroutineContext.Key<HeadlessBackgroundExecution> {
        val ReadOnly: HeadlessBackgroundExecution = HeadlessBackgroundExecution(emptySet())
    }
}
