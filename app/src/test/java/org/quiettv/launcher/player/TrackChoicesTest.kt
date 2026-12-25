package org.quiettv.launcher.player

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class TrackChoicesTest {
    private fun sound(
        source: Int, support: TrackSupport = TrackSupport.NORMAL, active: Boolean = false,
    ) = TrackChoice(C.TRACK_TYPE_AUDIO, "Audio", null, active, support, source)

    @Test fun prefersOriginalSoundEvenIfThePlayerInitiallyPickedACompanion() {
        val embedded = sound(0)
        val external = sound(1, active = true)
        assertSame(embedded, preferredSound(listOf(external, embedded)))
        val current = sound(0, active = true)
        assertSame(current, preferredSound(listOf(embedded, current, external)))
    }

    @Test fun choosesFirstPlayableExternalIfOriginalCannotDecode() {
        val original = sound(0, TrackSupport.UNAVAILABLE)
        val first = sound(1)
        val second = sound(2, active = true)
        assertSame(first, preferredSound(listOf(original, first, second)))
        assertNull(preferredSound(listOf(original)))
    }

    @Test fun unavailableTracksStayVisibleAndOverLimitTracksCanBeTriedManually() {
        assertEquals(TrackSupport.NORMAL, trackSupport(C.FORMAT_HANDLED))
        assertTrue(sound(0, trackSupport(C.FORMAT_EXCEEDS_CAPABILITIES)).selectable)
        for (code in listOf(C.FORMAT_UNSUPPORTED_TYPE, C.FORMAT_UNSUPPORTED_SUBTYPE, C.FORMAT_UNSUPPORTED_DRM)) {
            assertFalse(sound(0, trackSupport(code)).selectable)
        }
    }

    @Test fun menuStartsAtTheRequestedActiveTrackOrFallsBackGracefully() {
        val audio = sound(1, active = true)
        val captionsOff = TrackChoice(C.TRACK_TYPE_TEXT, "", null, true)
        val rows = listOf(sound(0), audio, captionsOff)
        assertEquals(1, trackMenuStart(rows, null))
        assertEquals(1, trackMenuStart(rows, C.TRACK_TYPE_AUDIO))
        assertEquals(2, trackMenuStart(rows, C.TRACK_TYPE_TEXT))
        assertEquals(0, trackMenuStart(listOf(audio), C.TRACK_TYPE_TEXT))
        assertNull(trackMenuStart(emptyList(), C.TRACK_TYPE_AUDIO))
    }

    @Test fun distinguishesMergedIdentifiersFromOrdinaryNumericTrackNames() {
        assertEquals(0, sourceIndex("1", 3))
        assertEquals(0, sourceIndex("0:5", 3))
        assertEquals(1, sourceIndex("1:3", 3))
        assertEquals(2, sourceIndex("2:0:1", 3))
        assertEquals(0, sourceIndex("4:2", 3))
        assertEquals(0, sourceIndex("1:3", 0))
    }

    @Test fun removesRepeatedMovieNameAndNormalizesIsoLanguageCodes() {
        assertEquals("Commentary", sidecarLabel("Movie", "movie - [Commentary]"))
        assertEquals("Alternate narration", sidecarLabel("Movie", "Alternate_narration"))
        assertEquals("", displayLanguage("und", Locale.ENGLISH))
        assertEquals("English", displayLanguage("eng", Locale.ENGLISH))
        assertEquals("Russian", displayLanguage("ru", Locale.ENGLISH))
    }
}
