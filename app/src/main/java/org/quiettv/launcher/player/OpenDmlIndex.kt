package org.quiettv.launcher.player

import java.io.EOFException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.abs

/** Absolute RIFF chunk header positions. A negative size denotes a non-key sample. */
internal data class OpenDmlTrack(
    val id: Int,
    val offsets: LongArray,
    val sizes: IntArray,
    val scale: Long,
    val rate: Long,
    val sampleSize: Int,
    val start: Long,
    val length: Long,
    val video: Boolean = id == 0,
)

/**
 * OpenDML 1.02, standard index and super index (sections 3 and 5).
 * The input is the body of LIST hdrl, excluding its list type. The channel belongs
 * to the playback loader. This reader neither changes its cursor nor retains it.
 */
internal object OpenDmlIndex {
    private const val MAX_CHUNKS = 1_400_000
    private const val MAX_LEAVES = 1024
    private const val MAX_SEGMENTS = 128
    private const val MAX_STREAMS = 100
    private const val ENTRY_BYTES = 8
    private const val PAGE = 128 * 1024

    private fun fourcc(text: String): Int = text[0].code or (text[1].code shl 8) or
        (text[2].code shl 16) or (text[3].code shl 24)

    private val riff = fourcc("RIFF")
    private val avi = fourcc("AVI ")
    private val junk = fourcc("JUNK")
    private val avix = fourcc("AVIX")
    private val list = fourcc("LIST")
    private val movi = fourcc("movi")
    private val strl = fourcc("strl")
    private val strh = fourcc("strh")
    private val indx = fourcc("indx")
    private val vids = fourcc("vids")
    private val auds = fourcc("auds")

    private fun ByteBuffer.u32(at: Int): Long = getInt(at).toLong() and 0xffff_ffffL

    fun parse(header: ByteArray, offset: Int, length: Int, channel: FileChannel): List<OpenDmlTrack>? =
        parse(header, offset, length, channel.positioned())

    fun parse(header: ByteArray, offset: Int, length: Int, channel: PositionedInput): List<OpenDmlTrack>? {
        if (offset !in 0..header.size || length !in 1..(header.size - offset)) return null
        return try {
            val data = ByteBuffer.wrap(header, offset, length).slice().order(ByteOrder.LITTLE_ENDIAN)
            Parser(channel).parse(data)
        } catch (_: Exception) {
            // Unsupported layouts, short reads and removal all leave the normal player available.
            null
        }
    }

    private data class Span(val start: Long, val end: Long)
    private data class Leaf(val span: Span, val chunk: Int, val base: Long, val count: Int)
    private data class Probe(val at: Long, val chunk: Int, val size: Int)
    private class Parser(private val channel: PositionedInput) {
        private val size = channel.size()
        private val page = ByteBuffer.allocate(PAGE).order(ByteOrder.LITTLE_ENDIAN)
        private val cells = IntArray(PAGE / 4)
        private val movies = mutableListOf<Span>()
        private val segments = mutableListOf<Span>()
        private val indexes = mutableListOf<Span>()
        private val probes = mutableListOf<Probe>()
        private var entries = 0
        private var reads = 16_384

        fun parse(header: ByteBuffer): List<OpenDmlTrack> {
            containers()
            val tracks = mutableListOf<OpenDmlTrack>()
            var id = 0
            header.chunks(0, header.limit()) { type, body, end ->
                if (type == list && end - body >= 4 && header.getInt(body) == strl) {
                    require(id < MAX_STREAMS)
                    stream(header, id, body + 4, end)?.let(tracks::add)
                    id++ // Never renumber streams after an unsupported subtitle or data stream.
                }
            }
            require(tracks.any { it.video })
            validateLayout(tracks)
            // Check the endpoints of each stream. Seeking across the entire drive for
            // every standard-index page is expensive on a spinning disk. Playback checks
            // every physical header before sending its payload to TrackOutput.
            for (p in probes.sortedBy { it.at }) {
                val h = read(p.at, 8)
                require(h.getInt(0) == p.chunk && h.u32(4) == p.size.toLong())
            }
            require(channel.size() == size)
            return tracks
        }

