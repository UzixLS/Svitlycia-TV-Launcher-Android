package org.quiettv.launcher.player

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.NalUnitUtil
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** VFW/FourCC H264 has neither avcC nor length-prefixed samples. Only supply the codec
 * configuration after checking the matching track and its own Annex-B IDR. Never rewrite a block. */
@androidx.annotation.OptIn(UnstableApi::class)
internal object VfwAvc {
    private const val LIMIT = 256 * 1024
    private const val SEGMENT = 0x18538067
    private const val TRACKS = 0x1654ae6b
    private const val CLUSTER = 0x1f43b675
    private val prefix = byteArrayOf(0, 0, 0, 1)

    fun format(input: PositionedInput, track: Int, original: Format): Format? {
        if (track <= 0 || original.sampleMimeType != MimeTypes.VIDEO_UNKNOWN ||
            original.drmInitData != null || original.initializationData.isNotEmpty()) return null
        val length = input.size()
        if (length < 64) return null
        val head = ByteBuffer.allocate(minOf(length, LIMIT.toLong()).toInt())
        var calls = 0
        while (head.hasRemaining()) {
            if (++calls > 64 || input.read(head, head.position().toLong()) <= 0) return null
        }
        return try {
            val csd = Header(head.array(), length).inspect(track, original.width, original.height) ?: return null
            original.buildUpon().setSampleMimeType(MimeTypes.VIDEO_H264).setInitializationData(csd).build()
        } catch (_: RuntimeException) {
            null
        }
    }

    private class Element(val id: Int, val start: Int, val end: Long)

    internal class Header(private val bytes: ByteArray, private val length: Long) {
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

        fun inspect(track: Int, width: Int, height: Int): List<ByteArray>? {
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
                data.getInt(bi + 4) != width || kotlin.math.abs(data.getInt(bi + 8)) != height ||
                !String(bytes, bi + 16, 4, Charsets.US_ASCII).equals("H264", ignoreCase = true)) return null
            val cluster = children(segment).firstOrNull { it.id == CLUSTER } ?: return null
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
                return configuration(start, minOf(block.end, bytes.size.toLong()).toInt(), width, height)
            }
            return null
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
