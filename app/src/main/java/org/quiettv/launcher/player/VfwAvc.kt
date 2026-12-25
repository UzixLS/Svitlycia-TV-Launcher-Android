package org.quiettv.launcher.player

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.NalUnitUtil
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Recover a VFW codec configuration only from the matching video track and its first
 * independently coded picture. Matroska keeps all blocks, timestamps and other tracks. */
@androidx.annotation.OptIn(UnstableApi::class)
internal object VfwAvc {
    private const val LIMIT = 256 * 1024
    private const val SEGMENT = 0x18538067
    private const val TRACKS = 0x1654ae6b
    private const val CLUSTER = 0x1f43b675
    private val prefix = byteArrayOf(0, 0, 0, 1)

    // Media3 reports DIVX explicitly, but leaves H264, XVID and DX50 as unknown.
    fun candidate(format: Format) = (format.sampleMimeType == MimeTypes.VIDEO_UNKNOWN ||
        format.sampleMimeType == MimeTypes.VIDEO_DIVX) &&
        format.drmInitData == null && format.initializationData.isEmpty()

    fun format(input: PositionedInput, track: Int, original: Format): Format? {
        if (track <= 0 || !candidate(original)) return null
        return try {
            val config = readHeader(input)?.inspect(
                track, original.width, original.height, original.sampleMimeType == MimeTypes.VIDEO_DIVX,
            ) ?: return null
            original.buildUpon().setSampleMimeType(config.mime).setInitializationData(config.csd).build()
        } catch (_: RuntimeException) {
            null
        }
    }

    /** A large Attachments, Tags or other segment child can separate Tracks from
     * the first Cluster. Spend the same bounded budget on both windows together. */
    internal fun readHeader(input: PositionedInput): Header? {
        val length = input.size()
        if (length < 64) return null
        val head = ByteBuffer.allocate(minOf(length, LIMIT.toLong()).toInt())
        var calls = 0
        var tail: Tail? = null
        while (head.position() < head.capacity()) {
            val jump = tail
            val offset = if (jump == null) 0L else jump.position - jump.start
            val chunk = if (jump == null && length > LIMIT) 64 * 1024L else length
            val count = minOf(chunk, (head.capacity() - head.position()).toLong(), jump?.remaining ?: length)
            head.limit(head.position() + count.toInt())
            while (head.hasRemaining()) {
                if (++calls > 64 || input.read(head, offset + head.position()) <= 0) return null
            }
            if (jump != null || head.position() == head.capacity()) break
            // Only a fully parsed top-level element may supply a new read position.
            tail = Header(head.array(), length).afterMetadata(head.position())
        }
        return Header(head.array(), length, tail)
    }

    private class Element(val id: Int, val start: Int, val end: Long)
    internal class Tail(val start: Int, val position: Long, val remaining: Long)
    internal class Configuration(val mime: String, val csd: List<ByteArray>)

    internal class Header(private val bytes: ByteArray, private val length: Long, private val tail: Tail? = null) {
        private var remaining = 4096
        private fun b(at: Int) = bytes[at].toInt() and 255
        private fun width(at: Int) = Integer.numberOfLeadingZeros(b(at)) - 23
        private fun vint(at: Int, n: Int): Long {
            require(n in 1..8)
            var value = (b(at) and (255 ushr n)).toLong()
            for (i in 1 until n) value = (value shl 8) or b(at + i).toLong()
            return value
        }

        private fun children(parent: Element): Sequence<Element> = sequence {
            var at = parent.start
            while (at < parent.end && at < bytes.size) {
                require(--remaining >= 0)
                val idWidth = width(at)
                require(idWidth in 1..4)
                var id = 0
                repeat(idWidth) { id = (id shl 8) or b(at++) }
                val n = width(at)
                val count = vint(at, n)
                at += n
                val end = if (count == (1L shl (7 * n)) - 1) {
                    require(id == SEGMENT || id == CLUSTER)
                    parent.end
                } else at + count
                require(end in at.toLong()..parent.end)
                yield(Element(id, at, end))
                if (end >= bytes.size) break
                at = end.toInt()
            }
        }

        fun afterMetadata(loaded: Int): Tail? {
            try {
                val root = Element(0, 0, length)
                if (children(root).firstOrNull()?.id != 0x1a45dfa3) return null
                val segment = children(root).firstOrNull { it.id == SEGMENT } ?: return null
                var tracks = false
                for (item in children(segment)) {
                    if (item.start > loaded || item.id == CLUSTER) return null
                    if (item.id == TRACKS) tracks = item.end <= loaded
                    if (item.end <= loaded) continue
                    if (tracks && item.end > LIMIT && item.end < segment.end) {
                        return Tail(loaded, item.end, segment.end - item.end)
                    }
                    return null
                }
            } catch (_: IllegalArgumentException) {
                // This window may end inside the next EBML header. Keep reading contiguously.
            }
            return null
        }

