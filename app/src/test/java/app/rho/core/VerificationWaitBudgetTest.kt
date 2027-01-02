package app.rho.core

import app.rho.core.protocol.cli.ScriptExecutionTimeout
import app.rho.core.protocol.cli.VerificationWaitBudget
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class VerificationWaitBudgetTest {
    @Test fun humanWaitDoesNotConsumeScriptBudgetAndOverlappingWaitsCountOnce() = runTest {
        val budget = VerificationWaitBudget { testScheduler.currentTime }
        val result = budget.run(1000) {
            delay(400)
            val first = async { budget.waitForUser { delay(5000) } }
            val second = async { budget.waitForUser { delay(3000) } }
            first.await(); second.await()
            delay(400)
            "completed"
        }
        assertEquals("completed", result)
        assertEquals(5800, testScheduler.currentTime)
    }

    @Test fun normalScriptStillTimesOutAfterHumanWait() = runTest {
        val budget = VerificationWaitBudget { testScheduler.currentTime }
        try {
            budget.run(1000) {
                delay(400)
                budget.waitForUser { delay(5000) }
                awaitCancellation()
            }
            fail("Expected script timeout")
        } catch (_: ScriptExecutionTimeout) {
            assertEquals(6000, testScheduler.currentTime)
        }
    }
}
