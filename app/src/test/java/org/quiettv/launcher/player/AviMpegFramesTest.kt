package org.quiettv.launcher.player

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.ForwardingTrackOutput
import androidx.media3.extractor.TrackOutput
import java.io.EOFException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Synthetic headers and zero-filled payloads only. No decoder or media files are involved. */
@androidx.annotation.OptIn(UnstableApi::class)
class AviMpegFramesTest {
    private val frames = mutableListOf<ByteArray>()
    private val times = mutableListOf<Long>()
    private val sink = object : ForwardingTrackOutput(DiscardingTrackOutput()) {
        override fun sampleData(data: ParsableByteArray, length: Int) {
            frames.add(ByteArray(length).also { data.readBytes(it, 0, length) })
        }

        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) =
            sampleData(data, length)

        override fun sampleMetadata(
            timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?,
        ) {
            assertEquals(size, frames.last().size)
            assertEquals(0, offset)
            times.add(timeUs)
        }
    }
    private val output = AviMpegFrames(sink)

    private fun setup(mime: String = MimeTypes.AUDIO_MPEG_L2, rate: Int = 48_000, channels: Int = 1) {
        output.format(Format.Builder().setSampleMimeType(mime).setSampleRate(rate).setChannelCount(channels).build())
    }

    private fun packet(second: Int, third: Int, mode: Int, size: Int) =
        byteArrayOf(0xff.toByte(), second.toByte(), third.toByte(), mode.toByte()).copyOf(size)

    // MPEG-1 Layer II at 128 kb/s, 48 kHz mono.
    private val mono = packet(0xfd, 0x84, 0xc0, 384)

    private fun chunk(data: ByteArray, timeUs: Long) {
        output.sampleData(ParsableByteArray(data), data.size)
        output.sampleMetadata(timeUs, 0, data.size, 0, null)
    }

    @Test fun splitsTwentyOneMonoFramesAndContinuesPastTheOverlappingAviTimestamp() {
        setup()
        chunk(ByteArray(21 * mono.size) { mono[it % mono.size] }, 0)
        assertEquals(21, frames.size)
        frames.forEach { assertArrayEquals(mono, it) }
        assertEquals(48_384, frames.size * 1152 * 2)
        chunk(mono, 40_000)
        assertEquals(List(22) { it * 24_000L }, times)
    }

    @Test fun assemblesSplitSyncHeaderAndPayloadAcrossChunkBoundaries() {
        setup()
        chunk(byteArrayOf(5, 6, mono.first()), 8_000_000)
        chunk(mono.copyOfRange(1, 150), 8_010_000)
        assertTrue(times.isEmpty())
        chunk(mono.copyOfRange(150, mono.size) + mono.copyOf(200), 8_030_000)
        chunk(mono.copyOfRange(200, mono.size), 8_040_000)
        assertEquals(listOf(8_000_000L, 8_024_000L), times)
        frames.forEach { assertArrayEquals(mono, it) }
    }

    @Test fun stereoDataReaderCanDeliverShortReadsAcrossAFullInternalBuffer() {
        setup(channels = 2)
        val packet = packet(0xfd, 0xc4, 0, 768) // 256 kb/s
        val data = ByteArray(100 * packet.size) { packet[it % packet.size] }
        val stream = data.inputStream()
        val reader = DataReader { target, offset, length -> stream.read(target, offset, minOf(29, length)) }
        var pending = data.size
        while (pending > 0) {
            val read = output.sampleData(reader, pending, false)
            assertTrue(read > 0)
            pending -= read
        }
        output.sampleMetadata(0, 0, data.size, 0, null)
        assertEquals(100, frames.size)
        assertEquals(99L * 24_000L, times.last())
        frames.forEach { assertArrayEquals(packet, it) }
        assertEquals(C.RESULT_END_OF_INPUT, output.sampleData(reader, 5, true))
    }

    @Test fun layerThreeTracksRespectPaddingVariableBitrateAndFractionalFrameDurations() {
        setup(MimeTypes.AUDIO_MPEG, 44_100, 2)
        val first = packet(0xfb, 0x90, 0, 417) // 128 kb/s
        val padded = packet(0xfb, 0x92, 0, 418)
        val larger = packet(0xfb, 0xa0, 0, 522) // 160 kb/s
        chunk(first + padded + larger, 1_000_000L)
        assertEquals(listOf(417, 418, 522), frames.map { it.size })
        repeat(145) { chunk(first, 1_100_000L + it * 26_122L) }
        assertEquals(148, times.size)
        assertEquals(4_840_000L, times.last()) // 147 complete frames are exactly 3.84 s.
    }

    @Test fun mpegTwoLayerThreeUses576SamplesPerFrame() {
        setup(MimeTypes.AUDIO_MPEG, 22_050, 1)
        val lowRate = packet(0xf3, 0x80, 0xc0, 208)
        chunk(lowRate + lowRate, 0)
        assertEquals(listOf(0L, 576_000_000L / 22_050L), times)
    }

    @Test fun seekDropsIncompleteDataAndUsesTheFirstRealTimestampAsAnchor() {
        setup()
        chunk(mono.copyOf(240), 0)
        output.reset(10_000_000)
        chunk(mono.copyOfRange(240, mono.size) + mono, 9_864_000)
        assertEquals(listOf(9_864_000L), times)
        assertArrayEquals(mono, frames.single())
    }

    @Test fun skipsReservedFieldsWrongLayersAndFalseSyncInsideAnUnalignedPayload() {
        setup()
        val invalidBitrate = packet(0xfd, 0xf4, 0xc0, 4)
        val invalidRate = packet(0xfd, 0x8c, 0xc0, 4)
        val layerThree = packet(0xfb, 0x94, 0xc0, 384)
        chunk(invalidBitrate + invalidRate + layerThree + mono + byteArrayOf(1, 2) + mono + mono, 0)
        assertEquals(listOf(0L, 24_000L), times)
    }

    @Test fun unrelatedTrackPassesThroughAsOneOriginalChunk() {
        setup(MimeTypes.AUDIO_AC3)
        chunk(mono + mono, 555L)
        assertEquals(listOf(555L), times)
        assertArrayEquals(mono + mono, frames.single())
    }

    @Test(expected = EOFException::class)
    fun rejectsAnUnexpectedEndFromTheReader() {
        setup()
        output.sampleData(DataReader { _, _, _ -> C.RESULT_END_OF_INPUT }, 8, false)
    }
}
