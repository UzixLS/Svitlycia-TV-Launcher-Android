package org.quiettv.launcher.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quiettv.launcher.data.Kind

class UnsupportedVideoTest {
    @Test fun anUnselectedUnsupportedVideoTrackMustNotSilentlyTurnIntoAudioPlayback() {
        assertTrue(unsupportedFileVideo(Kind.VIDEO, live = false, hasVideo = true, selected = false, supported = false))
    }

    @Test fun waitingAudioOnlyLiveAndOtherKindsAreNotVideoFailures() {
        assertFalse(unsupportedFileVideo(Kind.VIDEO, live = false, hasVideo = false, selected = false, supported = false))
        assertFalse(unsupportedFileVideo(Kind.VIDEO, live = true, hasVideo = true, selected = false, supported = false))
        for (kind in Kind.entries.filterNot { it == Kind.VIDEO }) {
            assertFalse(unsupportedFileVideo(kind, live = false, hasVideo = true, selected = false, supported = false))
        }
    }

    @Test fun selectedTracksAboveRatedCapabilitiesAndAvailableFallbacksAreLeftToMedia3() {
        assertFalse(unsupportedFileVideo(Kind.VIDEO, live = false, hasVideo = true, selected = true, supported = false))
        assertFalse(unsupportedFileVideo(Kind.VIDEO, live = false, hasVideo = true, selected = false, supported = true))
        assertFalse(unsupportedFileVideo(Kind.VIDEO, live = false, hasVideo = true, selected = true, supported = true))
    }
}
