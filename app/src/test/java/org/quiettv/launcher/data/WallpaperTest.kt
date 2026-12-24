package org.quiettv.launcher.data

import org.junit.Assert.assertEquals
import org.junit.Test

class WallpaperTest {
    @Test
    fun keepsAspectRatioAndDoesNotUpscale() {
        assertEquals(1920 to 1080, wallpaperSize(3840, 2160))
        assertEquals(1440 to 1080, wallpaperSize(4000, 3000))
        assertEquals(810 to 1080, wallpaperSize(3000, 4000))
        assertEquals(480 to 640, wallpaperSize(480, 640))
        assertEquals(1920 to 1, wallpaperSize(Int.MAX_VALUE, 1))
    }

    @Test
    fun legacyDecodeSamplesInPowersOfTwoAndFitsAfterRotation() {
        assertEquals(1, wallpaperSample(1920, 1080))
        assertEquals(2, wallpaperSample(1080, 1920))
        assertEquals(4, wallpaperSample(4000, 3000))
        assertEquals(4, wallpaperSample(7680, 4320))
    }

    @Test(expected = IllegalArgumentException::class)
    fun invalidHeaderIsRejected() {
        wallpaperSize(-1, -1)
    }
}