        fun inspect(track: Int, width: Int, height: Int, divxOnly: Boolean = false): Configuration? {
            val root = Element(0, 0, length)
            if (children(root).firstOrNull()?.id != 0x1a45dfa3) return null
            val segment = children(root).firstOrNull { it.id == SEGMENT } ?: return null
            val tracks = children(segment).firstOrNull { it.id == TRACKS } ?: return null
            val entry = children(tracks).filter { it.id == 0xae }.firstOrNull { item ->
                children(item).firstOrNull { it.id == 0xd7 }?.let {
                    val n = (it.end - it.start).toInt()
                    if (n !in 1..4) return@let false
                    var id = 0
                    repeat(n) { k -> id = (id shl 8) or b(it.start + k) }
                    id == track
                } == true
            } ?: return null
            val fields = children(entry).toList()
            if (fields.any { it.id == 0x6d80 }) return null // compressed or protected
            val codec = fields.singleOrNull { it.id == 0x86 } ?: return null
            if (codec.end - codec.start != 15L ||
                String(bytes, codec.start, 15, Charsets.US_ASCII) != "V_MS/VFW/FOURCC") return null
            val config = fields.singleOrNull { it.id == 0x63a2 } ?: return null
            if (config.end - config.start !in 40L..65536L) return null
            val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val bi = config.start
            if (data.getInt(bi).toLong() !in 40L..(config.end - bi) ||
                data.getInt(bi + 4) != width || kotlin.math.abs(data.getInt(bi + 8)) != height) return null
            val tag = String(bytes, bi + 16, 4, Charsets.US_ASCII).uppercase(java.util.Locale.ROOT)
            if (divxOnly && tag != "DIVX") return null
            if (tag != "H264") {
                if (tag != "XVID" && tag != "DIVX" && tag != "DX50" && tag != "WMV3") return null
                if (width !in 1..2048 || height !in 1..2048 || config.end > bytes.size) return null
                if (fields.any { it.id == 0x83 && (it.end != it.start + 1L || b(it.start) != 1) }) return null
            }
            val window = tail?.let { Element(SEGMENT, it.start, it.start + it.remaining) } ?: segment
            val cluster = children(window).firstOrNull { it.id == CLUSTER } ?: return null
            for (item in children(cluster)) {
                val block = when (item.id) {
                    0xa3 -> item
                    0xa0 -> children(item).firstOrNull { it.id == 0xa1 } ?: continue
                    else -> continue
                }
                val n = this.width(block.start)
                if (vint(block.start, n) != track.toLong()) continue
                val start = block.start + n + 3
                if (start >= block.end || b(start - 1) and 6 != 0) return null
                val end = minOf(block.end, bytes.size.toLong()).toInt()
                if (tag == "H264") {
                    val csd = configuration(start, end, width, height) ?: return null
                    return Configuration(MimeTypes.VIDEO_H264, csd)
                }
                if (block.end - start > 4 * 1024 * 1024L) return null
                if (tag == "WMV3") {
                    if (end <= start) return null
                    return wmv3(data, bi, config.end.toInt())
                }
                val csd = mpeg4(start, end, bi + 40, config.end.toInt(), width, height) ?: return null
                return Configuration("video/x-qt-mpeg4", listOf(csd))
            }
            return null
        }

        /** WMV3 Simple/Main carries a 32-bit sequence header after BITMAPINFOHEADER.
         * Some writers append two encoder bytes and include them in biSize. */
        private fun wmv3(data: ByteBuffer, bi: Int, end: Int): Configuration? {
            val size = end - bi
            if (size != 44 && size != 46) return null
            if (data.getInt(bi) != 40 && data.getInt(bi) != size) return null
            if (data.getShort(bi + 12).toInt() != 1 || data.getShort(bi + 14).toInt() !in 8..32) return null
            val seq = bi + 40
            val profile = b(seq) ushr 6
            // Reject advanced/complex profiles, old 4:1:1, sprites, and headers
            // that require additional transform parameters beyond four bytes.
            if (profile > 1 || b(seq) and 0x30 != 0 || b(seq + 1) and 0x05 != 1 ||
                b(seq + 2) and 0x04 != 0) return null
            if (profile == 0 && (b(seq + 1) and 8 != 0 || b(seq + 2) and 0xc0 != 0x80)) return null
            return Configuration("video/x-qt-wmv3", listOf(bytes.copyOfRange(seq, seq + 4)))
        }

