package org.quiettv.launcher.player

import org.junit.Assert.*
import org.junit.Test

class LegacyVideoTimingTest {
    @Test fun onlyExplicitPrivatePacketsAreAccepted() {
        for (mime in listOf(null, "video/x-vnd.on2.vp6f", "video/avc", "video/mpeg2",
            "video/x-ms-wmv", "video/x-qt-wmv", "audio/x-qt-wmv3", "video/x-qt-vp6a")) {
            assertEquals(0, legacyVideoCodec(mime))
        }
        val allowed = listOf("wmv1", "wmv2", "wmv3", "vc1", "msmpeg4v1", "msmpeg4v2",
            "msmpeg4v3", "vp6", "flv1", "mpeg1video", "mpeg2video")
        allowed.forEachIndexed { index, name ->
            assertEquals(index + 1, legacyVideoCodec("video/x-qt-" + name))
        }
    }

    @Test fun delayedReferenceFrameUsesPresentationOrderAndDrainsAtEos() {
        val clock = LegacyVideoTiming()
        val times = mutableListOf<Long>()
        val display = listOf(0L, 33_367L, 66_733L, 125_000L, 165_000L, 205_000L, 250_000L)
        val decoded = listOf(0, 3, 1, 2, 6, 4, 5)
        decoded.forEachIndexed { index, position ->
            clock.push(display[position])
            if (index > 0) times.add(clock.pop(display[index - 1]))
        }
        assertEquals(display.dropLast(1), times)
        times.add(clock.pop(Long.MIN_VALUE))
        assertEquals(display, times)
    }

    @Test fun monotoneDtsStillWorksWhenTheDecoderReturnsTimesOfReorderedPackets() {
        val clock = LegacyVideoTiming()
        clock.push(5_000_000L)
        val pictures = listOf(0L, 2L, 3L, 1L)
        val times = pictures.mapIndexed { i, frame ->
            if (i + 1 < pictures.size) clock.push(5_000_000L + (i + 1) * 40_000L)
            clock.pop(5_000_000L + frame * 40_000L)
        }
        assertEquals(listOf(5_000_000L, 5_040_000L, 5_080_000L, 5_120_000L), times)
    }

    @Test fun ordinaryPicturesPassThroughAndUnknownTimestampsUseDecodedTime() {
        val clock = LegacyVideoTiming()
        clock.push(-30_000L)
        assertEquals(-30_000L, clock.pop(Long.MIN_VALUE))
        clock.push(Long.MIN_VALUE + 1)
        assertEquals(5_000L, clock.pop(5_000L))
        clock.push(40_000L)
        assertEquals(40_000L, clock.pop(40_000L))
    }

    @Test(expected = IllegalStateException::class)
    fun noUnboundedQueueIfAStreamNeverProducesPictures() {
        val clock = LegacyVideoTiming()
        repeat(33) { clock.push(it.toLong()) }
    }
}
