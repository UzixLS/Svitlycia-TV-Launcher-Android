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
        var heldSteps = 0
        var finishes = 0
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

        override fun seekHeld(step: Long) {
            heldSteps++
            seek(step)
        }

        override fun finishSeek() { finishes++ }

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
        for (now in listOf(500L, 1600L, 3100L, 5700L)) d.keys.tick(press, now)
        assertTrue(d.up(KEYCODE_DPAD_RIGHT, 5701))
        assertNull(d.press)
        assertFalse(d.keys.tick(press, 5940))
        assertFalse(d.keys.tick(press, 8000))
        assertEquals(listOf("pause", "seek 10000", "seek 10000"), d.calls.take(3))
        val accelerated = d.calls.drop(2).map { it.removePrefix("seek ").toLong() }
        assertEquals(4, accelerated.size)
        assertTrue(accelerated.zipWithNext().all { (before, after) -> after > before })
        assertEquals(120_000L, accelerated.last())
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
        d.keys.tick(token, 5700)
        assertTrue(d.up(KEYCODE_DPAD_LEFT, 100))
        assertFalse(d.keys.tick(token, 5950))
        assertEquals(listOf("seek -10000", "seek -120000"), d.calls)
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
        d.keys.tick(current, 1400)
        d.up(KEYCODE_DPAD_RIGHT, 1510)
        assertEquals(listOf("seek 10000"), d.calls)
    }

    @Test fun lateReleaseOfReplacedPressCannotStopAnotherPressOfSameKey() {
        val d = Deck(Kind.VIDEO)
        d.down(KEYCODE_DPAD_RIGHT, 100)
        d.down(KEYCODE_DPAD_LEFT, 200)
        d.down(KEYCODE_DPAD_RIGHT, 300)
        val active = d.press
        assertFalse(d.keys.up(KEYCODE_DPAD_RIGHT, 360, 4, false, 100))
        assertSame(active, d.press)
        assertTrue(d.keys.up(KEYCODE_DPAD_RIGHT, 400, 4, false, 300))
    }

    @Test fun remoteRepeatsFillInForALateTimerButNeverDoubleItsSteps() {
        for (code in listOf(KEYCODE_DPAD_LEFT, KEYCODE_DPAD_RIGHT)) {
            val d = Deck(Kind.AUDIO)
            d.down(code)
            val token = d.press!!
            fun repeated(n: Int, time: Long) = d.keys.down(code, 100, 4, n, time)
            assertEquals(400L, d.keys.waitForTick(token, 100))
            repeated(1, 499)
            assertTrue(d.calls.isEmpty())
            repeated(2, 500)
            assertEquals(240L, d.keys.waitForTick(token, 500))
            assertEquals(listOf(if (code == KEYCODE_DPAD_LEFT) "seek -10000" else "seek 10000"), d.calls)
            d.keys.tick(token, 500)
            repeated(3, 560)
            repeated(4, 739)
            assertEquals(1, d.calls.size)
            assertEquals(1L, d.keys.waitForTick(token, 739))
            d.keys.tick(token, 740)
            repeated(5, 740)
            assertEquals(2, d.calls.size)
            repeated(6, 981)
            d.keys.tick(token, 982)
            assertEquals(3, d.calls.size)
            assertTrue(d.up(code, 990))
            repeated(7, 1300)
            assertFalse(d.keys.tick(token, 1400))
            assertEquals(3, d.calls.size)
            assertEquals(3, d.heldSteps)
            assertEquals(1, d.finishes)
            assertNull(d.keys.waitForTick(token, 1400))
            assertNull(d.press)
        }
    }

    @Test fun tapHasNoPendingSeekAndFocusLossFinishesAHoldOnlyOnce() {
        val d = Deck(Kind.VIDEO)
        d.down(KEYCODE_DPAD_RIGHT)
        d.up(KEYCODE_DPAD_RIGHT, 190)
        assertEquals(0, d.heldSteps)
        assertEquals(0, d.finishes)
        d.down(KEYCODE_DPAD_RIGHT, 200)
        val token = d.press!!
        d.keys.tick(token, 600)
        assertEquals(1, d.heldSteps)
        assertEquals(0, d.finishes)
        d.keys.cancel()
        d.keys.cancel()
        assertFalse(d.up(KEYCODE_DPAD_RIGHT, 630))
        assertFalse(d.keys.tick(token, 900))
        assertEquals(1, d.finishes)
        assertEquals(3, d.calls.size)
    }

    @Test fun missingDownTimeStartsAtEventTimeInsteadOfAcceleratingFromBoot() {
        for (invalid in listOf(0L, -1L)) {
            val d = Deck(Kind.VIDEO)
            d.keys.down(KEYCODE_DPAD_RIGHT, invalid, 4, 0, 90_000L)
            val token = d.press!!
            assertEquals(90_000L, token.startedAt)
            d.keys.tick(token, 90_399)
            assertEquals(listOf("seek 10000"), d.calls)
            d.keys.tick(token, 90_400)
            assertTrue(d.up(KEYCODE_DPAD_RIGHT, 90_475))
            assertEquals(listOf("seek 10000", "seek 10000"), d.calls)
        }
    }

    @Test fun oppositeArrowTakesOverImmediatelyAndRestartsAtTheMinimumStep() {
        val d = Deck(Kind.VIDEO)
        d.down(KEYCODE_DPAD_RIGHT)
        val right = d.press!!
        d.keys.tick(right, 5700)
        d.keys.down(KEYCODE_DPAD_LEFT, 5800, 5, 0)
        assertSame(right, d.press)
        d.down(KEYCODE_DPAD_LEFT, 5900)
        val left = d.press!!
        assertNotSame(right, left)
        assertEquals(1, d.finishes)
        assertEquals(5900L, left.startedAt)
        assertFalse(d.keys.tick(right, 6050))
        d.keys.down(KEYCODE_DPAD_RIGHT, 100, 4, 7, 6120)
        assertFalse(d.up(KEYCODE_DPAD_RIGHT, 6150))
        assertSame(left, d.press)
        d.keys.tick(left, 6299)
        assertEquals(listOf("seek 10000", "seek 120000", "seek -10000"), d.calls)
        d.keys.tick(left, 6300)
        assertTrue(d.up(KEYCODE_DPAD_LEFT, 6350))
        assertEquals(2, d.finishes)
        assertFalse(d.keys.tick(left, 6600))
        assertEquals(listOf("seek 10000", "seek 120000", "seek -10000", "seek -10000"), d.calls)
    }

    @Test fun repeatsCannotResurrectACancelledGestureOrSeekANewTrack() {
        for (trackChanged in listOf(true, false)) {
            val d = Deck(Kind.AUDIO)
            d.down(KEYCODE_DPAD_LEFT)
            val token = d.press!!
            if (trackChanged) d.index++ else d.keys.cancel()
            d.keys.down(KEYCODE_DPAD_LEFT, 100, 4, 1, 500)
            assertFalse(d.keys.tick(token, 600))
            d.keys.down(KEYCODE_DPAD_LEFT, 100, 4, 2, 800)
            d.up(KEYCODE_DPAD_LEFT, 900)
            assertNull(d.press)
            assertTrue(d.calls.isEmpty())
        }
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
