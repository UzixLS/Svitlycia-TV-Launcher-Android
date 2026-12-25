package org.quiettv.launcher.player

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ForwardingTrackOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import java.io.EOFException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

internal data class TrackEnds(val videoMs: Long, val audioMs: Map<String, Long>)

/** A bounded, independent pass from a verified Matroska cue. The caller owns the channel. */
@androidx.annotation.OptIn(UnstableApi::class)
internal object PacketEnds {
    private const val HEAD_BYTES = 2L * 1024 * 1024
    private const val TAIL_BYTES = 6L * 1024 * 1024

    fun inspect(
        channel: FileChannel,
        declaredUs: Long,
        from: Long,
        cancelled: () -> Boolean,
    ): TrackEnds? = inspect(channel.positioned(), declaredUs, from, cancelled)

    fun inspect(
        channel: PositionedInput,
        declaredUs: Long,
        from: Long,
        cancelled: () -> Boolean,
    ): TrackEnds? = inspectWith(channel, declaredUs, from, cancelled) { size -> TailExtractor(size) }

    /** Separate the file/EOF contract from the framework-dependent extractor for host tests. */
    internal fun inspectWith(
        channel: FileChannel,
        declaredUs: Long,
        from: Long,
        cancelled: () -> Boolean,
        create: (Long) -> Extractor,
    ): TrackEnds? = inspectWith(channel.positioned(), declaredUs, from, cancelled, create)

    private fun inspectWith(
        channel: PositionedInput,
        declaredUs: Long,
        from: Long,
        cancelled: () -> Boolean,
        create: (Long) -> Extractor,
    ): TrackEnds? {
        return try {
            if (declaredUs <= 0 || from <= 0 || cancelled()) return null
            val size = channel.size()
            if (from >= size || size - from > TAIL_BYTES) return null
            val parser = create(size)
            try {
                val tracks = TracksAtEnd()
                parser.init(tracks)
                val head = Window(channel, 0, minOf(size, HEAD_BYTES), cancelled)
                val requested = PositionHolder()
                // MatroskaExtractor reads the track definitions before the first sample.
                // Cues are disabled here: the active player's seek map already supplied from.
                val header = DefaultExtractorInput(head, 0, size)
                try {
                    if (parser.read(header, requested) != Extractor.RESULT_CONTINUE) return null
                } catch (_: HeaderComplete) {
                    // The Matroska track table can precede many MiB of artwork or fonts.
                    // Exclude the attachments from the read budget and seek directly.
                }
                if (!tracks.ready) return null
                if (cancelled()) return null

                val bytes = Window(channel, from, size, cancelled)
                val tail = DefaultExtractorInput(bytes, from, size)
                val magic = ByteArray(4)
                tail.peekFully(magic, 0, magic.size)
                if (ByteBuffer.wrap(magic).int != 0x1F43B675) return null
                tail.resetPeekPosition()
                parser.seek(from, declaredUs)
                tracks.collecting = true
                repeat(100_000) {
                    if (cancelled()) return null
                    when (parser.read(tail, requested)) {
                        Extractor.RESULT_CONTINUE -> Unit
                        Extractor.RESULT_END_OF_INPUT -> {
                            if (!bytes.atEof || tail.position != size || channel.size() != size || cancelled()) return null
                            return tracks.finish()
                        }
                        else -> return null // A second seek would no longer describe one complete tail.
                    }
                }
                null
            } finally {
                parser.release()
            }
        } catch (_: Exception) {
            // Cancellation, malformed EBML, short reads and removal are all inconclusive.
            null
        }
    }

    // Media3 reads until the first sample in one synchronous call. The track-table
    // callback is the last safe point before it starts skipping potentially huge attachments.
    private class HeaderComplete : java.io.IOException()

