package org.quiettv.launcher.player

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.NonReadableChannelException
import java.util.TreeMap

internal data class ClusterPoint(val position: Long, val timeUs: Long)

/**
 * Sparse index for a finite local Matroska segment with no usable Cues.
 * Positions always refer to an actual Cluster ID, never an estimated byte offset.
 * The caller owns the channel. All reads are positional and outside the cache lock.
 */
internal class MatroskaClusters private constructor(
    private val fileSize: Long,
    private val durationUs: Long,
    private val segment: Element,
    private val scaleNs: Long,
    first: Cluster,
    second: Cluster,
) {
    private val cache = TreeMap<Long, Cluster>().apply {
        put(first.time, first)
        put(second.time, second)
    }
    private val recent = ArrayDeque<Long>()

    // Clamp requests before the first timestamp to the first real cluster.
    fun known(timeUs: Long): ClusterPoint = synchronized(cache) {
        (cache.floorEntry(timeUs) ?: cache.firstEntry()).value.point
    }

    private fun bounds(time: Long): Pair<Cluster, Cluster?> = synchronized(cache) {
        val low = (cache.floorEntry(time) ?: cache.firstEntry()).value
        low to cache.higherEntry(low.time)?.value
    }

    private fun remember(candidate: Cluster): Boolean = synchronized(cache) {
        cache[candidate.time]?.let { return it == candidate }
        val before = cache.lowerEntry(candidate.time)?.value ?: return false
        val after = cache.higherEntry(candidate.time)?.value
        if (before.end > candidate.start || after != null && candidate.end > after.start) return false
        // Keep the first two anchors permanently and bound memory across repeated seeks.
        if (recent.size >= 1024) cache.remove(recent.removeFirst())
        cache[candidate.time] = candidate
        recent.addLast(candidate.time)
        true
    }

    /** IO thread only. If the read budget expires, retain the closest proven lower bound. */
    fun floor(channel: FileChannel, timeUs: Long): ClusterPoint = floor(channel.positioned(), timeUs)

    fun floor(channel: PositionedInput, timeUs: Long): ClusterPoint {
        val target = timeUs.coerceIn(0L, durationUs - 1)
        try {
            if (channel.size() != fileSize) return known(target)
            val reader = Reader(channel, fileSize)
            var scans = 0
            var walks = 0
            var scanFailed = false
            repeat(48) {
                val (low, high) = bounds(target)
                val limit = high?.start ?: segment.end
                val upperTime = high?.time ?: durationUs
                if (low.time >= target || low.end >= limit) return low.point

                val fraction = (target - low.time).toDouble() / (upperTime - low.time)
                val estimate = low.start + ((limit - low.start) * fraction).toLong()
                // For nearby targets follow the exact EBML size chain, skipping entire
                // payloads. Also use this path for sparse files and when a scan missed.
                if (walks < 32 && (estimate <= low.end + NEAR || scanFailed || scans >= 8)) {
                    val header = reader.nextLevel(low.end, segment.end) ?: return low.point
                    if (header.start >= limit || header.id != CLUSTER) return low.point
                    val next = reader.cluster(header, segment, scaleNs, durationUs, low) ?: return low.point
                    if (next.time <= low.time || !remember(next)) return low.point
                    if (next.time > target) return low.point
                    walks++
                } else {
                    if (scans >= 8 || scanFailed) return low.point
                    scans++
                    val margin = minOf(LOOK_BEHIND, (low.end - low.start) * 2)
                    val from = (estimate - margin).coerceIn(low.end, limit)
                    val found = reader.search(from, limit, low, high, segment, scaleNs, durationUs)
                        ?: reader.search(maxOf(low.end, from - SCAN_SPAN), from, low, high, segment, scaleNs, durationUs)
                    if (found == null) {
                        scanFailed = true
                    } else {
                        if (!remember(found.first)) return low.point
                        remember(found.second)
                    }
                }
            }
        } catch (_: IOException) {
            // The drive may disappear between any two reads.
        } catch (_: NonReadableChannelException) {
            // Never reopen a descriptor or substitute a different source.
        }
        return known(target)
    }

    companion object {
        private const val NEAR = 1_048_576L
        private const val LOOK_BEHIND = 393_216L
        private const val SCAN_SPAN = 4_194_304L
        private const val EBML = 0x1A45DFA3
        private const val SEGMENT = 0x18538067
        private const val INFO = 0x1549A966
        private const val CLUSTER = 0x1F43B675
        private const val TAGS = 0x1254C367
        private const val CUES = 0x1C53BB6B
        private const val SEEK_HEAD = 0x114D9B74
        private const val TRACKS = 0x1654AE6B
        private const val ATTACHMENTS = 0x1941A469
        private const val CHAPTERS = 0x1043A770
        private const val VOID = 0xEC
        private const val CRC = 0xBF

        fun open(channel: FileChannel, durationUs: Long): MatroskaClusters? = open(channel.positioned(), durationUs)

        fun open(channel: PositionedInput, durationUs: Long): MatroskaClusters? {
            if (durationUs !in 1L..(Long.MAX_VALUE / 1000)) return null
            return try {
                val size = channel.size()
                if (size <= 0) null else Reader(channel, size).open(durationUs)
            } catch (_: IOException) {
                null
            } catch (_: NonReadableChannelException) {
                null
            }
        }
    }

    private data class Element(val id: Int, val start: Long, val body: Long, val end: Long)
    private data class Cluster(val point: ClusterPoint, val end: Long) {
        val time get() = point.timeUs
        val start get() = point.position
    }

    private class Reader(private val channel: PositionedInput, private val size: Long) {
        private val page = ByteBuffer.allocate(192)
        private var pageStart = -1L
        private var pageEnd = -1L
        private val window by lazy { ByteBuffer.allocate(64 * 1024) }
        private var calls = 320
        private var scanBytes = 12 * 1024 * 1024
        private var candidates = 64

        private fun fill(buffer: ByteBuffer, start: Long, count: Int): Boolean {
            if (start < 0 || count <= 0 || count > size - start) return false
            buffer.clear()
            buffer.limit(count)
            while (buffer.hasRemaining()) {
                if (calls-- <= 0 || channel.read(buffer, start + buffer.position()) <= 0) return false
            }
            return true
        }

        private fun byte(at: Long): Int? {
            if (at !in 0 until size) return null
            if (at < pageStart || at >= pageEnd) {
                pageEnd = -1
                val count = minOf(page.capacity().toLong(), size - at).toInt()
                if (!fill(page, at, count)) return null
                pageStart = at
                pageEnd = at + count
            }
            return page.get((at - pageStart).toInt()).toInt() and 255
        }

        private fun width(first: Int) = Integer.numberOfLeadingZeros(first) - 23

        /** Strip the marker from size VINTs only. Reject unknown lengths and crossing a parent. */
        private fun element(at: Long, limit: Long): Element? {
            if (at < 0 || at >= limit) return null
            val first = byte(at) ?: return null
            val idWidth = width(first)
            if (idWidth !in 1..4 || limit - at <= idWidth) return null
            var id = first
            for (i in 1 until idWidth) id = (id shl 8) or (byte(at + i) ?: return null)
            val marker = byte(at + idWidth) ?: return null
            val n = width(marker)
            if (n !in 1..8 || limit - at < idWidth + n) return null
            var length = (marker and (255 ushr n)).toLong()
            for (i in 1 until n) length = (length shl 8) or (byte(at + idWidth + i) ?: return null).toLong()
            val body = at + idWidth + n
            if (length == (1L shl (7 * n)) - 1 || length > limit - body) return null
            return Element(id, at, body, body + length)
        }

        private fun unsigned(e: Element): Long? {
            if (e.end - e.body !in 1L..8L) return null
            var value = 0L
            for (at in e.body until e.end) {
                if (value > (Long.MAX_VALUE ushr 8)) return null
                value = (value shl 8) or (byte(at) ?: return null).toLong()
            }
            return value
        }

        private inline fun fields(parent: Element, visit: (Element) -> Unit): Boolean {
            var next = parent.body
            repeat(96) {
                if (next == parent.end) return true
                val child = element(next, parent.end) ?: return false
                visit(child)
                next = child.end
            }
            return next == parent.end
        }

        fun nextLevel(position: Long, end: Long): Element? {
            var at = position
            repeat(16) {
                val e = element(at, end) ?: return null
                if (e.id != VOID && e.id != CRC) return e
                at = e.end
            }
            return null
        }

        fun open(duration: Long): MatroskaClusters? {
            val ebml = element(0, size)?.takeIf { it.id == EBML } ?: return null
            var validDoc = false
            fields(ebml) { e ->
                if (e.id == 0x4282) {
                    if (validDoc) return null
                    validDoc = listOf("matroska", "webm").any { doc ->
                        e.end - e.body == doc.length.toLong() && doc.indices.all { byte(e.body + it) == doc[it].code }
                    }
                    if (!validDoc) return null
                }
            } || return null
            if (!validDoc) return null
            val segment = nextLevel(ebml.end, size)?.takeIf { it.id == SEGMENT } ?: return null
            var scale: Long? = null
            var at = segment.body
            repeat(96) {
                val e = nextLevel(at, segment.end) ?: return null
                when (e.id) {
                    INFO -> {
                        if (scale != null) return null
                        var explicit: Long? = null
                        fields(e) { child ->
                            if (child.id == 0x2AD7B1) {
                                if (explicit != null) return null
                                explicit = unsigned(child)?.takeIf { it > 0 } ?: return null
                            }
                        } || return null
                        scale = explicit ?: 1_000_000L
                    }
                    SEEK_HEAD, TRACKS, TAGS, CUES, ATTACHMENTS, CHAPTERS -> Unit
                    CLUSTER -> {
                        val ns = scale ?: return null
                        val first = cluster(e, segment, ns, duration, null) ?: return null
                        val following = nextLevel(first.end, segment.end) ?: return null
                        val second = cluster(following, segment, ns, duration, first) ?: return null
                        if (second.time <= first.time) return null
                        return MatroskaClusters(size, duration, segment, ns, first, second)
                    }
                    else -> return null
                }
                at = e.end
            }
            return null
        }

        private fun block(e: Element): Boolean {
            val first = byte(e.body) ?: return false
            val n = width(first)
            if (n !in 1..8 || e.end - e.body < n + 4) return false
            var track = (first and (255 ushr n)).toLong()
            for (i in 1 until n) track = (track shl 8) or (byte(e.body + i) ?: return false).toLong()
            val flags = byte(e.body + n + 2) ?: return false
            return track > 0 && (flags and 0x70) == 0
        }

        private fun group(e: Element): Boolean {
            fields(e) { if (it.id == 0xA1) return block(it) }
            return false
        }

        /** Check structural fields and the first block; do not read frame payloads. */
        fun cluster(e: Element, segment: Element, scale: Long, duration: Long, previous: Cluster?): Cluster? {
            if (e.id != CLUSTER) return null
            var timestamp: Long? = null
            fields(e) { field ->
                when (field.id) {
                    0xE7 -> {
                        if (timestamp != null) return null
                        val ticks = unsigned(field) ?: return null
                        if (ticks > Long.MAX_VALUE / scale) return null
                        timestamp = ticks * scale / 1000L
                    }
                    0xA7 -> if (unsigned(field) != e.start - segment.body) return null
                    0xAB -> {
                        val priorSize = unsigned(field) ?: return null
                        if (previous != null && previous.end == e.start && priorSize != previous.end - previous.start) return null
                    }
                    CRC, VOID, 0x5854 -> Unit
                    0xA3, 0xA0 -> {
                        val time = timestamp ?: return null
                        if (time >= duration || previous != null && time <= previous.time) return null
                        val valid = if (field.id == 0xA3) block(field) else group(field)
                        if (!valid) return null
                        return Cluster(ClusterPoint(e.start, time), e.end)
                    }
                    else -> return null
                }
            }
            return null
        }

        private fun validSuffix(start: Long, end: Long): Boolean {
            var at = start
            repeat(16) {
                if (at == end) return true
                val e = element(at, end) ?: return false
                when (e.id) {
                    TAGS, CUES, ATTACHMENTS, CHAPTERS, VOID, CRC, SEEK_HEAD -> at = e.end
                    else -> return false
                }
            }
            return at == end
        }

        /**
         * A signature between anchors is just a hint. Require two complete cluster
         * headers in sequence and another level-one boundary, or a valid segment tail.
         */
        private fun candidate(
            offset: Long, low: Cluster, high: Cluster?, segment: Element, scale: Long, duration: Long,
        ): Pair<Cluster, Cluster>? {
            val e = element(offset, segment.end) ?: return null
            val a = cluster(e, segment, scale, duration, low) ?: return null
            if (high != null && (a.end > high.start || a.time >= high.time)) return null
            val next = nextLevel(a.end, segment.end) ?: return null
            val b = cluster(next, segment, scale, duration, a) ?: return null
            if (high != null && (b.end > high.start || b.time >= high.time) && b != high) return null
            if (b == high || validSuffix(b.end, segment.end)) return a to b
            val third = nextLevel(b.end, segment.end) ?: return null
            if (third.id != CLUSTER) return null
            val c = cluster(third, segment, scale, duration, b) ?: return null
            if (high != null && c != high && (c.end > high.start || c.time >= high.time)) return null
            return a to b
        }

        fun search(
            from: Long, until: Long, low: Cluster, high: Cluster?, segment: Element, scale: Long, duration: Long,
        ): Pair<Cluster, Cluster>? {
            var at = from
            val end = minOf(until, from + SCAN_SPAN)
            val data = window
            val bytes = data.array()
            while (at < end && scanBytes > 0) {
                val count = minOf(data.capacity(), scanBytes, (end - at).toInt())
                if (count < 4 || !fill(data, at, count)) break
                scanBytes -= count
                for (i in 0..count - 4) {
                    if (bytes[i] != 0x1f.toByte() || data.getInt(i) != CLUSTER) continue
                    if (candidates-- <= 0) return null
                    candidate(at + i, low, high, segment, scale, duration)?.let { return it }
                }
                if (at + count >= end) break
                at += count - 3L
            }
            return null
        }
    }
}
