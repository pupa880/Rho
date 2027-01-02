package app.rho.core

import app.rho.core.protocol.connectors.coolapk.CoolapkVerificationGate
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class CoolapkVerificationGateTest {
    @Test fun simultaneousReadersWaitThroughOpeningPageAndResumeTogetherOnlyOnSuccess() = runTest {
        val gate = CoolapkVerificationGate()
        val readers = List(3) { async { gate.awaitVerification() } }
        runCurrent()
        assertTrue(gate.requested.value)
        assertTrue(readers.none { it.isCompleted })
        gate.begin()
        runCurrent()
        assertFalse(gate.requested.value)
        assertTrue(readers.none { it.isCompleted })
        gate.succeed()
        gate.finish() // Navigation disposal cannot replace a successful result.
        readers.forEach { assertTrue(it.await()) }
    }

    @Test fun decliningResumesReadersAndSuppressesRepeatedPromptsUntilCooldown() = runTest {
        var time = 0L
        val gate = CoolapkVerificationGate({ time }, 1000)
        val reader = async { gate.awaitVerification() }
        runCurrent()
        gate.dismiss()
        assertFalse(reader.await())
        repeat(3) { assertFalse(gate.awaitVerification()) }
        assertFalse(gate.requested.value)
        time = 1000
        val next = async { gate.awaitVerification() }
        runCurrent()
        assertTrue(gate.requested.value)
        gate.dismiss()
        assertFalse(next.await())
    }

    @Test fun closingPageEndsWaitAndManuallyOpenedVerificationCanResumeNewReader() = runTest {
        val gate = CoolapkVerificationGate()
        gate.begin()
        val reader = async { gate.awaitVerification() }
        runCurrent()
        assertFalse(gate.requested.value)
        assertFalse(reader.isCompleted)
        gate.finish()
        assertFalse(reader.await())
        gate.begin()
        val next = async { gate.awaitVerification() }
        runCurrent()
        gate.succeed()
        assertTrue(next.await())
        gate.finish()
    }

    @Test fun cancellingOneReaderKeepsOtherReaderWaitingAndCancellingLastRemovesPrompt() = runTest {
        val gate = CoolapkVerificationGate()
        val first = async { gate.awaitVerification() }
        val second = async { gate.awaitVerification() }
        runCurrent()
        first.cancelAndJoin()
        assertTrue(gate.requested.value)
        assertFalse(second.isCompleted)
        second.cancelAndJoin()
        assertFalse(gate.requested.value)
        val next = async { gate.awaitVerification() }
        runCurrent()
        assertTrue(gate.requested.value)
        gate.succeed()
        assertTrue(next.await())
    }

    @Test fun timeoutRemovesPromptAndReturnsWithoutWaitingForever() = runTest {
        val gate = CoolapkVerificationGate(timeoutMs = 1000)
        val reader = async { gate.awaitVerification() }
        runCurrent()
        advanceTimeBy(1000)
        assertFalse(reader.await())
        assertFalse(gate.requested.value)
    }
}
