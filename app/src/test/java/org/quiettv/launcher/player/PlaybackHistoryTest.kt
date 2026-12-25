package org.quiettv.launcher.player

import org.junit.Assert.*
import org.junit.Test
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind

class PlaybackHistoryTest {
    private val data = mutableMapOf<String, String>()
    private var time = 1_000L
    private val clip = Entry("clip", "file", Kind.VIDEO, size = 123, modified = 456)

    private fun history() = PlaybackHistory(
        read = data::get,
        write = { key, value -> if (value == null) data.remove(key) else data[key] = value },
        now = { time },
    )

    @Test fun restartOptionReadsButDoesNotEraseSavedPosition() {
        val history = history()
        history.save(clip, 3_000, 8_000)
        val snapshot = data.toMap()
        assertTrue(history.hasPosition(clip))
        assertFalse(history.hasPosition(clip.copy(modified = 88)))
        assertFalse(history.hasPosition(clip.copy(size = 87)))
        time += RESUME_TTL_MS
        assertFalse(history.hasPosition(clip))
        assertEquals(snapshot, data)
    }

    @Test fun reopenPreservesSavedTimestampThenExpiresWithoutRenewal() {
        history().save(clip, 3_000, 8_000)
        time += RESUME_TTL_MS - 1
        assertEquals(3_000L, history().restore(clip, 8_000))
        time++
        assertEquals(0L, history().restore(clip, 8_000))
        assertTrue(data.isEmpty())
    }

    @Test fun completionAndReplacementOnlyClearTheMatchingRecord() {
        val second = clip.copy(id = "another")
        history().save(clip, 200, 1_000)
        history().save(second, 400, 1_000)
        assertEquals(0L, history().restore(clip.copy(modified = 457), 1_000))
        assertEquals(0L, history().restore(clip, 1_000))
        assertEquals(400L, history().restore(second, 1_000))
        history().clear(second)
        assertTrue(data.isEmpty())
    }

    @Test fun previousLongAudioBookmarkCannotSurviveAStandardLengthTrack() {
        val audio = clip.copy(kind = Kind.AUDIO)
        history().save(audio, 123, LONG_AUDIO_MS + 1)
        assertEquals(123L, history().restore(audio, LONG_AUDIO_MS + 1))
        history().save(audio, 125, LONG_AUDIO_MS)
        assertTrue(data.isEmpty())
    }

    @Test fun malformedFieldsNeverShiftTheMeaningOfLaterValues() {
        history().save(clip, 200, 1_000)
        val key = data.keys.single()
        data[key] = "invalid:" + data.getValue(key)
        assertEquals(0L, history().restore(clip, 1_000))
        assertTrue(data.isEmpty())
    }
}
