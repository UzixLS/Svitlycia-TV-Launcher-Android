package org.quiettv.launcher.player

import org.junit.Assert.*
import org.junit.Test

class MovieLengthTest {
    @Test fun ignoresOrdinaryCuesUnknownSizeAndLargeTails() {
        assertNull(tailCandidate(70_000_000, 900_000_000, 898_000_000, 69_000_000))
        assertNull(tailCandidate(0, 900_000_000, 700_000_000, 5))
        assertNull(tailCandidate(80_000_000, 900_000_000, 800_000_000, 2_000_000))
        assertNull(tailCandidate(80_000_000, 900_000_000, -1, 79_000_000))
        assertNotNull(tailCandidate(80_000_000, 900_000_000, 800_000_000, 79_000_000))
    }

    @Test fun respectsEverySelectedStreamAndKeepsLongerSound() {
        val ends = TrackEnds(100_000, mapOf("2" to 99_000, "3" to 138_000))
        assertEquals(100_000L, selectedDuration(150_000L, ends, true, "2"))
        assertEquals(138_000L, selectedDuration(150_000L, ends, true, "3"))
        assertEquals(138_000L, selectedDuration(150_000L, ends, true, "0:3"))
        assertEquals(100_000L, selectedDuration(150_000L, ends, false, null))
        assertEquals(150_000L, selectedDuration(150_000L, ends, true, null))
        assertEquals(150_000L, selectedDuration(150_000L, ends, true, "4"))
        assertEquals(150_000L, selectedDuration(150_000L, null, true, "2"))
        assertEquals(145_000L, selectedDuration(145_000L, ends, true, "3"))
    }
}
