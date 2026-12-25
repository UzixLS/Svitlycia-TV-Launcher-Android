package org.quiettv.launcher.player

import kotlin.math.ceil
import kotlin.math.roundToInt
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerControlsTest {
    @Test fun fourLongTrackLabelsFitAt720pWithLargestFont() {
        val density = minOf(1280.0 / 960, 720.0 / 540)
        val fontScale = 1.25
        fun dp(value: Int) = (value * density).roundToInt()
        fun line(sp: Int) = ceil(sp * density * fontScale).toInt()
        val panel = TrackMenuLayout
        val viewport = dp(panel.heightDp) - 2 * dp(panel.insetDp)
        val row = 2 * dp(panel.rowPaddingDp) + panel.titleLines * line(panel.titleLineSp) +
            line(panel.detailsLineSp)
        assertTrue("Four rows require ${4 * row}px out of ${viewport}px", 4 * row <= viewport)
    }
}
