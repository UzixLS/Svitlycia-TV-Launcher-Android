package org.quiettv.launcher.player

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ForwardingExtractor
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.flv.FlvExtractor
import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

/** Only synthetic configuration and slice markers. */
@androidx.annotation.OptIn(UnstableApi::class)
class FlvAvcTest {
    private fun hex(text: String) = text.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun tag(type: Int, time: Int, payload: ByteArray): ByteArray =
        ByteBuffer.allocate(15 + payload.size).putInt((type shl 24) or payload.size)
            .putInt((time shl 8) or (time ushr 24)).put(ByteArray(3)).put(payload)
            .putInt(11 + payload.size).array()

    private val header = hex("464c5601050000000900000000")
    private val avc = hex("17000000000142001effe100096742001ef405819fda01000468ce3c80")
    private val config = header + tag(8, 0, hex("af001210")) + tag(9, 0, avc)
    private val key = hex("170100000000000003658884")
    private val start = config + tag(9, 0, key)
    private val video = start + tag(9, 5000, key) + tag(9, 9000, key)
    private fun memory(data: ByteArray) = object : PositionedInput {
        override fun size() = data.size.toLong()
        override fun read(buffer: ByteBuffer, position: Long): Int {
            val n = minOf(buffer.remaining(), data.size - position.toInt(), 31)
            buffer.put(data, position.toInt(), n)
            return n
        }
    }

    @Test fun noScriptUsesTheTailAndTimesMatchTheStockReaderOffset() {
        val movie = config + tag(9, 200, key) + tag(9, 5200, key) + tag(9, 9200, key)
        val index = requireNotNull(FlvAvcTags.index(memory(movie), C.TIME_UNSET))
        assertTrue(index.isSeekable)
        assertEquals(9_040_000L, index.durationUs)
        assertEquals(start.size.toLong(), index.getSeekPoints(5_000_000L).first.position)
        assertEquals(0L, index.getSeekPoints(4_999_999L).first.position)
    }

    @Test fun signedCompositionOffsetAndOnlyRealIdrPositions() {
        val earlier = hex("1701ffffd800000003658884")
        val film = start + tag(9, 5000, earlier) + tag(9, 7000, hex("170100000000000003418884"))
        val index = requireNotNull(FlvAvcTags.index(memory(film), 10_000_000L))
        assertTrue(index.isSeekable)
        assertEquals(4_960_000L, index.getSeekPoints(8_000_000).first.timeUs)
        assertEquals(start.size.toLong(), index.getSeekPoints(8_000_000).first.position)
    }

    @Test fun noSeekOnBadLengthWrongCodecOrMissingPreviousTagSize() {
        val wrongNal = hex("170100000000000080658884")
        for (next in listOf(tag(9, 8000, wrongNal), tag(9, 8000, avc),
            tag(9, 8000, key).apply { this[lastIndex] = 0 })) {
            val result = requireNotNull(FlvAvcTags.index(memory(start + next), 9_000_000L))
            assertFalse(result.isSeekable)
        }
        assertNull(FlvAvcTags.index(memory(header + tag(8, 0, hex("2f002100")) + tag(9, 0, avc) + video), 9_000_000L))
        assertNull(FlvAvcTags.index(memory(config + tag(9, 0, wrongNal)), 9_000_000L))
        for (n in video.indices) FlvAvcTags.index(memory(video.copyOf(n)), C.TIME_UNSET)
    }

    @Test fun delegateReceivesTheVerifiedTagAndKnownIndexNeverProbes() {
        var where = -1L
        var probes = 0
        var incoming: SeekMap = SeekMap.Unseekable(10_000_000)
        lateinit var supplied: SeekMap
        val delegate = object : ForwardingExtractor(FlvExtractor()) {
            override fun init(output: ExtractorOutput) { output.seekMap(incoming) }
            override fun seek(position: Long, timeUs: Long) { where = position }
            override fun read(input: ExtractorInput, seekPosition: PositionHolder) = Extractor.RESULT_END_OF_INPUT
        }
        val destination = object : ExtractorOutput {
            override fun track(id: Int, type: Int) = DiscardingTrackOutput()
            override fun endTracks() = Unit
            override fun seekMap(seekMap: SeekMap) { supplied = seekMap }
        }
        val wrapper = FlvAvc(delegate) { probes++; it(memory(video)) }
        wrapper.init(destination)
        assertTrue(supplied.isSeekable)
        assertEquals(1, probes)
        val holder = PositionHolder()
        val input = DefaultExtractorInput({ _, _, _ -> -1 }, 0, video.size.toLong())
        wrapper.seek(0, 5_200_000)
        assertEquals(Extractor.RESULT_SEEK, wrapper.read(input, holder))
        assertEquals(start.size.toLong(), holder.position)
        assertEquals(holder.position, where)
        incoming = supplied
        wrapper.init(destination)
        assertSame(incoming, supplied)
        assertEquals(1, probes)
    }
}
