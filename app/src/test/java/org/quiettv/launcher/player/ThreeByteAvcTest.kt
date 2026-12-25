package org.quiettv.launcher.player

import androidx.media3.common.util.UnstableApi
import org.junit.Assert.*
import org.junit.Test

/** Only synthetic AVC headers. No Android framework, player or file access. */
@androidx.annotation.OptIn(UnstableApi::class)
class ThreeByteAvcTest {
    private fun hex(text: String) = text.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private val raw = hex("0142001efee100096742001ef405819fda01000468ce3c80")

    @Test fun parserReceivesAnIndependentCopyWithOnlyTheLengthIndicatorChanged() {
        val original = raw.copyOf()
        assertTrue(ThreeByteAvc.reserved(raw))
        val copy = requireNotNull(ThreeByteAvc.config(raw, 704, 396))
        assertArrayEquals(original, raw)
        assertArrayEquals(original.copyOf().apply { this[4] = -1 }, copy)
        assertFalse(ThreeByteAvc.reserved(copy))
    }

    @Test fun legalWidthsAndMalformedOrUnrelatedParametersAreNotAdapted() {
        for (marker in listOf(0xfc, 0xfd, 0xff)) {
            val normal = raw.copyOf().apply { this[4] = marker.toByte() }
            assertFalse(ThreeByteAvc.reserved(normal))
            assertNull(ThreeByteAvc.config(normal, 704, 396))
        }
        for (size in raw.indices) assertNull(ThreeByteAvc.config(raw.copyOf(size), 704, 396))
        for (at in listOf(0, 1, 3, 4, 5, 7, 8, 17, 19, 20)) {
            val broken = raw.copyOf().apply { this[at] = 0 }
            assertNull(ThreeByteAvc.config(broken, 704, 396))
        }
        assertNull(ThreeByteAvc.config(raw + byteArrayOf(0), 704, 396))
        assertNull(ThreeByteAvc.config(raw, 640, 396))
        assertNull(ThreeByteAvc.config(raw, 704, 398))
    }

    @Test fun multipleThreeByteUnitsMustFillTheBlockExactly() {
        val metadata = hex("000003060180")
        val key = hex("000003658884")
        val predicted = hex("0000024180")
        assertTrue(ThreeByteAvc.unambiguous(metadata + key))
        assertTrue(ThreeByteAvc.unambiguous(predicted))
        assertFalse(ThreeByteAvc.unambiguous(metadata))
        assertFalse(ThreeByteAvc.unambiguous(metadata + key + byteArrayOf(0)))
        val complete = metadata + key
        for (i in complete.indices) assertFalse(ThreeByteAvc.unambiguous(complete.copyOf(i)))
    }

    @Test fun rejectsOtherLayoutsAndUnboundedFrames() {
        for (broken in listOf(
            "03658884", "0003658884", "00000003658884", "000001658884", "00000001658884",
            "000000", "00000165", "000005658884", "000003e58884", "ffffff65",
        )) assertFalse(ThreeByteAvc.unambiguous(hex(broken)))
        assertFalse(ThreeByteAvc.unambiguous(ByteArray(ThreeByteAvc.MAX_PROBE + 1)))
        val many = hex("0000024180".repeat(ThreeByteAvc.MAX_UNITS + 1))
        assertFalse(ThreeByteAvc.unambiguous(many))
    }
}
