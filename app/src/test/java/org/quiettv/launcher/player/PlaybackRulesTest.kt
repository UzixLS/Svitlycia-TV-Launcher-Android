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
        assertEquals(10_000L, key.seekStep(500 + HOLD_MS))
        assertEquals(30_000L, key.seekStep(2_000))
        assertEquals(60_000L, key.seekStep(3_500))
        assertEquals(120_000L, key.seekStep(5_500))
        assertEquals(-120_000L, key.copy(direction = -1).seekStep(5_500))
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
