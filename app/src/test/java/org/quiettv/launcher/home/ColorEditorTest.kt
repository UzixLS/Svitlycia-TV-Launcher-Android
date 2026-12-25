package org.quiettv.launcher.home

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quiettv.launcher.prefs.Backdrop
import org.quiettv.launcher.prefs.Preferences

class ColorEditorTest {
    @Test
    fun adjustOneChannelWithoutChangingItsNeighbors() {
        val rgb = 0x123456
        assertEquals(0x133456, Channel.RED.adjust(rgb, 1, 0))
        assertEquals(0x123356, Channel.GREEN.adjust(rgb, -1, 0))
        assertEquals(0x123457, Channel.BLUE.adjust(rgb, 1, 0))
        assertEquals(0x12, Channel.RED.read(rgb))
        assertEquals(0x34, Channel.GREEN.read(rgb))
        assertEquals(0x56, Channel.BLUE.read(rgb))
    }

    @Test
    fun holdingAcceleratesAndClampsWithoutWrapping() {
        assertEquals(1, Channel.BLUE.adjust(0, 1, 0))
        assertEquals(4, Channel.BLUE.adjust(0, 1, 6))
        assertEquals(12, Channel.BLUE.adjust(0, 1, 18))
        assertEquals(0x12FF51, Channel.GREEN.adjust(0x12FC51, 1, 100))
        assertEquals(0x002345, Channel.RED.adjust(0x042345, -1, 100))
        assertEquals(1, Channel.BLUE.adjust(0, 1, 0))
    }

    @Test
    fun rgbIsOpaqueAndDoesNotOverridePresetOrPhoto() {
        val custom = Preferences(backdrop = Backdrop.CUSTOM, customRgb = 0xEF1278)
        assertEquals(0xFFEF1278L, custom.backgroundColor)
        assertEquals("#00020A", colorCode(0x20A))
        assertEquals("#FFFFFF", colorCode(-1))
        assertEquals(Backdrop.SAND.rgb, custom.copy(backdrop = Backdrop.SAND).backgroundColor)
        assertNull(custom.copy(backdrop = Backdrop.PHOTO).backgroundColor)
        assertNull(custom.copy(backdrop = Backdrop.DEFAULT).backgroundColor)
        assertEquals(0xFFFFFFFFL, custom.copy(customRgb = -1).backgroundColor)
    }

    @Test
    fun renderedColorMaintainsTextContrastInBothThemes() {
        for (light in listOf(false, true)) {
            val p = Palette(light)
            val readable = if (light) Color.White else Color.Black
            assertEquals(readable, contrastTint(readable, p))
            for (color in listOf(Color.Black, Color.White, Color.Red, Color.Green, Color.Blue, Color.Gray)) {
                val bg = contrastTint(color, p).luminance()
                fun ratio(fg: Color): Float {
                    val text = fg.luminance()
                    return (maxOf(bg, text) + .05f) / (minOf(bg, text) + .05f)
                }
                assertTrue(ratio(p.text) >= 4.5f)
                assertTrue(ratio(p.secondary) >= 3f)
                assertTrue(ratio(p.accent) >= 3f)
            }
        }
    }
}
