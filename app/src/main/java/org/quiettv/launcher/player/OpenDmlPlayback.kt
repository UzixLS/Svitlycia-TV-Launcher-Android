package org.quiettv.launcher.player

import androidx.media3.common.C
import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import java.io.EOFException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * Interleave indexed AVI + AVIX packets from the same input. Positions are physical
 * chunk headers in this file, including for seeks beyond the original RIFF segment.
 * Only the extractor thread changes the cursors. SeekMap queries never depend on them.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class OpenDmlPlayback(tracks: List<OpenDmlTrack>, outputs: Map<Int, TrackOutput>) : SeekMap {
    private val streams = tracks.mapNotNull { track ->
        outputs[track.id]?.let { Stream(track, it) }
    }.toTypedArray()
    private val video = requireNotNull(streams.singleOrNull { it.track.video })
    private val keys = video.track.sizes.run {
        val indices = IntArray(count { it > 0 })
        require(indices.isNotEmpty())
        var n = 0
        for (i in this.indices) if (this[i] > 0) indices[n++] = i
        indices
    }
    private val duration = streams.maxOf { it.endUs }
    private val header = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
    private var current: Stream? = null
    private var remaining = 0
    private var previousEnd = 0L

    override fun isSeekable() = true
    override fun getDurationUs() = duration

    /** First indexed picture at or after a physical byte position. */
    fun videoTimeAt(position: Long): Long {
        val offsets = video.track.offsets
        var i = lowerBound(offsets.size) { offsets[it] >= position }
        while (i < offsets.size && video.track.sizes[i] == 0) i++
        return if (i < offsets.size) video.timeAt(i) else duration
    }

    // Compare the actual rounded PTS. Dividing by a truncated frame duration drifts
    // over a long movie, and the inverse scale can miss exact 24000/1001 boundaries.
    private fun keyAt(timeUs: Long): Int {
        val after = lowerBound(keys.size) { video.timeAt(keys[it]) > timeUs }
        return keys[maxOf(0, after - 1)]
    }

    override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
        val key = keyAt(timeUs)
        val pts = video.timeAt(key)
        var at = video.track.offsets[key]
        for (stream in streams) {
            if (stream === video) continue
            val i = stream.audioAt(pts)
            if (i < stream.count) at = minOf(at, stream.track.offsets[i])
        }
        return SeekMap.SeekPoints(SeekPoint(pts, at))
    }

    fun seek(position: Long, timeUs: Long) {
        current = null
        remaining = 0
        previousEnd = 0L
        val key = keyAt(if (timeUs == C.TIME_UNSET) videoTimeAt(position) else timeUs)
        val pts = video.timeAt(key)
        for (stream in streams) {
            stream.moveTo(if (stream === video) key else stream.audioAt(pts))
        }
    }

    private fun next(): Stream? {
        var first: Stream? = null
        for (stream in streams) {
            if (stream.index < stream.count && (first == null || stream.offset < first.offset)) {
                first = stream
            }
        }
        return first
    }

    fun read(input: ExtractorInput, holder: PositionHolder): Int {
        val stream = current ?: next() ?: return Extractor.RESULT_END_OF_INPUT
        val offset = stream.offset
        val size = stream.size
        val end = offset + 8L + size
        if (offset < previousEnd || (input.length >= 0L && end > input.length)) {
            malformed("Overlapping or truncated OpenDML chunk")
        }
        val wanted = if (current == null) offset else end - remaining
        val distance = wanted - input.position
        if (distance < 0L || distance > 256 * 1024L) {
            holder.position = wanted
            return Extractor.RESULT_SEEK
        }
        if (distance != 0L) input.skipFully(distance.toInt())
        if (current == null) {
            input.readFully(header.array(), 0, 8)
            val id = stream.track.id
            val kind = if (stream.track.video) {
                header.get(2) == 'd'.code.toByte() &&
                    (header.get(3) == 'c'.code.toByte() || header.get(3) == 'b'.code.toByte())
            } else {
                header.get(2) == 'w'.code.toByte() && header.get(3) == 'b'.code.toByte()
            }
            if (!kind || header.get(0).toInt() != '0'.code + id / 10 ||
                header.get(1).toInt() != '0'.code + id % 10 || header.getInt(4) != size
            ) malformed("OpenDML index does not match the chunk header")
            remaining = size
            current = stream
        }
        // A TrackOutput may consume just part of a chunk. Never buffer a full
        // picture here and never send a partial sample to the decoder.
        val n = stream.output.sampleData(input, remaining, false)
        if (n <= 0 || n > remaining) throw EOFException()
        remaining -= n
        if (remaining == 0) {
            val flags = if (stream.track.sizes[stream.index] > 0) C.BUFFER_FLAG_KEY_FRAME else 0
            stream.output.sampleMetadata(stream.ptsUs, flags, size, 0, null)
            previousEnd = end + (size and 1)
            stream.advance()
            current = null
        }
        return Extractor.RESULT_CONTINUE
    }

    private class Stream(val track: OpenDmlTrack, val output: TrackOutput) {
        val count = track.offsets.size
        private val fixed = !track.video && track.sampleSize > 0
        // A sparse byte prefix limits the extra memory for long, multi-language movies.
        private val prefix = if (fixed) LongArray(count / STRIDE + 1) else null
        private val multiplier = track.scale * 1_000_000L
        val endUs: Long
        var index = 0
            private set
        private var bytes = 0L
        val offset get() = track.offsets[index]
        val size get() = abs(track.sizes[index])
        val ptsUs get() = stamp(index, bytes)

        init {
            require(track.id in 0..99 && count > 0 && count == track.sizes.size)
            require(track.scale in 1..0xffffffffL && track.rate > 0 && track.start in 0..0xffffffffL)
            require(track.sampleSize >= 0)
            var total = 0L
            for (i in 0 until count) {
                val n = abs(track.sizes[i])
                require(n >= 0 && track.offsets[i] in 0..(Long.MAX_VALUE - n - 9))
                if (i > 0) require(track.offsets[i] >= track.offsets[i - 1])
                total += n
                if (prefix != null && (i + 1) % STRIDE == 0) prefix[(i + 1) / STRIDE] = total
            }
            // The legacy header can describe just the first RIFF. The complete
            // indexed packet count / byte total spans all AVIX segments.
            endUs = stamp(count, total)
            require(endUs in 1 until Long.MAX_VALUE)
            moveTo(0)
        }

        private fun bytesBefore(i: Int): Long {
            val sums = prefix ?: return 0L
            val block = i / STRIDE
            var value = sums[block]
            for (j in block * STRIDE until i) value += abs(track.sizes[j])
            return value
        }

        // VBR (dwSampleSize == 0) has one time unit per packet. Fixed-rate audio
        // uses the accumulated payload bytes, excluding headers and RIFF padding.
        private fun stamp(i: Int, bytes: Long): Long {
            val units = track.start + if (fixed) bytes / track.sampleSize else i.toLong()
            return Util.scaleLargeTimestamp(units, multiplier, track.rate)
        }

        fun timeAt(i: Int) = stamp(i, bytesBefore(i))

        fun audioAt(timeUs: Long): Int {
            if (timeUs >= endUs) return count
            val after = lowerBound(count) { timeAt(it) > timeUs }
            return nonEmpty(maxOf(0, after - 1))
        }

        // Empty picture entries hold the preceding frame for one extra time unit.
        private fun nonEmpty(from: Int): Int {
            var i = from
            while (i < count && track.sizes[i] == 0) i++
            return i
        }

        fun moveTo(i: Int) {
            index = nonEmpty(i)
            bytes = bytesBefore(index)
        }

        fun advance() {
            if (fixed) bytes += size
            index = nonEmpty(index + 1)
        }
    }

    private companion object {
        const val STRIDE = 64

        inline fun lowerBound(size: Int, matches: (Int) -> Boolean): Int {
            var lo = 0
            var hi = size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (matches(mid)) hi = mid else lo = mid + 1
            }
            return lo
        }

        fun malformed(reason: String): Nothing =
            throw ParserException.createForMalformedContainer(reason, null)
    }
}
