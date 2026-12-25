package org.quiettv.launcher.player

import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

@androidx.annotation.OptIn(UnstableApi::class)
class LegacyCursorTest {
    private val size = 4_000_000_000L
    private fun input(start: Long) = DefaultExtractorInput({ dst, at, n ->
        dst.fill(1, at, at + n)
        n
    }, start, size)

    private class Side : LegacyFile {
        var calls = 0
        var closes = 0
        override fun readAt(position: Long, bytes: ByteArray, size: Int): Int {
            bytes.fill(2, 0, size)
            calls++
            return size
        }
        override fun close() { closes++ }
    }

    @Test fun ordinaryPacketReadsAdvanceMedia3AndDoNotOpenASecondFile() {
        val cursor = LegacyCursor(size) { error("unexpected second file") }
        val stream = input(0)
        val block = ByteArray(65536)
        cursor.bind(stream)
        repeat(32) {
            assertEquals(65536, cursor.readAt(stream.position, block, block.size))
            assertNull(cursor.rejoin())
        }
        assertEquals(2_097_152L, stream.position)
        assertEquals(8, cursor.readAt(stream.position + 12, block, 8))
        assertEquals(2_097_172L, stream.position)
        cursor.unbind()
        assertEquals(-2, cursor.readAt(1, block, 1))
        cursor.close()
    }

    @Test fun backwardProbeDoesNotMovePlaybackButSustainedSeekRejoinsTheActualOffset() {
        val side = Side()
        val cursor = LegacyCursor(size) { side }
        val block = ByteArray(65536)
        val stream = input(65536)
        cursor.bind(stream)
        assertEquals(64, cursor.readAt(7, block, 64))
        assertNull(cursor.rejoin())
        assertEquals(65536L, stream.position)
        assertEquals(64, cursor.readAt(65536, block, 64))
        val far = 3_120_000_000L
        repeat(4) { assertEquals(65536, cursor.readAt(far + it * 65536, block, block.size)) }
        val offset = requireNotNull(cursor.rejoin())
        assertEquals(far + 262144L, offset)
        assertNull(cursor.rejoin())
        cursor.unbind()
        val fresh = input(offset)
        cursor.bind(fresh)
        assertEquals(block.size, cursor.readAt(offset, block, block.size))
        assertEquals(1, block.first().toInt())
        assertEquals(5, side.calls)
        cursor.unbind()
        cursor.close()
        cursor.close()
        assertEquals(1, side.closes)
        assertThrows(IOException::class.java) { cursor.bind(fresh) }
    }

    @Test fun eofAndFailuresHaveDistinctBoundedReturnCodes() {
        val cursor = LegacyCursor(size) { throw IOException() }
        val buf = ByteArray(64)
        cursor.bind(input(size - 4))
        assertEquals(4, cursor.readAt(size - 4, buf, 64))
        assertEquals(-1, cursor.readAt(size, buf, 64))
        assertFalse(cursor.failed)
        assertEquals(-2, cursor.readAt(0, buf, 64))
        assertTrue(cursor.failed)
        cursor.unbind()
        cursor.bind(input(0))
        assertEquals(-2, cursor.readAt(0, buf, 65))
        assertTrue(cursor.failed)
        cursor.close()
    }

    @Test fun mapIsNonBlockingAndKeepsTheTimeRequestForNativeKeyframeSeeking() {
        val map = LegacyTimeline(30_000_000L)
        assertTrue(map.isSeekable)
        assertEquals(30_000_000L, map.durationUs)
        assertEquals(0L, map.getSeekPoints(-10).first.timeUs)
        assertEquals(23_999_999L, map.getSeekPoints(23_999_999L).first.timeUs)
        assertEquals(29_999_999L, map.getSeekPoints(Long.MAX_VALUE).first.timeUs)
    }
}
