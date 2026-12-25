package org.quiettv.launcher.player

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ForwardingTrackOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.TrackOutput
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

@androidx.annotation.OptIn(UnstableApi::class)
class OpenDmlPlaybackTest {
    private class Sink(private val limit: Int = Int.MAX_VALUE) : ForwardingTrackOutput(DiscardingTrackOutput()) {
        val pts = mutableListOf<Long>()
        val flags = mutableListOf<Int>()
        val sizes = mutableListOf<Int>()
        var bytes = 0

        override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean): Int {
            val n = super.sampleData(input, minOf(length, limit), allowEndOfInput)
            if (n > 0) bytes += n
            return n
        }

        override fun sampleMetadata(
            timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?,
        ) {
            pts.add(timeUs)
            this.flags.add(flags)
            sizes.add(size)
        }
    }

    private fun chunk(id: String, size: Int) = ByteBuffer.allocate(8 + size + size % 2)
        .order(ByteOrder.LITTLE_ENDIAN).put(id.toByteArray()).putInt(size).array()

    private fun input(bytes: ByteArray, start: Long = 0L, length: Long = start + bytes.size): ExtractorInput {
        val stream = bytes.inputStream()
        return DefaultExtractorInput({ dst, at, n -> stream.read(dst, at, n) }, start, length)
    }

    private fun finish(playback: OpenDmlPlayback, input: ExtractorInput, holder: PositionHolder = PositionHolder()): Int {
        repeat(10_000) {
            val result = playback.read(input, holder)
            if (result != Extractor.RESULT_CONTINUE) return result
        }
        error("Packet reader made no progress")
    }

    @Test fun physicalOrderAcrossLargeGapWithPaddingEmptyFrameAndMultipleSoundtracks() {
        val later = 3_000_000_000L
        val first = chunk("00dc", 3) + chunk("01wb", 10) + chunk("02wb", 1) +
            chunk("00dc", 0) + chunk("00dc", 2) + chunk("01wb", 4) + chunk("02wb", 3)
        val second = chunk("00dc", 5) + chunk("01wb", 4) + chunk("02wb", 4)
        val tracks = listOf(
            OpenDmlTrack(0, longArrayOf(0, 40, 48, later), intArrayOf(3, 0, -2, 5), 1, 25, 0, 0, 3),
            OpenDmlTrack(1, longArrayOf(12, 58, later + 14), intArrayOf(10, 4, 4), 1, 50, 2, 0, 9),
            OpenDmlTrack(2, longArrayOf(30, 70, later + 26), intArrayOf(1, 3, 4), 1152, 48000, 0, 1, 3),
        )
        val video = Sink(2)
        val cbr = Sink(2)
        val vbr = Sink(2)
        val reader = OpenDmlPlayback(tracks, mapOf(0 to video, 1 to cbr, 2 to vbr))
        val holder = PositionHolder()
        val end = later + second.size
        assertEquals(Extractor.RESULT_SEEK, finish(reader, input(first, length = end), holder))
        assertEquals(later, holder.position)
        assertEquals(Extractor.RESULT_END_OF_INPUT, finish(reader, input(second, later)))
        assertEquals(listOf(0L, 80_000L, 120_000L), video.pts)
        assertEquals(listOf(C.BUFFER_FLAG_KEY_FRAME, 0, C.BUFFER_FLAG_KEY_FRAME), video.flags)
        assertEquals(listOf(3, 2, 5), video.sizes)
        assertEquals(10, video.bytes)
        assertEquals(listOf(0L, 100_000L, 140_000L), cbr.pts)
        assertEquals(listOf(24_000L, 48_000L, 72_000L), vbr.pts)
        assertEquals(180_000L, reader.durationUs)
        assertEquals(80_000L, reader.videoTimeAt(40))
        assertEquals(120_000L, reader.videoTimeAt(49))
        assertEquals(120_000L, reader.videoTimeAt(later))
        assertEquals(reader.durationUs, reader.videoTimeAt(later + 1))
    }

    @Test fun exactKeyBoundaryAtFractionalFrameRateAndLastNonKey() {
        val first = 2_500_000_000L
        val frames = 256_941
        val key = frames - 101
        val offsets = LongArray(frames) { first + 12L * it }
        val sizes = IntArray(frames) { if (it == 0 || it == key) 4 else -4 }
        val track = OpenDmlTrack(3, offsets, sizes, 1001, 24_000, 0, 0, frames.toLong(), video = true)
        val sink = Sink()
        val reader = OpenDmlPlayback(listOf(track), mapOf(3 to sink))
        val keyUs = key * 1_001_000_000L / 24_000
        assertTrue(reader.isSeekable)
        assertEquals(first, reader.getSeekPoints(-1).first.position)
        assertEquals(first, reader.getSeekPoints(keyUs - 1).first.position)
        assertEquals(offsets[key], reader.getSeekPoints(keyUs).first.position)
        assertEquals(keyUs, reader.getSeekPoints(reader.durationUs).first.timeUs)
        assertEquals(offsets[key], reader.getSeekPoints(Long.MAX_VALUE).first.position)
        assertEquals(frames * 1_001_000_000L / 24_000, reader.durationUs)
        reader.seek(offsets[key], reader.durationUs)
        val bytes = chunk("03db", 4)
        assertEquals(Extractor.RESULT_CONTINUE, reader.read(input(bytes, offsets[key]), PositionHolder()))
        assertEquals(listOf(keyUs), sink.pts)
        assertEquals(listOf(C.BUFFER_FLAG_KEY_FRAME), sink.flags)
    }

    @Test fun seekUsesByteClockOfLargeInitialAudioPacketAndSkipsEarlierPictures() {
        val count = 103
        val vs = LongArray(count)
        val audio = LongArray(count)
        val soundSizes = IntArray(count) { if (it == 0) 12_000 else 960 }
        val frames = IntArray(count) { if (it % 100 == 0) 2 else -2 }
        val file = ByteArrayOutputStream()
        repeat(count) {
            vs[it] = file.size().toLong()
            file.write(chunk("00dc", 2))
            audio[it] = file.size().toLong()
            file.write(chunk("01wb", soundSizes[it]))
        }
        val video = Sink()
        val sound = Sink()
        val tracks = listOf(
            OpenDmlTrack(0, vs, frames, 1, 25, 0, 0, count.toLong()),
            OpenDmlTrack(1, audio, soundSizes, 1, 24_000, 1, 0, 109_920),
        )
        val reader = OpenDmlPlayback(tracks, mapOf(0 to video, 1 to sound))
        val point = reader.getSeekPoints(4_080_000).first
        assertEquals(4_000_000L, point.timeUs)
        assertEquals(audio[88], point.position)
        val tail = file.toByteArray().copyOfRange(point.position.toInt(), file.size())
        reader.seek(point.position, 4_080_000)
        assertEquals(Extractor.RESULT_END_OF_INPUT, finish(reader, input(tail, point.position)))
        assertEquals(listOf(4_000_000L, 4_040_000L, 4_080_000L), video.pts)
        assertEquals(3_980_000L, sound.pts.first())
        assertEquals(4_540_000L, sound.pts.last())
        reader.seek(0, 0)
        val holder = PositionHolder()
        assertEquals(Extractor.RESULT_SEEK, reader.read(input(tail, point.position), holder))
        assertEquals(0L, holder.position)
    }

    @Test fun seekDropsPartiallyReadChunk() {
        val track = OpenDmlTrack(0, longArrayOf(0, 14), intArrayOf(6, 2), 1, 25, 0, 0, 2)
        val sink = Sink(2)
        val reader = OpenDmlPlayback(listOf(track), mapOf(0 to sink))
        val holder = PositionHolder()
        assertEquals(Extractor.RESULT_CONTINUE, reader.read(input(chunk("00dc", 6)), holder))
        assertTrue(sink.pts.isEmpty())
        reader.seek(14, 40_000L)
        assertEquals(Extractor.RESULT_END_OF_INPUT, finish(reader, input(chunk("00dc", 2), 14)))
        assertEquals(listOf(40_000L), sink.pts)
        assertEquals(listOf(2), sink.sizes)
    }

    @Test fun mismatchedHeaderAndTruncationRejectBeforeForwardingBytes() {
        val track = OpenDmlTrack(0, longArrayOf(0), intArrayOf(3), 1, 25, 0, 0, 1)
        for (invalid in listOf(
            chunk("02dc", 3), chunk("00wb", 3), chunk("00dc", 4), chunk("00dc", 3).copyOf(10),
        )) {
            val sink = Sink()
            val reader = OpenDmlPlayback(listOf(track), mapOf(0 to sink))
            assertThrows(IOException::class.java) { reader.read(input(invalid), PositionHolder()) }
            assertEquals(0, sink.bytes)
            assertTrue(sink.pts.isEmpty())
        }
    }
}
