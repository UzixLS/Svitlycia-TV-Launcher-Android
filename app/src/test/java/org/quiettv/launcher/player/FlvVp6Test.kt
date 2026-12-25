package org.quiettv.launcher.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ForwardingTrackOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.flv.FlvExtractor
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

/** Only synthetic headers and dummy bytes. No native decoder, file or Android context. */
@androidx.annotation.OptIn(UnstableApi::class)
class FlvVp6Test {
    private class Sink : ForwardingTrackOutput(DiscardingTrackOutput()) {
        lateinit var description: Format
        val frames = mutableListOf<ByteArray>()
        val times = mutableListOf<Long>()
        val markers = mutableListOf<Int>()
        override fun format(format: Format) { description = format }
        override fun sampleData(data: ParsableByteArray, length: Int) {
            frames.add(ByteArray(length).also { data.readBytes(it, 0, length) })
        }
        override fun sampleMetadata(
            timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?,
        ) {
            assertEquals(size, frames.last().size)
            assertEquals(0, offset)
            times.add(timeUs)
            markers.add(flags)
        }
    }

    private val video = Sink()
    private val audio = Sink()
    private lateinit var timeline: SeekMap
    private var ended = 0
    private val output = object : ExtractorOutput {
        override fun track(id: Int, type: Int) = if (type == C.TRACK_TYPE_VIDEO) video else audio
        override fun endTracks() { ended++ }
        override fun seekMap(seekMap: SeekMap) { timeline = seekMap }
    }

    private val header = byteArrayOf(70, 76, 86, 1, 5, 0, 0, 0, 9, 0, 0, 0, 0)
    private val key = byteArrayOf(0x14, 0x42, 0x30, 0x46, 15, 20, 15, 20, 0, 0)
    private val delta = byteArrayOf(0x24, 0x42, 0x80.toByte(), 0, 0)

