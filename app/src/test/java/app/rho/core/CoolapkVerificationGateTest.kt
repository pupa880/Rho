package app.rho.core

import app.rho.core.protocol.CoolapkVerificationGate
import org.junit.Assert.*
import org.junit.Test

class CoolapkVerificationGateTest {
    @Test fun simultaneousFailuresCoalesceAndDecliningHasCooldown() {
        var time = 0L
        val gate = CoolapkVerificationGate({ time }, 1000)
        repeat(5) { gate.request() }
        assertTrue(gate.requested.value)
        gate.dismiss()
        repeat(5) { gate.request() }
        assertFalse(gate.requested.value)
        time = 999; gate.request(); assertFalse(gate.requested.value)
        time = 1000; gate.request(); assertTrue(gate.requested.value)
    }

    @Test fun verificationPageSuppressesPromptsAndBackDoesNotImmediatelyReopenThem() {
        var time = 0L
        val gate = CoolapkVerificationGate({ time }, 1000)
        gate.begin()
        time = 2000; gate.request(); assertFalse(gate.requested.value)
        gate.finish()
        gate.request(); assertTrue(gate.requested.value)
        gate.begin(); gate.finish(); gate.request(); assertFalse(gate.requested.value)
    }
}
