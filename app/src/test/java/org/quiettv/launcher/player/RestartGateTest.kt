package org.quiettv.launcher.player

import org.junit.Assert.*
import org.junit.Test

class RestartGateTest {
    @Test fun anOrdinaryLaunchDoesNotClearHistory() {
        val gate = RestartGate(false) { fail() }
        gate.ready()
        gate.frame()
        assertTrue(gate.canWrite)
    }

    @Test fun failedRetryCannotLeakOldReadyStateIntoAnotherAttempt() {
        var count = 0
        val gate = RestartGate(true) { count++ }
        gate.ready()
        assertFalse(gate.canWrite)
        gate.preparing()
        gate.frame()
        assertFalse(gate.canWrite)
        assertEquals(0, count)
        gate.ready()
        assertTrue(gate.canWrite)
        gate.frame()
        gate.ready()
        assertEquals(1, count)
    }

    @Test fun noSaveOrClearBeforeFirstFrame() {
        var count = 0
        val gate = RestartGate(true) { count++ }
        gate.ready()
        assertFalse(gate.canWrite)
        assertEquals(0, count)
        gate.frame()
        assertTrue(gate.canWrite)
        assertEquals(1, count)
    }
}