    private fun bytes(block: DataOutputStream.() -> Unit): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use(block)
        return out.toByteArray()
    }

    private fun tag(type: Int, ms: Int, payload: ByteArray) = bytes {
        writeInt((type shl 24) or payload.size)
        writeInt((ms shl 8) or (ms ushr 24))
        write(byteArrayOf(0, 0, 0))
        write(payload)
        writeInt(payload.size + 11)
    }

    private fun input(data: ByteArray, start: Int = 0): DefaultExtractorInput {
        val reader = data.inputStream(start, data.size - start)
        return DefaultExtractorInput({ b, off, len -> reader.read(b, off, minOf(11, len)) },
            start.toLong(), data.size.toLong())
    }

    @Test fun reservedMuxerFlagRequiresACompleteValidatedVp6Key() {
        val prefix = header.clone().apply { this[4] = 13 } +
            tag(18, 0, byteArrayOf(1, 2)) + tag(8, 0, byteArrayOf(0x2f, 1, 2))
        val data = prefix + tag(9, 0, key)
        fun accepts(bytes: ByteArray) = FlvVp6(FlvExtractor()) { null }.sniff(input(bytes))
        assertTrue(accepts(data))
        assertFalse(accepts(data.clone().apply { this[12] = 1 }))
        assertFalse(accepts(data.clone().apply { this[lastIndex] = 0 }))
        assertFalse(accepts(data.copyOf(data.size - 1)))
        assertFalse(accepts(prefix + tag(9, 0, key.clone().apply { this[0] = 0x17 })))
        assertFalse(accepts(prefix + tag(9, 0, delta)))
    }

    private fun memory(data: ByteArray) = object : PositionedInput {
        override fun size() = data.size.toLong()
        override fun read(buffer: ByteBuffer, position: Long): Int {
            val count = minOf(data.size - position.toInt(), buffer.remaining(), 4096)
            if (count <= 0) return -1
            buffer.put(data, position.toInt(), count)
            return count
        }
    }

    private fun run(data: ByteArray, allowProbe: Boolean = true): FlvVp6 {
        val parser = FlvVp6(FlvExtractor()) { operation ->
            assertTrue("Unexpected index access", allowProbe)
            operation(memory(data))
        }
        val stream = input(data)
        assertTrue(parser.sniff(stream))
        assertEquals(0L, stream.position)
        stream.resetPeekPosition()
        parser.init(output)
        val holder = PositionHolder()
        while (parser.read(stream, holder) == Extractor.RESULT_CONTINUE) { }
        return parser
    }

    @Test fun packetHeadersAreRemovedAndOnlyOneCropByteReachesTheDecoder() {
        val mp3 = byteArrayOf(0x2f, 0xff.toByte(), 0xfb.toByte(), 0x90.toByte(), 0).copyOf(418)
        val movie = header + tag(8, 0, mp3) + tag(9, 7, key) + tag(9, 47, delta)
        run(movie)
        assertEquals(1, ended)
        assertEquals("video/x-vnd.on2.vp6f", video.description.sampleMimeType)
        assertEquals(316, video.description.width)
        assertEquals(238, video.description.height)
        assertArrayEquals(byteArrayOf(0x42), video.description.initializationData.single())
        assertArrayEquals(key.drop(2).toByteArray(), video.frames.first())
        assertArrayEquals(delta.drop(2).toByteArray(), video.frames.last())
        assertEquals(listOf(7_000L, 47_000L), video.times)
        assertEquals(listOf(C.BUFFER_FLAG_KEY_FRAME, 0), video.markers)
        assertEquals(44_100, audio.description.sampleRate)
        assertEquals(2, audio.description.channelCount)
        assertEquals(MimeTypes.AUDIO_MPEG, audio.description.sampleMimeType)
        assertArrayEquals(mp3.drop(1).toByteArray(), audio.frames.single())
        assertTrue(timeline.isSeekable)
        assertEquals(87_000L, timeline.durationUs)
    }

    @Test fun optionalCoefficientPartitionAndAacConfigurationUseTheirOwnHeaders() {
        val split = byteArrayOf(0x14, 0, 0x31, 0x46, 0, 24, 30, 40, 30, 40, 1, 0)
        val config = byteArrayOf(0xaf.toByte(), 0, 0x12, 0x10)
        val aac = byteArrayOf(0xaf.toByte(), 1, 7, 42, 91)
        run(header + tag(9, 0, split) + tag(8, 1, config) + tag(8, 41, aac))
        assertEquals(640, video.description.width)
        assertEquals(480, video.description.height)
        assertEquals(MimeTypes.AUDIO_AAC, audio.description.sampleMimeType)
        assertArrayEquals(byteArrayOf(0x12, 0x10), audio.description.initializationData.single())
        assertArrayEquals(byteArrayOf(7, 42, 91), audio.frames.single())
        assertEquals(41_000L, audio.times.single())
    }

    @Test fun stockAvcHandlingAndNonFlvSniffRemainIntact() {
        val parser = FlvVp6(FlvExtractor()) { fail("Unexpected probe"); null }
        assertFalse(parser.sniff(input("RIFF".toByteArray())))
        // AVC video-command tag is ignored by Media3's standard video reader.
        run(header + tag(9, 0, byteArrayOf(0x57, 2, 0, 0, 0)), allowProbe = false)
        assertEquals(1, ended)
        assertTrue(video.frames.isEmpty())
    }

    @Test fun malformedVp6KeyCannotAllocateArbitraryFrames() {
        assertNull(vp6Dimensions(key, 0, key.size - 1))
        assertNull(vp6Dimensions(key, 1, Int.MAX_VALUE))
        val bad = key.copyOf().apply { set(5, 0xff.toByte()) }
        assertNull(vp6Dimensions(bad, 0, bad.size))
        assertThrows(ParserException::class.java) { run(header + tag(9, 0, bad)) }
        val truncated = header + tag(9, 0, key).apply { set(1, 0x7f) }
        assertThrows(ParserException::class.java) { run(truncated) }
    }

    @Test fun boundsScriptAndUsesIndexedDurationWithoutReadingTheTail() {
        val script = bytes {
            writeByte(2); writeUTF("onMetaData"); writeByte(8); writeInt(2)
            writeUTF("duration"); writeByte(0); writeDouble(45.75)
            writeUTF("keyframes"); writeByte(3)
            for (field in listOf("times", "filepositions")) {
                writeUTF(field); writeByte(10); writeInt(2)
                writeByte(0); writeDouble(if (field == "times") 0.0 else 420.0)
                writeByte(0); writeDouble(if (field == "times") 4.0 else 880.0)
            }
            repeat(2) { writeShort(0); writeByte(9) }
        }
        val metadata = requireNotNull(FlvVp6Metadata.read(script, script.size))
        assertEquals(880L, metadata.estimate(4_000_001L))
        assertEquals(420L, metadata.estimate(3_999_999L))
        assertNull(FlvVp6Metadata.read(script, script.size - 1))
        run(header + tag(18, 0, script) + tag(9, 0, key), allowProbe = false)
        assertEquals(45_750_000L, timeline.durationUs)
    }

    @Test fun unindexedDistantSeekUsesVerifiedIntraFramesAndRejectsBrokenBoundaries() {
        val stream = ByteArrayOutputStream()
        stream.write(header)
        var at = 0L
        repeat(400) { i ->
            if (i == 350) at = stream.size().toLong()
            val payload = if (i % 10 == 0) key else delta
            stream.write(tag(9, i * 100, payload.copyOf(2000)))
        }
        val data = stream.toByteArray()
        val end = requireNotNull(flvEndUs(memory(data)))
        val index = FlvVp6Seek(end, data.size.toLong(), null)
        assertEquals(0L, index.getSeekPoints(35_500_000L).first.position)
        assertEquals(at, index.refine(35_500_000L, memory(data)))
        assertEquals(at, index.getSeekPoints(35_500_000L).first.position)
        data[at.toInt() + 2014] = 0
        val afterDamage = FlvVp6Seek(end, data.size.toLong(), null)
        assertEquals(at - 10 * 2015, afterDamage.refine(35_500_000L, memory(data)))
    }

    @Test fun smallProfileAndMpeg2AudioSeekThroughTheActualExtractorWithoutAnIndex() {
        // Sparse input with synthetic packet headers, no media or multi-megabyte allocation.
        val total = 27_500_000L
        val vp6 = byteArrayOf(20, 0, 120, 70, 15, 20, 15, 20, 0, 0)
        val mp3 = byteArrayOf(43, 0xff.toByte(), 0xf3.toByte(), 0x80.toByte(), 0).copyOf(209)
        val first = header + tag(8, 0, mp3) + tag(9, 0, vp6)
        val middle = tag(9, 149_960, vp6) + tag(9, 150_000, delta)
        val last = tag(9, 299_960, delta)
        val anchor = total / 2
        val blocks = listOf(0L to first, anchor to middle, (total - last.size) to last)
        var bytesRead = 0
        val remote = object : PositionedInput {
            override fun size() = total
            override fun read(buffer: ByteBuffer, position: Long): Int {
                if (position >= total) return -1
                val count = minOf(total - position, buffer.remaining().toLong()).toInt()
                val window = ByteArray(count)
                for ((offset, data) in blocks) {
                    val begin = maxOf(position, offset)
                    val end = minOf(position + count, offset + data.size)
                    if (end > begin) data.copyInto(window, (begin - position).toInt(),
                        (begin - offset).toInt(), (end - offset).toInt())
                }
                bytesRead += count
                buffer.put(window)
                return count
            }
        }
        fun stream(at: Long): DefaultExtractorInput {
            var next = at
            return DefaultExtractorInput({ bytes, offset, length ->
                remote.read(ByteBuffer.wrap(bytes, offset, length), next).also { if (it > 0) next += it }
            }, at, total)
        }
        val parser = FlvVp6(FlvExtractor()) { operation -> operation(remote) }
        val open = stream(0)
        assertTrue(parser.sniff(open))
        open.resetPeekPosition()
        parser.init(output)
        val holder = PositionHolder()
        repeat(2) { assertEquals(Extractor.RESULT_CONTINUE, parser.read(open, holder)) }
        assertEquals(320, video.description.width)
        assertEquals(240, video.description.height)
        assertArrayEquals(byteArrayOf(0), video.description.initializationData.single())
        assertArrayEquals(vp6.copyOfRange(2, vp6.size), video.frames.single())
        assertEquals(22_050, audio.description.sampleRate)
        assertEquals(2, audio.description.channelCount)
        assertEquals(MimeTypes.AUDIO_MPEG, audio.description.sampleMimeType)
        assertEquals(300_000_000L, timeline.durationUs)
        val target = 150_000_000L
        val previous = timeline.getSeekPoints(target).first.position
        assertEquals(0L, previous)
        parser.seek(previous, target)
        assertTrue(bytesRead < 4096)
        assertEquals(Extractor.RESULT_SEEK, parser.read(stream(previous), holder))
        assertEquals(anchor, holder.position)
        assertEquals(Extractor.RESULT_CONTINUE, parser.read(stream(anchor), holder))
        assertEquals(149_960_000L, video.times.last())
        assertEquals(C.BUFFER_FLAG_KEY_FRAME, video.markers.last())
        assertTrue(bytesRead < 256 * 1024)
    }
}
