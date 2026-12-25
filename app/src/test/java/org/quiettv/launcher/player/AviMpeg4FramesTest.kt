package org.quiettv.launcher.player

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@androidx.annotation.OptIn(UnstableApi::class)
class AviMpeg4FramesTest {
    private val frames = AviMpeg4Frames()

    private fun vop(type: Char) =
        byteArrayOf(0, 0, 1, 0xb6.toByte(), ("IPB".indexOf(type) shl 6).toByte(), 2, 3, 4)

    private fun put(type: Char, pts: Long) {
        val bytes = vop(type)
        frames.queue(ByteBuffer.wrap(bytes), 0, bytes.size, pts)
    }

    private fun queue(types: String, start: Long = 0L) =
        types.forEachIndexed { index, type -> put(type, start + index * 40_000L) }

    private fun checkOutput(indices: List<Int>, expected: List<Int>, start: Long = 0L) {
        assertEquals(expected.map { start + it * 40_000L }, indices.map { frames.output(start + it * 40_000L) })
    }

    @Test fun onlyHardwareMpeg4Part2FromAviIsEligible() {
        val format = Format.Builder().setSampleMimeType(MimeTypes.VIDEO_MP4V)
            .setContainerMimeType(MimeTypes.VIDEO_AVI).build()
        assertTrue(AviMpeg4Frames.applies(format, true))
        assertFalse(AviMpeg4Frames.applies(format, false))
        assertFalse(AviMpeg4Frames.applies(format.buildUpon().setContainerMimeType(MimeTypes.VIDEO_MP4).build(), true))
        assertFalse(AviMpeg4Frames.applies(format.buildUpon().setSampleMimeType(MimeTypes.VIDEO_H264).build(), true))
    }

    @Test fun interleavedInputAndOutputKeepFractionalTimestampsWithoutInventingAnInterval() {
        val base = 1_000_000_000_000L
        put('I', base)
        put('P', base + 41_708)
        assertEquals(base, frames.output(base))
        put('B', base + 83_416)
        assertEquals(base + 41_708, frames.output(base + 83_416))
        put('P', base + 125_125)
        assertEquals(base + 83_416, frames.output(base + 41_708))
        put('B', base + 166_833)
        assertEquals(base + 125_125, frames.output(base + 166_833))
        assertEquals(base + 166_833, frames.output(base + 125_125))
    }

    @Test fun multipleBFramesAndVariableGroupSizes() {
        queue("IPBBPBI")
        checkOutput(listOf(0, 2, 3, 1, 5, 4, 6), (0..6).toList())
    }

    @Test fun alreadyOrderedDecoderOutputAndGapsWithoutBFramesAreUnchanged() {
        queue("IPBBPBI")
        checkOutput((0..6).toList(), (0..6).toList())
        queue("IPPP", 600_000L)
        checkOutput(listOf(0, 2, 3), listOf(0, 2, 3), 600_000L)
    }

    @Test fun flushForgetsDelayedReferenceAndReusedInputTimes() {
        queue("IPBB")
        checkOutput(listOf(0, 2), listOf(0, 1))
        frames.reset()
        assertEquals(40_000L, frames.output(40_000L))
        queue("IPB")
        checkOutput(listOf(0, 2, 1), listOf(0, 1, 2))
    }

    @Test fun droppedReferenceDoesNotShiftTheRestOfTheMovie() {
        queue("IPBPBPB")
        // The delayed picture at 1 was discarded. The next reference at 3
        // is not a B-VOP, so resynchronize instead of consuming stale time 2.
        checkOutput(listOf(0, 2, 3, 4, 6, 5), listOf(0, 1, 3, 4, 5, 6))
    }

    @Test fun packedStreamStaysUntouchedAcrossFlush() {
        val two = vop('P') + vop('B')
        frames.queue(ByteBuffer.wrap(two), 0, two.size, 0)
        queue("PB", 40_000L)
        checkOutput(listOf(0, 2, 1), listOf(0, 2, 1))
        frames.reset()
        queue("IPB")
        checkOutput(listOf(0, 2, 1), listOf(0, 2, 1))
    }

    @Test fun scanRespectsBufferBoundariesAndNeverModifiesCodecData() {
        val prefix = vop('B') + byteArrayOf(0, 0, 1, 0x20, 7, 8)
        val bytes = prefix + vop('P') + vop('B')
        val buffer = ByteBuffer.allocateDirect(bytes.size).put(bytes)
        buffer.position(5)
        val limit = buffer.limit()
        frames.queue(buffer, 8, prefix.size, 70_000L)
        frames.queue(buffer.asReadOnlyBuffer(), prefix.size + 8, 8, 110_000L)
        assertEquals(70_000L, frames.output(110_000L))
        assertEquals(110_000L, frames.output(70_000L))
        assertEquals(5, buffer.position())
        assertEquals(limit, buffer.limit())
        val actual = ByteArray(bytes.size)
        buffer.duplicate().apply { position(0) }.get(actual)
        assertArrayEquals(bytes, actual)
    }

    @Test fun invalidMissingTinyOrNonMonotonicPacketsDoNotTriggerRotation() {
        val bytes = ByteBuffer.wrap(vop('P'))
        for ((offset, size) in listOf(-1 to 8, 0 to 7, 0 to Int.MAX_VALUE, Int.MAX_VALUE to 8, 1 to 8)) {
            frames.queue(bytes, offset, size, 0)
            put('B', 1)
            assertEquals(1L, frames.output(1))
        }
        frames.queue(null, 0, 8, 5)
        put('B', 8)
        assertEquals(8L, frames.output(8))
        put('P', 20)
        put('B', 10)
        assertEquals(10L, frames.output(10))
    }

    @Test fun unknownOutputAndQueueOverflowRecoverWithoutTimeDrift() {
        queue("IPB")
        assertEquals(98_555L, frames.output(98_555L))
        queue("P".repeat(90), 3_000_000L)
        assertEquals(3_000_000L, frames.output(3_000_000L))
        val end = 3_000_000L + 89 * 40_000L
        assertEquals(end, frames.output(end))
        queue("PB", 8_000_000L)
        checkOutput(listOf(1, 0), listOf(0, 1), 8_000_000L)
    }
}
