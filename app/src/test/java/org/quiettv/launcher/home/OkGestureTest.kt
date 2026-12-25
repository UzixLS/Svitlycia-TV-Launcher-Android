package org.quiettv.launcher.home

import org.junit.Assert.assertEquals
import org.junit.Test

class OkGestureTest {
    private var taps = 0
    private var holds = 0
    private val press = OkGesture(500, { taps++ }, { holds++ })
    private fun counts(tap: Int, hold: Int) = assertEquals(tap to hold, taps to holds)

    @Test fun tapCommitsExactlyOnRelease() {
        press.advance(430)
        counts(0, 0)
        press.advance(499, true)
        press.advance(500)
        counts(1, 0)
    }

    @Test fun noRepeatStillOpensWhileHeld() {
        press.advance(500)
        counts(0, 1)
        repeat(30) { press.advance(500L + it * 50) }
        press.advance(2300, true)
        counts(0, 1)
    }

    @Test fun delayedTimerAndKeyUpCannotDoubleLaunch() {
        press.advance(615, true)
        press.advance(700)
        counts(0, 1)
    }

    @Test fun motionFocusLossAndCancelAreSilent() {
        press.advance(100)
        press.cancel()
        press.advance(500)
        press.advance(700, true)
        counts(0, 0)
    }
}
