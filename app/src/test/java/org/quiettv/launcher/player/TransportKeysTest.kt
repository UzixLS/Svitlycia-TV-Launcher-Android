package org.quiettv.launcher.player

import android.view.KeyEvent.*
import org.junit.Assert.*
import org.junit.Test
import org.quiettv.launcher.iptv.*
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind

/** Exercise the same button dispatcher used by the TV. No Android instrumentation or sleeps. */
class TransportKeysTest {
    private class Deck(kind: Kind, id: String = "id", channel: Boolean = false) : PlaybackTarget {
        override var index = 3
        override var playing = true
        override val current = Entry(id, "sample", kind, live = if (channel) {
            LiveChannel(IptvChannel("sample", "TV", "", null, "https://example.org", false), IptvClient())
        } else null)
        val calls = mutableListOf<String>()
        var press: Press? = null
        val keys = TransportKeys(this, { calls += "exit" }) { press = it }

        override fun toggle() {
            playing = !playing
            calls += if (playing) "play" else "pause"
        }

        override fun skip(direction: Int) {
            index += direction
            calls += "skip $direction"
        }

        override fun seek(step: Long) {
            calls += "seek $step"
        }

        fun down(key: Int, at: Long = 100, repeat: Int = 0) = keys.down(key, at, 4, repeat)
        fun up(key: Int, at: Long, canceled: Boolean = false) = keys.up(key, at, 4, canceled)
    }

    @Test fun pausedVideoHoldAcceleratesAndStaysStillAfterRelease() {
        val d = Deck(Kind.VIDEO)
        d.down(KEYCODE_DPAD_CENTER)
        d.down(KEYCODE_DPAD_RIGHT)
        val press = d.press!!
        d.down(KEYCODE_DPAD_RIGHT, repeat = 1)
        d.keys.tick(press, 499)
        assertEquals(listOf("pause", "seek 10000"), d.calls)
        for (now in listOf(500L, 1600L, 3100L, 5100L)) d.keys.tick(press, now)
        assertTrue(d.up(KEYCODE_DPAD_RIGHT, 5101))
        assertNull(d.press)
        assertFalse(d.keys.tick(press, 5340))
        assertFalse(d.keys.tick(press, 8000))
        assertEquals(
            listOf("pause", "seek 10000", "seek 10000", "seek 30000", "seek 60000", "seek 120000"),
            d.calls,
        )
        assertFalse(d.playing)
    }

    @Test fun shortAudioPressMovesOnlyOnceOnRelease() {
        val d = Deck(Kind.AUDIO)
        d.down(KEYCODE_DPAD_LEFT)
        d.down(KEYCODE_DPAD_LEFT, repeat = 1)
        val token = d.press!!
        assertTrue(d.calls.isEmpty())
        assertTrue(d.up(KEYCODE_DPAD_LEFT, 499))
        assertFalse(d.up(KEYCODE_DPAD_LEFT, 499))
        assertFalse(d.keys.tick(token, 500))
        assertEquals(listOf("skip -1"), d.calls)
    }

    @Test fun longAudioPressCannotTurnIntoSkipEvenWithStaleUpTimestamp() {
        val d = Deck(Kind.AUDIO)
        d.down(KEYCODE_DPAD_LEFT)
        val token = d.press!!
        d.keys.tick(token, 500)
        d.keys.tick(token, 1700)
        assertTrue(d.up(KEYCODE_DPAD_LEFT, 100))
        assertFalse(d.keys.tick(token, 2100))
        assertEquals(listOf("seek -10000", "seek -30000"), d.calls)
        assertEquals(3, d.index)
    }

    @Test fun lateTimerDoesNotCauseOneLastSeekOnRelease() {
        val d = Deck(Kind.AUDIO)
        d.down(KEYCODE_DPAD_RIGHT)
        val token = d.press!!
        d.up(KEYCODE_DPAD_RIGHT, 501)
        assertFalse(d.keys.tick(token, 502))
        assertTrue(d.calls.isEmpty())
    }

    @Test fun canceledPressOrLostFocusDoesNotChangeTrack() {
        val d = Deck(Kind.AUDIO)
        d.down(KEYCODE_DPAD_RIGHT)
        d.up(KEYCODE_DPAD_RIGHT, 200, canceled = true)
        d.down(KEYCODE_DPAD_LEFT, 300)
        val previous = d.press!!
        d.keys.cancel()
        assertFalse(d.keys.tick(previous, 800))
        assertFalse(d.up(KEYCODE_DPAD_LEFT, 850))
        assertTrue(d.calls.isEmpty())
    }

