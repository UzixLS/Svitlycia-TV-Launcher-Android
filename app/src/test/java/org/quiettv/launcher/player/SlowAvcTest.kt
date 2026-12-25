package org.quiettv.launcher.player

import org.junit.Assert.*
import org.junit.Test

class SlowAvcTest {
    private val vendor = "c2.amlogic.avc.decoder"
    private val standard = listOf(vendor, "unsupported", "sw", "other")
    private fun order(
        name: String = vendor, rate: Float = 19.994f, width: Int = 480, height: Int = 344,
        candidates: List<String> = standard,
    ) = SlowAvc.order(candidates, name, width, height, rate) { it == "sw" }

    @Test fun compatibleDecoderFirstAndAllFallbacksRetained() {
        assertEquals(listOf("sw", vendor, "unsupported", "other"), order())
        assertEquals("sw", order(rate = 20f, width = 640, height = 480).first())
        assertEquals(vendor, order().drop(1).first())
    }

    @Test fun otherCodecsAndUnknownOrHigherRatesKeepOriginalOrder() {
        assertSame(standard, order(name = "c2.other.avc.decoder"))
        assertSame(standard, order(name = vendor + ".secure"))
        for (rate in listOf(-1f, 0f, Float.NaN, 23.976f, 24f, 25f, 29.97f, 60f)) {
            assertSame(standard, order(rate = rate))
        }
        assertSame(standard, order(width = -1))
        assertSame(standard, order(height = 0))
        assertSame(standard, order(width = 1280, height = 720))
    }

    @Test fun missingOrUnsupportedSoftwareCannotDisableHardware() {
        val solo = listOf(vendor)
        assertSame(solo, order(candidates = solo))
        val bad = standard - "sw"
        assertSame(bad, order(candidates = bad))
        assertSame(standard, SlowAvc.order(standard, vendor, 480, 344, 20f) { false })
    }
}