        /** Walk the actual top-level RIFF/LIST sizes, never search payload for AVIX. */
        private fun containers() {
            var position = 0L
            while (position < size) {
                val root = read(position, 8)
                val type = root.getInt(0)
                val bytes = root.u32(4)
                require(bytes <= size - position - 8)
                val end = position + 8 + bytes
                if (type == junk && segments.size >= 2) {
                    // Some muxers align the whole file with one final, top-level JUNK.
                    require(size - end == (bytes and 1L))
                    break
                }
                require(segments.size < MAX_SEGMENTS && type == riff && bytes >= 4)
                require(read(position + 8, 4).getInt(0) == (if (position == 0L) avi else avix))
                segments.add(Span(position + 12, end))
                var at = position + 12
                var found = false
                while (at < end) {
                    require(end - at >= 8)
                    val h = read(at, 8)
                    val id = h.getInt(0)
                    val length = h.u32(4)
                    require(length <= end - at - 8)
                    val limit = at + 8 + length
                    if (id == list && length >= 4 && read(at + 8, 4).getInt(0) == movi) {
                        require(!found)
                        movies.add(Span(at + 12, limit))
                        found = true
                    }
                    at = limit + if (limit < end) length and 1L else 0L
                }
                require(found)
                position = end + if (end < size) bytes and 1L else 0L
            }
            require(segments.size >= 2)
        }

        private fun stream(data: ByteBuffer, id: Int, begin: Int, end: Int): OpenDmlTrack? {
            var header = -1
            var index = -1
            var indexEnd = -1
            data.chunks(begin, end) { type, body, limit ->
                when (type) {
                    strh -> {
                        require(header < 0 && limit - body >= 48)
                        header = body
                    }
                    indx -> {
                        require(index < 0)
                        index = body
                        indexEnd = limit
                    }
                }
            }
            require(header >= 0)
            val video = when (data.getInt(header)) {
                vids -> true
                auds -> false
                else -> return null
            }
            val scale = data.u32(header + 20)
            val rate = data.u32(header + 24)
            val start = data.u32(header + 28)
            val length = data.u32(header + 32)
            val sampleSize = data.getInt(header + 44)
            require(scale > 0 && rate > 0 && length > 0 && sampleSize >= 0)

            // AVISUPERINDEX. The allocated array can exceed nEntriesInUse.
            require(index >= 0 && indexEnd - index >= 24 && data.getInt(index) == 4)
            val count = data.getInt(index + 4)
            require(count in 1..(MAX_LEAVES - indexes.size) && count <= (indexEnd - index - 24) / 16)
            val chunk = data.getInt(index + 8)
            val digits = id.toString().padStart(2, '0')
            require(if (video) chunk == fourcc(digits + "dc") || chunk == fourcc(digits + "db")
                    else chunk == fourcc(digits + "wb"))
            val ix = fourcc("ix$digits")
            val leaves = ArrayList<Leaf>(count)
            var total = 0
            repeat(count) { i ->
                val row = index + 24 + i * 16
                val at = data.getLong(row)
                val full = data.u32(row + 8)
                require(at >= 0 && at and 1L == 0L && full >= 32 && full <= size - at)
                require(segments.any { at >= it.start && at + full <= it.end })
                val h = read(at, 32)
                // AVISTDINDEX, wLongsPerEntry=2, subtype=0, type=AVI_INDEX_OF_CHUNKS.
                require(h.getInt(0) == ix && h.u32(4) + 8 == full && h.getInt(8) == 0x01000002)
                val n = h.getInt(12)
                require(n in 1..(MAX_CHUNKS - entries) && n <= (full - 32) / ENTRY_BYTES)
                require(h.getInt(16) == chunk)
                val base = h.getLong(20)
                require(base in 0L..size)
                val span = Span(at, at + full)
                indexes.add(span)
                leaves.add(Leaf(span, chunk, base, n))
                entries += n
                total += n
            }
            val track = OpenDmlTrack(id, LongArray(total), IntArray(total), scale, rate, sampleSize, start, length, video)
            decode(leaves, track)
            return track
        }

