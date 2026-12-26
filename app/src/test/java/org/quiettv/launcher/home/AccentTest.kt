package org.quiettv.launcher.home

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.*
import org.junit.Test
import org.quiettv.launcher.prefs.Accent
import org.quiettv.launcher.prefs.Preferences

class AccentTest {
    private fun contrast(first: Color, second: Color): Float {
        val a = first.luminance()
        val b = second.luminance()
        return (maxOf(a, b) + .05f) / (minOf(a, b) + .05f)
    }

    @Test fun missingAndSavedDefaultFollowTheThemeWithoutChangingOtherSavedChoices() {
        assertEquals(Accent.DEFAULT, Preferences().accent)
        assertEquals(Accent.DEFAULT, Accent.stored(null))
        assertEquals(Accent.DEFAULT, Accent.stored("missing"))
        for (value in Accent.entries) assertEquals(value, Accent.stored(value.name))

        for (light in listOf(true, false)) {
            for (stored in listOf(null, "DEFAULT", "missing")) {
                assertEquals(Palette(light).accent, Palette(light, Accent.stored(stored)).accent)
            }
            val standard = Palette(light)
            for (manual in listOf(Accent.RED, Accent.AMBER)) {
                val chosen = Palette(light, Accent.stored(manual.name))
                assertNotEquals(standard.accent, chosen.accent)
                assertNotEquals(standard.focusStart, chosen.focusStart)
                assertNotEquals(standard.focusEnd, chosen.focusEnd)
            }
        }
    }

    @Test fun standardFocusUsesEmbroideryRedByDayAndWarmWindowGoldAtNight() {
        val day = Palette(true)
        assertEquals(Color(0xFF9A0017), day.accent)
        assertEquals(Color(0xFFB4001A), day.focusStart)
        assertEquals(Color(0xFF8B0017), day.focusEnd)
        assertEquals(Color(0xFF680012), day.focusLine)
        assertEquals(Color.White, day.focusText)
        val night = Palette(false)
        assertEquals(Color(0xFFFED04C), night.accent)
        assertEquals(Color(0xFFFEE16E), night.focusStart)
        assertEquals(Color(0xFFFEC92F), night.focusEnd)
        assertEquals(Color(0xFFFFF3BC), night.focusLine)
        assertEquals(Color(0xFF062239), night.focusText)
    }

    @Test fun standardOutlineStandsOutOnNestedBandsAndFavoriteLabelsSurviveTheirDecoration() {
        for (p in listOf(Palette(true), Palette(false))) {
            // CatalogPainter surrounds the focus with a solid stroke on alternating depth bands.
            val evenBand = if (p.light) Color(0xFFD8B98D) else Color(0xFF6D69A6)
            val favoriteTiles = if (p.light) listOf(Color(0xFFE7EDE4), Color(0xFFF3E7CE)) else listOf(p.card)
            for (background in favoriteTiles + listOf(p.nesting, evenBand)) {
                assertTrue(contrast(p.focusLine, background) >= 3f)
                assertTrue(contrast(p.focusStart, background) >= 3f)
                assertTrue(contrast(p.focusEnd, background) >= 3f)
            }
            for (tile in favoriteTiles) assertTrue(contrast(p.accent, tile) >= 4.5f)
            // A decorative ring may pass behind text on a selected favorite.
            for (edge in listOf(p.focusStart, p.focusEnd)) {
                val decorated = p.focusText.copy(alpha = .085f).compositeOver(edge)
                assertTrue(contrast(p.focusText, decorated) >= 4.5f)
            }
        }
    }

    @Test fun allInteractiveColorsRemainDistinctAndReadableOnBothThemes() {
        for (light in listOf(false, true)) {
            val choices = Accent.entries.map { Palette(light, it) }
            assertEquals(choices.size, choices.map { it.accent }.distinct().size)
            assertEquals(choices.size, choices.map { it.focusEnd }.distinct().size)
            for (p in choices) {
                val surfaces = listOf(p.canvas, p.card, p.panel, p.nested)
                for (surface in surfaces) {
                    assertTrue(contrast(p.accent, surface) >= 4.5f)
                    assertTrue(contrast(p.focusLine, surface) >= 3f)
                }
                for (step in 0..20) {
                    fun mix(a: Float, b: Float) = a + (b - a) * (step / 20f)
                    val fill = Color(
                        mix(p.focusStart.red, p.focusEnd.red),
                        mix(p.focusStart.green, p.focusEnd.green),
                        mix(p.focusStart.blue, p.focusEnd.blue),
                    )
                    assertTrue("Focus " + p.selection, contrast(p.focusText, fill) >= 7f)
                    for (surface in surfaces) assertTrue(contrast(surface, fill) >= 3f)
                }
            }
        }
    }

    @Test fun darkPlayerAccentKeepsTrackTextAndTransportIconsLegible() {
        val trackInk = Color(0xFF122333)
        val buttonInk = Color(0xFF102333)
        for (choice in Accent.entries.filterNot { it == Accent.DEFAULT }) {
            val surface = Palette(false, choice).accent
            assertTrue(contrast(trackInk, surface) >= 7f)
            assertTrue(contrast(buttonInk, surface) >= 7f)
            assertTrue(contrast(trackInk.copy(alpha = .85f).compositeOver(surface), surface) >= 4.5f)
            assertTrue(contrast(Color(0xFF112234), surface) >= 4.5f)
        }
    }

    @Test fun changingTheAccentLeavesBackgroundAndFileTypeColorsUntouched() {
        for (light in listOf(false, true)) {
            val original = Palette(light)
            val samples = backgroundSwatches.map { Color(it.argb) } +
                listOf(Color.Red, Color.Green, Color.Blue, Color.Gray, Color(0xFF387E8B))
            for (value in Accent.entries) {
                val next = Palette(light, value)
                assertEquals(original.canvas, next.canvas)
                assertEquals(original.card, next.card)
                assertEquals(original.panel, next.panel)
                assertEquals(original.nested, next.nested)
                assertEquals(original.folder, next.folder)
                assertEquals(original.photo, next.photo)
                assertEquals(original.sound, next.sound)
                for (raw in samples) {
                    val rendered = contrastTint(raw, next)
                    assertEquals(contrastTint(raw, original), rendered)
                    assertTrue(contrast(next.accent, rendered) >= 3f)
                }
            }
        }
    }
}
