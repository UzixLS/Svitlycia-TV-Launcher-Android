package org.quiettv.launcher.player

import org.junit.Assert.*
import org.junit.Test

class OpenGateTest {
    private val gate = OpenGate()
    private fun video(playing: Boolean = true) = gate.consume(playing, video = true, audioOnly = false)
    private fun audio() = gate.consume(playing = true, video = false, audioOnly = true)

    @Test fun audioBuffersAndReadyAloneDoNotConfirmVideo() {
        gate.start(explicit = true)
        assertFalse(video())
        gate.rendered(video = false)
        assertFalse(video())
        gate.rendered(video = true)
        assertTrue(video())
        gate.rendered(video = true)
        assertFalse(video())
        gate.preparing()
        gate.rendered(video = true)
        assertFalse(video())
    }

    @Test fun firstFrameCanPrecedePlaybackAndAFailedAttemptCanBeRetried() {
        gate.start(explicit = true)
        gate.rendered(video = true)
        assertFalse(video(playing = false))
        gate.preparing()
        assertFalse(video())
        gate.rendered(video = true)
        assertTrue(video())
    }

    @Test fun onlyExplicitlyChosenTracksCount() {
        gate.start(explicit = true)
        assertFalse(audio())
        gate.rendered(video = false)
        assertTrue(audio())
        gate.start(explicit = false)
        gate.rendered(video = false)
        assertFalse(audio())
        gate.preparing()
        gate.rendered(video = false)
        assertFalse(audio())
        gate.start(explicit = true)
        assertFalse(audio())
        gate.rendered(video = false)
        assertTrue(audio())
    }

    @Test fun changingChannelsDiscardsPreviousEvidenceAndMissingTracksCannotCount() {
        gate.start(explicit = true)
        gate.rendered(video = true)
        gate.start(explicit = true)
        assertFalse(video())
        gate.rendered(video = false)
        assertFalse(gate.consume(playing = true, video = false, audioOnly = false))
        assertTrue(audio())
    }
}
