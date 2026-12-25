package org.quiettv.launcher.player

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.ForwardingTrackOutput
import androidx.media3.extractor.TrackOutput
import org.junit.Assert.assertEquals
import org.junit.Test

@androidx.annotation.OptIn(UnstableApi::class)
class AviAc3FramesTest {
    private val emitted = mutableListOf<Pair<Long, Int>>()
    private val sink = object : ForwardingTrackOutput(DiscardingTrackOutput()) {
        override fun sampleMetadata(
            timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?,
        ) {
            emitted.add(timeUs to size)
        }
    }
    private val output = AviAc3Frames(sink)
    private fun chunk(data: ByteArray, timeUs: Long) {
        output.sampleData(ParsableByteArray(data), data.size)
        output.sampleMetadata(timeUs, 0, data.size, 0, null)
    }
    // A header at 48 kHz, 192 kb/s and a zeroed payload. No audio decoding.
    private val packet = byteArrayOf(11, 119, 0, 0, 20, 64, 64).copyOf(768)

    @Test fun arbitraryInterleavingCanSplitTheHeaderAndThePayload() {
        output.format(Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AC3).build())
        chunk(byteArrayOf(5, 6, 11), 0L)
        chunk(packet.drop(1).toByteArray() + packet + packet.copyOf(751), 64_000L)
        assertEquals(listOf(0L to 768, 32_000L to 768), emitted)
        chunk(ByteArray(17), 77_500L)
        assertEquals(64_000L to 768, emitted.last())
    }

    @Test fun seekDropsIncompleteDataAndStartsANewClock() {
        output.format(Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AC3).build())
        chunk(packet.copyOf(512), 0L)
        output.reset(12_000_000L)
        chunk(ByteArray(256) + packet, 12_000_000L)
        assertEquals(listOf(12_000_000L to 768), emitted)
    }

    @Test fun unrelatedTrackRemainsUntouched() {
        output.format(Format.Builder().setSampleMimeType(MimeTypes.AUDIO_MPEG_L2).build())
        chunk(packet + packet, 777L)
        assertEquals(listOf(777L to 1536), emitted)
    }
}