    @Test fun newTrackRejectsPendingHoldAndTap() {
        val d = Deck(Kind.AUDIO)
        d.down(KEYCODE_DPAD_RIGHT)
        val first = d.press!!
        d.index++
        assertFalse(d.keys.tick(first, 510))
        assertNull(d.press)
        d.down(KEYCODE_DPAD_RIGHT, 700)
        d.index++
        d.up(KEYCODE_DPAD_RIGHT, 715)
        assertTrue(d.calls.isEmpty())
    }

    @Test fun unrelatedReleasesOrOldTimerCannotControlNewGesture() {
        val d = Deck(Kind.AUDIO)
        d.down(KEYCODE_DPAD_RIGHT)
        val old = d.press!!
        d.keys.cancel()
        d.down(KEYCODE_DPAD_RIGHT, 1000)
        val current = d.press!!
        assertFalse(d.up(KEYCODE_DPAD_LEFT, 1020))
        assertFalse(d.keys.up(KEYCODE_DPAD_RIGHT, 1120, 5, false))
        assertFalse(d.up(KEYCODE_DPAD_RIGHT, 240))
        assertFalse(d.keys.tick(old, 1500))
        assertSame(current, d.press)
        d.keys.tick(current, 1500)
        d.up(KEYCODE_DPAD_RIGHT, 1510)
        assertEquals(listOf("seek 10000"), d.calls)
    }

    @Test fun mediaKeysAndOkRespectRepeatAndStopCancelsPendingSeek() {
        val d = Deck(Kind.AUDIO)
        d.down(KEYCODE_DPAD_CENTER)
        d.down(KEYCODE_DPAD_CENTER, repeat = 1)
        d.down(KEYCODE_MEDIA_PAUSE)
        d.down(KEYCODE_MEDIA_PLAY)
        d.down(KEYCODE_MEDIA_PLAY)
        d.down(KEYCODE_MEDIA_NEXT)
        d.down(KEYCODE_MEDIA_PREVIOUS)
        d.down(KEYCODE_MEDIA_REWIND)
        val held = d.press!!
        d.down(KEYCODE_MEDIA_STOP)
        assertFalse(d.keys.tick(held, 1000))
        assertFalse(d.down(KEYCODE_VOLUME_UP))
        assertEquals(listOf("pause", "play", "skip 1", "skip -1", "seek -10000", "exit"), d.calls)
    }

    @Test fun liveKeysSwitchExactlyOnceAndNeverStartSeeking() {
        val d = Deck(Kind.VIDEO, "iptv:test/one", channel = true)
        val next = listOf(KEYCODE_CHANNEL_UP, KEYCODE_PAGE_UP, KEYCODE_DPAD_UP, KEYCODE_DPAD_RIGHT, KEYCODE_MEDIA_NEXT)
        val previous = listOf(KEYCODE_CHANNEL_DOWN, KEYCODE_PAGE_DOWN, KEYCODE_DPAD_DOWN, KEYCODE_DPAD_LEFT, KEYCODE_MEDIA_PREVIOUS)
        for (code in next + previous + listOf(KEYCODE_MEDIA_REWIND, KEYCODE_MEDIA_FAST_FORWARD)) {
            assertTrue(d.down(code))
            assertTrue(d.down(code, repeat = 1))
            d.up(code, 700)
            assertNull(d.press)
        }
        assertEquals(List(next.size) { "skip 1" } + List(previous.size) { "skip -1" }, d.calls)
        assertFalse(d.down(KEYCODE_VOLUME_UP))
        assertFalse(d.down(KEYCODE_BACK)) // Dispatched by the screen's BackHandler.
        assertFalse(Deck(Kind.VIDEO).down(KEYCODE_CHANNEL_UP))
        assertFalse(Deck(Kind.VIDEO, "smb:test/iptv:video").live)
        assertFalse(Deck(Kind.VIDEO, "iptv:video").live)
    }

    @Test fun liveQueueWrapsInsideTheCurrentGroupAndNeverMovesAnOnlyChannel() {
        assertEquals(0, channelIndex(4, 5, 1))
        assertEquals(4, channelIndex(0, 5, -1))
        assertEquals(3, channelIndex(2, 5, 1))
        assertEquals(1, channelIndex(2, 5, -1))
        assertEquals(0, channelIndex(0, 1, 1))
        assertEquals(0, channelIndex(0, 1, -1))
        assertEquals(0, channelIndex(0, 0, 1))
    }
}