    private class TailExtractor(private val size: Long) : MatroskaExtractor(
        DefaultSubtitleParserFactory(),
        MatroskaExtractor.FLAG_DISABLE_SEEK_FOR_CUES or MatroskaExtractor.FLAG_EMIT_RAW_SUBTITLE_DATA,
    ) {
        // Skip large metadata tables rather than rebuilding the index or parsing artwork.
        override fun getElementType(id: Int): Int = when (id) {
            0x1C53BB6B, 0x114D9B74, 0x1254C367, 0x1941A469, 0x1043A770 -> super.getElementType(0xEC)
            else -> super.getElementType(id)
        }

        override fun endMasterElement(id: Int) {
            super.endMasterElement(id)
            if (id == 0x1654AE6B) throw HeaderComplete() // Tracks
        }

        override fun startMasterElement(id: Int, contentPosition: Long, contentSize: Long) {
            if (contentSize < 0 || contentSize > size - contentPosition) throw EOFException()
            super.startMasterElement(id, contentPosition, contentSize)
        }

        override fun binaryElement(id: Int, contentSize: Int, input: ExtractorInput) {
            if (contentSize < 0 || contentSize > TAIL_BYTES || contentSize > size - input.position) throw EOFException()
            super.binaryElement(id, contentSize, input)
        }
    }

    /** Positional reads leave both the file cursor and the active player undisturbed. */
    private class Window(
        private val channel: PositionedInput,
        private var position: Long,
        private val limit: Long,
        private val cancelled: () -> Boolean,
    ) : DataReader {
        private val page = ByteBuffer.allocate(32 * 1024).apply { limit(0) }
        private var reads = 2048
        private var operations = 600_000
        var atEof = false
            private set

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (cancelled() || --operations < 0) throw EOFException()
            if (length == 0) return 0
            if (!page.hasRemaining()) {
                if (--reads < 0) throw EOFException()
                page.clear()
                val remaining = limit - position
                // Verify a physical EOF. Never treat a budget limit as a clean end.
                page.limit(if (remaining == 0L) 1 else minOf(remaining, page.capacity().toLong()).toInt())
                val count = channel.read(page, position)
                if (remaining == 0L && count == -1) {
                    atEof = true
                    return C.RESULT_END_OF_INPUT
                }
                if (count <= 0 || remaining == 0L) throw EOFException()
                position += count
                page.flip()
            }
            val count = minOf(length, page.remaining())
            page.get(buffer, offset, count)
            return count
        }
    }

    private class Stamps(val type: Int) {
        var id: String? = null
        private var first = -1L
        private var latest = -1L
        private var distinct = false

        fun record(timeUs: Long) {
            if (timeUs <= 0) return
            if (first < 0) first = timeUs
            if (first != timeUs) distinct = true
            latest = maxOf(latest, timeUs) // B-frames can be delivered out of presentation order.
        }

        fun endMs(padding: Long): Long? = if (distinct) latest / 1000 + padding else null
    }

    private class TracksAtEnd : ExtractorOutput {
        private val streams = mutableListOf<Stamps>()
        var ready = false
            private set
        var collecting = false

        override fun track(id: Int, type: Int): TrackOutput {
            if (type != C.TRACK_TYPE_VIDEO && type != C.TRACK_TYPE_AUDIO) return DiscardingTrackOutput()
            check(!collecting && streams.size < 256)
            val stamps = Stamps(type)
            streams.add(stamps)
            return object : ForwardingTrackOutput(DiscardingTrackOutput()) {
                override fun format(format: Format) {
                    stamps.id = format.id
                }

                override fun sampleMetadata(
                    timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?,
                ) {
                    if (collecting && size > 0) stamps.record(timeUs)
                }
            }
        }

        override fun endTracks() { ready = true }
        override fun seekMap(seekMap: SeekMap) = Unit

        fun finish(): TrackEnds? {
            val video = streams.filter { it.type == C.TRACK_TYPE_VIDEO }
                .mapNotNull { it.endMs(250) }.maxOrNull() ?: return null
            val audio = mutableMapOf<String, Long>()
            for (stream in streams) {
                if (stream.type != C.TRACK_TYPE_AUDIO) continue
                val id = stream.id?.takeIf { it.isNotBlank() } ?: continue
                val end = stream.endMs(100) ?: continue
                if (audio.put(id, end) != null) return null
            }
            return TrackEnds(video, audio)
        }
    }
}
