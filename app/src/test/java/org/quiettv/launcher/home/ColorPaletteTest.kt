package org.quiettv.launcher.home

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.*
import org.junit.Test
import org.quiettv.launcher.R
import org.quiettv.launcher.prefs.Backdrop
import org.quiettv.launcher.prefs.Mode
import org.quiettv.launcher.prefs.Preferences

class ColorPaletteTest {
    @Test
    fun allTwentyColorsAreUniqueAndRoundTripThroughExistingStorage() {
        assertEquals(20, backgroundSwatches.size)
        assertEquals(20, backgroundSwatches.map { it.argb }.distinct().size)
        val before = Preferences(customRgb = 0x7B1884)
        backgroundSwatches.forEachIndexed { index, tone ->
            val saved = before.copy(backdrop = tone.mode, customRgb = tone.rgbForStorage(before))
            assertEquals(tone.argb, saved.backgroundColor)
            assertEquals(tone.title, saved.backgroundLabel())
            assertEquals(index, SwatchGrid(saved.backgroundColor).start)
        }
    }

    @Test
    fun earlierNamedColorsKeepTheirKeysAndExactValues() {
        val original = mapOf(
            Backdrop.BLUE to 0xFF0D2841L,
            Backdrop.GREEN to 0xFF0D342EL,
            Backdrop.GRAPHITE to 0xFF24262AL,
            Backdrop.SAND to 0xFFE9DCC6L,
        )
        for ((key, argb) in original) {
            val old = Preferences(backdrop = key, customRgb = 0x3487AB)
            val tone = backgroundSwatches.single { it.argb == argb }
            assertEquals(key, tone.mode)
            assertEquals(old.backgroundColor, tone.argb)
            assertEquals(old.customRgb, tone.rgbForStorage(old))
        }
    }

    @Test
    fun legacyNonPaletteColorIsDisplayedWithoutRewritingOrRounding() {
        val old = Preferences(mode = Mode.LIGHT, backdrop = Backdrop.CUSTOM, customRgb = 0xEF1278)
        val grid = SwatchGrid(old.backgroundColor)
        val previous = grid[grid.start]
        assertEquals(0xFFEF1278L, previous.argb)
        assertEquals(R.string.background_saved, old.backgroundLabel())
        assertEquals(old.customRgb, previous.rgbForStorage(old))
        assertEquals(0, grid.move(grid.start, 0, 1))
        assertEquals(grid.start, grid.move(0, 0, -1))
        assertEquals(Mode.LIGHT, old.mode)
        assertEquals(0xFFEF1278L, old.backgroundColor)
    }

    @Test
    fun initialSelectionAndArrowsStayInsideRowsAndColumns() {
        val grid = SwatchGrid(null)
        assertEquals(0, grid.start)
        assertNull(grid.saved)
        assertEquals(0, grid.move(0, 0, -1))
        assertEquals(4, grid.move(4, 1, 0))
        assertEquals(5, grid.move(5, -1, 0))
        assertEquals(14, grid.move(19, 0, -1))
        assertEquals(19, grid.move(19, 0, 1))
        for (index in backgroundSwatches.indices) {
            var next = grid.start
            repeat(index / 5) { next = grid.move(next, 0, 1) }
            repeat(index % 5) { next = grid.move(next, 1, 0) }
            assertEquals(index, next)
        }
    }

    @Test
    fun imageAndThemeRemainDistinctFromStoredColors() {
        val picture = Preferences(backdrop = Backdrop.PHOTO, customRgb = 0xA1B2C3, photoToken = 1234)
        assertNull(picture.backgroundColor)
        assertEquals(R.string.bg_photo, picture.backgroundLabel())
        val reset = picture.copy(backdrop = Backdrop.DEFAULT, photoToken = 0)
        assertNull(reset.backgroundColor)
        assertEquals(R.string.default_bg, reset.backgroundLabel())
    }

    @Test
    fun previewMaintainsTextContrastForEachSwatchInBothThemes() {
        for (light in listOf(false, true)) {
            val palette = Palette(light)
            val readable = if (light) Color.White else Color.Black
            assertEquals(readable, contrastTint(readable, palette))
            val colors = backgroundSwatches.map { Color(it.argb) } + listOf(Color.Red, Color.Green, Color.Blue, Color.Gray)
            for (color in colors) {
                val bg = contrastTint(color, palette).luminance()
                fun ratio(fg: Color): Float {
                    val text = fg.luminance()
                    return (maxOf(bg, text) + .05f) / (minOf(bg, text) + .05f)
                }
                assertTrue(ratio(palette.text) >= 4.5f)
                assertTrue(ratio(palette.secondary) >= 3f)
                assertTrue(ratio(palette.accent) >= 3f)
            }
        }
    }
}
