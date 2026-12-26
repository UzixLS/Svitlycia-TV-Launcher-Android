package org.quiettv.launcher.player

import org.junit.Assert.*
import org.junit.Test

class VideoStallGuardTest {
    private fun VideoStallGuard.poll(
        step: Int, position: Long = step * 250L, queued: Int = 110 + step,
        rendered: Int = 100, skipped: Int = 2, dropped: Int = 1,
        buffered: Long = 2_000, playing: Boolean = true, eligible: Boolean = true,
    ) = sample(step * 250L, position, queued, rendered, skipped, dropped, buffered, playing, eligible)

    @Test fun onlyOnceAfterContinuousInputWithoutAnyOutput() {
        val guard = VideoStallGuard()
        repeat(24) { assertFalse(guard.poll(it)) }
        assertTrue(guard.poll(24))
        repeat(10) { assertFalse(guard.poll(25 + it)) }
        guard.reset()
        repeat(24) { assertFalse(guard.poll(35 + it)) }
        assertTrue(guard.poll(59))
    }

    @Test fun inputProgressAndElapsedTimeAreBothRequired() {
        val slow = VideoStallGuard()
        repeat(40) { assertFalse(slow.poll(it, position = it * 100L)) }
        assertTrue(slow.poll(40, position = 4_000))
        val sparse = VideoStallGuard()
        // Even after eventually queuing six samples a sparse stream is not a stalled decoder.
        repeat(128) { assertFalse(sparse.poll(it, queued = 110 + it / 7)) }
        val refill = VideoStallGuard()
        repeat(24) { assertFalse(refill.poll(it, queued = 110)) }
        assertFalse(refill.poll(24, queued = 140))
        val tail = VideoStallGuard()
        repeat(60) { assertFalse(tail.poll(it, queued = 110 + it.coerceAtMost(12))) }
        val waiting = VideoStallGuard()
        repeat(60) { assertFalse(waiting.poll(it, rendered = 0)) }
    }

    @Test fun anyOutputOrDecoderResetRestartsTheWindow() {
        for (case in 0..3) {
            val guard = VideoStallGuard()
            repeat(24) { assertFalse(guard.poll(it)) }
            fun next(i: Int) = guard.poll(i,
                rendered = if (case == 0) 101 else 100,
                skipped = if (case == 1) 3 else 2,
                dropped = if (case == 2) 2 else 1,
                queued = if (case == 3) i else 110 + i)
            repeat(24) { assertFalse(next(it + 24)) }
            assertTrue(next(48))
        }
    }

    @Test fun pauseBufferingOrUnavailableOutputBreakContinuity() {
        for (case in 0..2) {
            val guard = VideoStallGuard()
            repeat(24) { assertFalse(guard.poll(it)) }
            assertFalse(guard.poll(24, playing = case != 0, eligible = case != 1,
                buffered = if (case == 2) 1_999 else 2_000))
            repeat(24) { assertFalse(guard.poll(25 + it)) }
            assertTrue(guard.poll(49))
        }
    }

    @Test fun seekStalledClockAndMissedPollsAreNotEvidence() {
        for (case in 0..3) {
            val guard = VideoStallGuard()
            repeat(24) { assertFalse(guard.poll(it)) }
            when (case) {
                0 -> assertFalse(guard.poll(24, position = 16_000))
                1 -> assertFalse(guard.poll(24, position = 400))
                2 -> assertFalse(guard.poll(38))
                3 -> repeat(48) { assertFalse(guard.poll(24 + it, position = 5_750)) }
            }
        }
    }
}
