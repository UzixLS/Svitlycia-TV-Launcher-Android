package org.quiettv.launcher.player

import org.junit.Assert.*
import org.junit.Test
import org.quiettv.launcher.data.Kind

class PlaybackRulesTest {
    private val saved = Bookmark(2_000, 1_000, 5_000, 600, 5_000)

    @Test fun shortVideoCanResumeButOnlyBeforeExpiry() {
        assertTrue(saved.canResume(Kind.VIDEO, 1_000 + RESUME_TTL_MS - 1, 5_000, 600, 5_000))
        assertFalse(saved.canResume(Kind.VIDEO, 1_000 + RESUME_TTL_MS, 5_000, 600, 5_000))
        assertFalse(saved.canResume(Kind.VIDEO, 999, 5_000, 600, 5_000))
    }

    @Test fun audioThresholdIsStrict() {
        assertFalse(resumable(Kind.AUDIO, LONG_AUDIO_MS - 1))
        assertFalse(resumable(Kind.AUDIO, LONG_AUDIO_MS))
        assertTrue(resumable(Kind.AUDIO, LONG_AUDIO_MS + 1))
        assertFalse(resumable(Kind.PHOTO, LONG_AUDIO_MS + 1))
        assertFalse(saved.canResume(Kind.AUDIO, 2_000, 5_000, 600, 5_000))
    }

    @Test fun endOrReplacementDiscardsSavedPosition() {
        assertFalse(saved.copy(position = 5_000).canResume(Kind.VIDEO, 2_000, 5_000, 600, 5_000))
        assertFalse(saved.copy(position = 0).canResume(Kind.VIDEO, 2_000, 5_000, 600, 5_000))
        assertFalse(saved.canResume(Kind.VIDEO, 2_000, 5_001, 600, 5_000))
        assertFalse(saved.canResume(Kind.VIDEO, 2_000, 5_000, 601, 5_000))
        assertFalse(saved.canResume(Kind.VIDEO, 2_000, 5_000, 600, 5_001))
    }

    @Test fun advanceOnlyThroughRemainingAudioInFolder() {
        assertEquals(2, nextAfterEnd(Kind.AUDIO, 1, 4))
        assertNull(nextAfterEnd(Kind.AUDIO, 3, 4))
        assertNull(nextAfterEnd(Kind.VIDEO, 0, 4))
        assertNull(nextAfterEnd(Kind.PHOTO, 0, 4))
    }

    @Test fun holdingAnAudioKeyNeverSkipsOnRelease() {
        val key = Press(1, 1, 500, skipOnTap = true)
        assertTrue(key.skipsOnRelease(500 + HOLD_MS - 1))
        assertFalse(key.skipsOnRelease(500 + HOLD_MS))
        assertFalse(key.skipsOnRelease(8_000))
        assertFalse(key.copy(skipOnTap = false).skipsOnRelease(540))
    }

    @Test fun seekAcceleratesSmoothlyAndSymmetricallyFromTheHoldThreshold() {
        val right = Press(1, 1, 90_000, skipOnTap = false)
        val left = right.copy(direction = -1)
        assertEquals(400L, HOLD_MS)
        assertFalse(right.isHold(90_399))
        assertTrue(right.isHold(90_400))
        val steps = (400L..5_600L step 100).map { elapsed ->
            val now = right.startedAt + elapsed
            val forward = right.seekStep(now)
            assertEquals(-forward, left.seekStep(now))
            forward
        }
        assertEquals(10_000L, steps.first())
        assertEquals(120_000L, steps.last())
        assertTrue(steps.zipWithNext().all { (before, after) -> after - before in 0L..5_000L })
        // Halfway through a quadratic ramp the step has gained a quarter of its range.
        assertTrue(right.seekStep(93_000) in 37_000L..38_000L)
        assertTrue(steps.distinct().size > 35)
        assertEquals(120_000L, right.seekStep(9_000_000))
        assertEquals(-120_000L, left.seekStep(9_000_000))
    }

    @Test fun bufferingKeepsOnlyTheNewestDisplayedTargetUntilTheNextFrameOrRelease() {
        val seek = PendingSeek()
        assertEquals(90_000L, seek.move(100_000, -10_000, 120_000, defer = false))
        assertNull(seek.target)
        assertEquals(80_000L, seek.move(90_000, -10_000, 120_000, defer = true))
        assertEquals(68_000L, seek.move(90_000, -12_000, 120_000, defer = true))
        assertEquals(68_000L, seek.target)
        assertEquals(68_000L, seek.take())
        assertNull(seek.take())
        assertEquals(57_000L, seek.move(68_000, -11_000, 120_000, defer = true))
        assertEquals(47_000L, seek.move(68_000, -10_000, 120_000, defer = false))
        assertNull(seek.take())
    }

    @Test fun pendingSeekClampsInBothDirectionsAndCannotLeakAcrossFiles() {
        val seek = PendingSeek()
        seek.move(5_000, -10_000, 20_000, defer = true)
        assertEquals(0L, seek.take())
        seek.move(12_000, 10_000, 20_000, defer = true)
        assertEquals(19_999L, seek.take())
        assertEquals(10_000L, seek.move(0, 10_000, 60_000, defer = false))
        assertNull(seek.take())
    }

    @Test fun correctedDurationClampsAnOutstandingSeekInsideTheMovie() {
        val seek = PendingSeek()
        seek.move(45_000, 10_000, 60_000, defer = true)
        seek.constrain(51_000)
        assertEquals(50_999L, seek.take())
        seek.constrain(60_000)
        assertNull(seek.target)
    }

    @Test fun seekDoesNotCrossTrackBoundaries() {
        assertEquals(0L, seekPosition(1_000, -10_000, 3_000))
        assertEquals(2_999L, seekPosition(2_000, 10_000, 3_000))
        assertEquals(0L, seekPosition(0, 10_000, 0))
    }

    @Test fun durationLabelsUseHoursOnlyWhenNeeded() {
        assertEquals("0:00", clock(-1))
        assertEquals("1:35", clock(95_900))
        assertEquals("1:04:07", clock(3_847_000))
    }
}