        /** The VOL can follow BITMAPINFOHEADER or be in-band. A picture must
         * always come from the matching Block. Never search arbitrary payloads. */
        private fun mpeg4(
            first: Int, end: Int, extra: Int, extraEnd: Int, width: Int, height: Int,
        ): ByteArray? {
            var resolution = 0
            var config: ByteArray? = null
            fun marker(at: Int, limit: Int) = at + 4 <= limit && b(at) == 0 && b(at + 1) == 0 && b(at + 2) == 1
            fun parse(from: Int, limit: Int, sample: Boolean): Boolean {
                var at = from
                var found = false
                repeat(32) {
                    if (at == limit) return !sample
                    if (!marker(at, limit) || at - from > 65536) return false
                    val code = b(at + 3)
                    if (code == 0xb6) {
                        if (!sample || resolution == 0) return false
                        val vop = Bits(bytes, at + 4, limit)
                        if (vop.read(2) != 0) return false // I-VOP
                        var seconds = 0
                        while (vop.read(1) != 0) if (++seconds > 64) return false
                        vop.marker()
                        if (vop.read(incrementBits(resolution)) >= resolution) return false
                        vop.marker()
                        return vop.read(1) == 1 && vop.left >= 8 // coded, with picture data
                    }
                    var next = at + 4
                    while (next < limit && !marker(next, limit)) {
                        if (next - from >= 65536) return false
                        next++
                    }
                    when (code) {
                        in 0x20..0x2f -> {
                            if (found) return false
                            val rate = vol(Bits(bytes, at + 4, next), width, height)
                            if (resolution != 0 && resolution != rate) return false
                            resolution = rate
                            found = true
                            config = bytes.copyOfRange(from, next)
                        }
                        in 0x00..0x1f, 0xb0, 0xb2, 0xb3, 0xb5 -> Unit
                        else -> return false
                    }
                    at = next
                }
                return false
            }
            if (marker(extra, extraEnd) && !parse(extra, extraEnd, false)) return null
            return if (parse(first, end, true)) config else null
        }

        private class Bits(private val data: ByteArray, start: Int, private val end: Int) {
            private var bit = start * 8
            val left get() = end * 8 - bit
            fun read(count: Int): Int {
                require(left >= count)
                var value = 0
                repeat(count) {
                    value = (value shl 1) or ((data[bit / 8].toInt() ushr (7 - bit % 8)) and 1)
                    bit++
                }
                return value
            }
            fun marker() = require(read(1) == 1)
        }

        private fun incrementBits(rate: Int) = (32 - Integer.numberOfLeadingZeros(rate - 1)).coerceAtLeast(1)

        /** Validate rectangular, 4:2:0 Visual Object Layer parameters through
         * the dimensions. Full picture decoding belongs to the MPEG-4 decoder. */
        private fun vol(bits: Bits, width: Int, height: Int): Int = with(bits) {
            read(1) // random_accessible_vol
            require(read(8) in 1..17)
            if (read(1) != 0) read(7) // version and priority
            val aspect = read(4)
            if (aspect == 15) require(read(8) > 0 && read(8) > 0) else require(aspect <= 5)
            if (read(1) != 0) {
                require(read(2) == 1) // chroma_format
                read(1) // low_delay
                if (read(1) != 0) {
                    repeat(3) { read(15); marker() }
                    read(14)
                    marker()
                    read(15)
                    marker()
                }
            }
            require(read(2) == 0) // rectangular
            marker()
            val rate = read(16)
            require(rate > 0)
            marker()
            if (read(1) != 0) read(incrementBits(rate))
            marker()
            require(read(13) == width)
            marker()
            require(read(13) == height)
            marker()
            require(left >= 8)
            rate
        }

        private fun configuration(first: Int, end: Int, width: Int, height: Int): List<ByteArray>? {
            fun marker(at: Int): Int {
                if (at + 4 > end || b(at) != 0 || b(at + 1) != 0) return 0
                if (b(at + 2) == 1) return 3
                return if (at + 5 <= end && b(at + 2) == 0 && b(at + 3) == 1) 4 else 0
            }
            var at = first
            var sps: ByteArray? = null
            var pps: ByteArray? = null
            var seq = -1
            repeat(32) {
                val length = marker(at)
                if (length == 0) return null
                val start = at + length
                if (b(start) and 128 != 0) return null
                var next = start + 1
                while (next < end && marker(next) == 0) next++
                when (b(start) and 31) {
                    7 -> {
                        if (next - start !in 5..4096 || sps != null) return null
                        val parsed = NalUnitUtil.parseSpsNalUnit(bytes, start, next)
                        if (parsed.width != width || parsed.height != height) return null
                        seq = parsed.seqParameterSetId
                        sps = prefix + bytes.copyOfRange(start, next)
                    }
                    8 -> {
                        if (next - start !in 2..4096 || pps != null || sps == null) return null
                        if (NalUnitUtil.parsePpsNalUnit(bytes, start, next).seqParameterSetId != seq) return null
                        pps = prefix + bytes.copyOfRange(start, next)
                    }
                    5 -> return listOf(sps ?: return null, pps ?: return null)
                    6, 9, 12 -> Unit
                    else -> return null
                }
                at = next
            }
            return null
        }
    }
}
