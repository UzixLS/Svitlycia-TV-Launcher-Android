package org.quiettv.launcher.player

import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

class DvdTimelineTest {
    private val suspect = 95_000_000_000L
    private val gib = 1L shl 30

    private fun nav(block: Int, vob: Int, scr: Int): ByteArray {
        val b = ByteBuffer.allocate(2048)
        b.putInt(0, 0x1ba).put(4, 0x44).putInt(14, 0x1bb)
        b.putInt(38, 0x1bf).putShort(42, 0x3d4).put(44, 0)
        b.putInt(1024, 0x1bf).putShort(1028, 0x3fa).put(1030, 1)
        b.putInt(45, block).putInt(57, scr + 45_000).putInt(61, scr + 90_000)
        b.putInt(1031, scr).putInt(1035, block).putInt(1039, 127)
        b.putShort(1055, vob.toShort()).put(1058, 1)
        return b.array()
    }

    @Test fun ordinaryProgramStreamsAndPlausibleDvdDurationsAreUntouched() {
        val valid = nav(879, 1, 900_000)
        assertNull(DvdTimeline.detect(valid, gib, 86_400_000_000L))
        assertNull(DvdTimeline.detect(valid, gib, Long.MIN_VALUE + 1))
        assertNull(DvdTimeline.detect(valid, -1, suspect))
        assertNull(DvdTimeline.detect(valid, gib + 1, suspect))
        assertNull(DvdTimeline.detect(valid, 3 * gib, suspect))
        assertNull(DvdTimeline.detect(ByteArray(1024 * 512), gib, suspect))
        assertNull(DvdTimeline.detect(valid.copyOf(1062), gib, suspect))
        assertNull(DvdTimeline.detect(byteArrayOf(42) + valid, gib, suspect))
        assertNull(DvdTimeline.detect(valid.apply { this[1035] = 4 }, gib, suspect))
    }

    @Test fun aShortPositiveWrapNeedsBothAnImpossibleDvdRateAndVerifiedNavigation() {
        val valid = nav(0, 1, 900_000)
        assertNotNull(DvdTimeline.detect(valid, gib, 130_000_000L))
        assertNull(DvdTimeline.detect(valid, gib, 920_000_000L))
        assertNull(DvdTimeline.detect(ByteArray(2048), gib, 130_000_000L))
        assertNull(DvdTimeline.detect(valid, gib, 0L))
        assertNull(DvdTimeline.detect(valid, 1024L * 1024, 150_000L))
    }

    @Test fun independentTrackRolloversUseOneCommonOffsetAndLeaveBufferedPicturesAlone() {
        val prefix = ByteArray(9 * 2048) + nav(879, 1, 900_000)
        val time = requireNotNull(DvdTimeline.detect(prefix, gib, suspect))
        assertEquals(137 * 2048L, time.nextPosition)
        assertEquals(10_950_000L, time.timeUs(7, 10_950_000L))
        assertEquals(10_550_000L, time.timeUs(8, 10_550_000L))
        time.observe(time.nextPosition, nav(1007, 2, 0))
        assertEquals(10_640_000L, time.timeUs(8, 140_000L))
        assertEquals(10_910_000L, time.timeUs(7, 10_910_000L))
        assertEquals(11_000_000L, time.timeUs(7, 500_000L))
        assertEquals(11_040_000L, time.timeUs(7, 540_000L))
        assertEquals(Long.MIN_VALUE + 1, time.timeUs(7, Long.MIN_VALUE + 1))
        time.observe(time.nextPosition, nav(1135, 2, 900_000))
        assertEquals(21_000_000L, time.timeUs(7, 10_500_000L))
        time.observe(time.nextPosition, nav(1263, 3, 0))
        assertEquals(21_500_000L, time.timeUs(7, 500_000L))
        time.reset()
        assertEquals(137 * 2048L, time.nextPosition)
        assertEquals(500_000L, time.timeUs(7, 500_000L))
    }

    @Test fun brokenLinksAndSmallTimestampInversionsCannotAddSpuriousTime() {
        val time = requireNotNull(DvdTimeline.detect(nav(0, 1, 900_000), gib, suspect))
        time.timeUs(1, 10_950_000L)
        time.observe(time.nextPosition, nav(128, 1, 0))
        assertEquals(400_000L, time.timeUs(1, 400_000L))
        time.observe(time.nextPosition, nav(257, 2, 0))
        assertEquals(Long.MAX_VALUE, time.nextPosition)
        assertEquals(120_000L, time.timeUs(1, 120_000L))
    }
}