        private fun decode(leaves: List<Leaf>, track: OpenDmlTrack) {
            var cursor = 0
            var previousEnd = 0L
            val offsets = track.offsets
            val sizes = track.sizes
            val fileSize = size
            val words = cells
            for (leaf in leaves) {
                val base = leaf.base
                var done = 0
                while (done < leaf.count) {
                    val count = minOf(PAGE / ENTRY_BYTES, leaf.count - done)
                    val data = read(leaf.span.start + 32 + done * ENTRY_BYTES, count * ENTRY_BYTES)
                    // Unpack a whole page at once. Per-word ByteBuffer checks and
                    // object dispatch are expensive on 32-bit TV devices.
                    data.asIntBuffer().get(words, 0, count * 2)
                    var cell = 0
                    while (cell < count * 2) {
                        val delta = words[cell++].toLong() and 0xffff_ffffL
                        require(delta <= fileSize - base)
                        // OpenDML points to the payload, whereas the playback loop reads its header.
                        val at = base + delta - 8
                        val raw = words[cell++]
                        val bytes = raw and Int.MAX_VALUE
                        require(at >= previousEnd && at and 1L == 0L && bytes <= fileSize - at - 8)
                        require(bytes > 0 || track.video)
                        offsets[cursor] = at
                        sizes[cursor] = if (raw < 0) -bytes else bytes
                        if (cursor == 0 || cursor == offsets.lastIndex) {
                            probes.add(Probe(at, leaf.chunk, bytes))
                        }
                        previousEnd = at + 8 + bytes
                        cursor++
                    }
                    done += count
                }
            }
        }

        /**
         * Each stream is strictly ordered and disjoint after decode(). Find the
         * boundaries of movi/ix## in those sorted arrays instead of interleaving
         * hundreds of thousands of packets a second time on the startup path.
         * OpenDmlPlayback checks physical headers and cross-stream overlap as it reads.
         */
        private fun validateLayout(tracks: List<OpenDmlTrack>) {
            indexes.sortBy { it.start }
            for (i in 1 until indexes.size) require(indexes[i - 1].end <= indexes[i].start)
            var laterMedia = false
            for (track in tracks) {
                val offsets = track.offsets
                fun boundary(position: Long): Int {
                    val hit = offsets.binarySearch(position)
                    return if (hit >= 0) hit else hit.inv()
                }
                fun end(i: Int) = offsets[i] + 8 + abs(track.sizes[i])
                var first = 0
                for ((i, movie) in movies.withIndex()) {
                    val until = boundary(movie.end)
                    if (until == first) continue
                    require(offsets[first] >= movie.start && end(until - 1) <= movie.end)
                    if (i > 0) laterMedia = true
                    first = until
                }
                require(first == offsets.size)
                for (ix in indexes) {
                    val previous = boundary(ix.end) - 1
                    require(previous < 0 || end(previous) <= ix.start)
                }
            }
            require(laterMedia)
        }

        private inline fun ByteBuffer.chunks(begin: Int, end: Int, visit: (Int, Int, Int) -> Unit) {
            var at = begin
            while (at < end) {
                require(end - at >= 8)
                val length = u32(at + 4)
                val body = at + 8
                require(length <= end - body)
                val limit = body + length.toInt()
                visit(getInt(at), body, limit)
                at = limit + if (limit < end) (length.toInt() and 1) else 0
            }
        }

        /** One reusable little-endian page. Consume the returned bytes before the next read. */
        private fun read(at: Long, length: Int): ByteBuffer {
            require(at >= 0 && length in 1..PAGE && length <= size - at)
            page.clear()
            page.limit(length)
            while (page.hasRemaining()) {
                if (--reads < 0 || Thread.currentThread().isInterrupted ||
                    channel.read(page, at + page.position()) <= 0
                ) throw EOFException()
            }
            page.flip()
            return page
        }
    }
}
