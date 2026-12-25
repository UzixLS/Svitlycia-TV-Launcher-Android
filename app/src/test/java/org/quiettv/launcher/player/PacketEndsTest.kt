package org.quiettv.launcher.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.TrackOutput
import java.io.EOFException
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Use a scripted extractor for packet events on the JVM. The positional reader, Media3
 * ExtractorInput, output adapters, EOF checks and cancellation are the production code.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class PacketEndsTest {
    @get:Rule val folder = TemporaryFolder()

    private val declared = 3_600_000_000L
    private val from = 64L

    private fun channel(validCluster: Boolean = true): FileChannel {
        val file = folder.newFile()
        val bytes = ByteArray(72 * 1024)
        if (validCluster) byteArrayOf(0x1f, 0x43, 0xb6.toByte(), 0x75).copyInto(bytes, from.toInt())
        file.writeBytes(bytes)
        return FileChannel.open(file.toPath(), StandardOpenOption.READ)
    }

    private class Events(private val tail: Events.(ExtractorInput) -> Int) : Extractor {
        private lateinit var output: ExtractorOutput
        private val tracks = mutableMapOf<String, TrackOutput>()
        var released = false
        var inTail = false
        private val scratch = ByteArray(8192)

        override fun init(output: ExtractorOutput) { this.output = output }
        override fun sniff(input: ExtractorInput) = true
        override fun seek(position: Long, timeUs: Long) { inTail = true }
        override fun release() { released = true }

        override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
            if (inTail) return tail(this, input)
            input.readFully(scratch, 0, 4)
            fun stream(index: Int, type: Int, id: String) {
                val track = output.track(index, type)
                track.format(Format.Builder().setId(id).build())
                tracks[id] = track
            }
            stream(1, C.TRACK_TYPE_VIDEO, "main")
            stream(2, C.TRACK_TYPE_VIDEO, "second")
            stream(3, C.TRACK_TYPE_AUDIO, "original")
            stream(4, C.TRACK_TYPE_AUDIO, "commentary")
            stream(5, C.TRACK_TYPE_AUDIO, "missing")
            stream(6, C.TRACK_TYPE_TEXT, "subtitle")
            output.endTracks()
            // Header samples must not count towards either the last PTS or the minimum.
            packet("main", 3_500_000_000L)
            packet("missing", 3_500_000_000L)
            return Extractor.RESULT_CONTINUE
        }

        fun packet(track: String, timeUs: Long, size: Int = 1) {
            tracks.getValue(track).sampleMetadata(timeUs, 0, size, 0, null)
        }

        fun video() {
            packet("main", 1_449_000_000)
            packet("main", 1_450_000_000)
            packet("main", 1_449_960_000) // Non-monotone presentation order.
        }

        fun eof(input: ExtractorInput): Int {
            while (input.read(scratch, 0, scratch.size) != C.RESULT_END_OF_INPUT) {
                // Consume only the synthetic bytes.
            }
            return Extractor.RESULT_END_OF_INPUT
        }
    }

    private fun inspect(events: Events, cancelled: () -> Boolean = { false }): TrackEnds? =
        channel().use { file ->
            file.position(17)
            val result = PacketEnds.inspectWith(file, declared, from, cancelled) { events }
            assertEquals(17L, file.position())
            assertTrue(file.isOpen)
            assertTrue(events.released)
            result
        }

    @Test fun usesMaxPtsAcrossVideosAndIndividualFormatIdsForAudio() {
        val result = inspect(Events { input ->
            video()
            packet("second", 1_420_000_000)
            packet("second", 1_421_000_000)
            packet("original", 1_447_000_000)
            packet("original", 1_449_500_000)
            packet("commentary", 1_348_000_000)
            packet("commentary", 1_349_000_000)
            packet("missing", 1_450_000_000)
            packet("subtitle", 2_500_000_000L)
            eof(input)
        })
        assertEquals(TrackEnds(1_450_250, mapOf("original" to 1_449_600L, "commentary" to 1_349_100L)), result)
    }

    @Test fun videoCanSucceedWithoutAnyAudioEvidence() {
        val result = inspect(Events { input ->
            video()
            packet("second", 1_460_000_000)
            packet("second", 1_465_000_000)
            packet("original", 1_449_500_000)
            packet("original", 1_449_500_000)
            eof(input)
        })
        assertEquals(TrackEnds(1_465_250, emptyMap()), result)
    }

    @Test fun needsTwoRealVideoTimestampsInTheSameStream() {
        assertNull(inspect(Events { input ->
            packet("main", C.TIME_UNSET)
            packet("main", 1_000_000, size = 0)
            packet("main", 1_900_000)
            packet("main", 1_900_000)
            packet("second", 2_000_000)
            packet("original", 2_000_000)
            packet("original", 2_001_000)
            eof(input)
        }))
        assertNull(inspect(Events { input -> eof(input) }))
    }

    @Test fun prematureEndUnexpectedSeekAndTruncationInvalidateAllMeasurements() {
        assertNull(inspect(Events { video(); Extractor.RESULT_END_OF_INPUT }))
        assertNull(inspect(Events { video(); Extractor.RESULT_SEEK }))
        assertNull(inspect(Events { video(); throw EOFException() }))
        assertNull(inspect(Events { input ->
            video()
            input.skipFully((input.length - input.position).toInt())
            Extractor.RESULT_END_OF_INPUT // Claimed the last byte, never checked for a real EOF.
        }))
    }

    @Test fun cancellationInsideAPacketReadDiscardsThePartialResult() {
        var stop = false
        assertNull(inspect(Events { input ->
            video()
            stop = true
            eof(input)
        }) { stop })
    }

    @Test fun refusesUnverifiedStartsInvalidWindowsAndClosedInputs() {
        val events = Events { input -> video(); eof(input) }
        val invalid = channel(validCluster = false)
        invalid.use {
            assertNull(PacketEnds.inspectWith(it, declared, from, { false }) { events })
            assertTrue(!events.inTail)
            assertNull(PacketEnds.inspect(it, declared, from) { true })
            assertNull(PacketEnds.inspect(it, 0, from) { false })
            assertNull(PacketEnds.inspect(it, declared, Long.MAX_VALUE) { false })
            assertNull(PacketEnds.inspect(it, declared, 0L) { false })
        }
        assertNull(PacketEnds.inspect(invalid, declared, from) { false })
    }
}
