package org.quiettv.launcher.player

import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ForwardingExtractor
import androidx.media3.extractor.ForwardingExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap

/** Keep Media3's FLV parser, AAC/AVC format handling and sample timestamps.
 * Only supplement a missing index. All additional file access is on the loader thread. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class FlvAvc(
    delegate: Extractor,
    private val probe: ((PositionedInput) -> Unit) -> Unit,
) : ForwardingExtractor(delegate) {
    private var fallback: FlvVp6Seek? = null
    private var pendingUs: Long? = null

    override fun init(output: ExtractorOutput) {
        super.init(object : ForwardingExtractorOutput(output) {
            override fun seekMap(seekMap: SeekMap) {
                fallback = null
                if (seekMap.isSeekable) return super.seekMap(seekMap)
                var candidate: SeekMap? = null
                probe { candidate = FlvAvcTags.index(it, seekMap.durationUs) }
                fallback = candidate as? FlvVp6Seek
                super.seekMap(candidate ?: seekMap)
            }
        })
    }

    override fun seek(position: Long, timeUs: Long) {
        pendingUs = if (fallback != null && timeUs > 0) timeUs else null
        if (pendingUs == null) super.seek(position, timeUs)
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        val map = fallback
        val target = pendingUs
        if (target != null && map != null) {
            pendingUs = null
            val point = map.known(target)
            var position = point.position
            if (target - point.timeUs > 1_500_000L) probe { position = map.refine(target, it) }
            super.seek(position, target)
            if (position != input.position) {
                seekPosition.position = position
                return Extractor.RESULT_SEEK
            }
        }
        return super.read(input, seekPosition)
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
internal class FlvAvcTags(private val width: Int, private val origin: Long) {
    /** AVC carries presentation time as DTS plus a signed 24-bit millisecond correction. */
    fun timestamp(data: ByteArray, tag: Int, count: Int): Long? {
        if (count < 5 + width + 1 || data.flvByte(tag + 12) != 1) return null
        val deltaMs = data.flv24(tag + 13) shl 8 shr 8
        return data.flvTimeUs(tag) + deltaMs * 1000L - origin
    }

    /** FLV flags alone cannot prove a usable random access point. Require an actual IDR,
     * a valid NAL length for every unit and no non-IDR slices in this access unit. */
    fun isKey(data: ByteArray, start: Int, count: Int): Boolean {
        if (start < 0 || count < 5 + width + 2 || start > data.size - count || width !in 1..4 ||
            data.flvByte(start) != 0x17 || data.flvByte(start + 1) != 1) return false
        var position = start + 5
        val end = start + count
        var idr = false
        repeat(256) {
            if (position == end) return idr
            if (position > end - width) return false
            var length = 0
            repeat(width) { length = (length shl 8) or data.flvByte(position++) }
            if (length !in 1..(end - position)) return false
            val header = data.flvByte(position)
            if (header and 128 != 0) return false
            when (header and 31) {
                in 1..4 -> return false
                5 -> if (length >= 2 && header and 96 != 0) idr = true else return false
                in 6..12 -> Unit
                else -> return false
            }
            position += length
        }
        return false
    }

    companion object {
        /** Narrow recognition to an AVC sequence header with SPS/PPS and a legal length size. */
        private fun config(data: ByteArray, at: Int, size: Int): Int? {
            if (size < 16 || data.flvByte(at) != 0x17 || data.flvByte(at + 1) != 0 ||
                data.flvByte(at + 5) != 1) return null
            val width = (data.flvByte(at + 9) and 3) + 1
            if (width == 3) return null
            var pos = at + 10
            val end = at + size
            for (type in 7..8) {
                if (pos >= end) return null
                val count = data.flvByte(pos++) and (if (type == 7) 31 else 255)
                if (count == 0) return null
                repeat(count) {
                    if (pos > end - 2) return null
                    val length = (data.flvByte(pos) shl 8) or data.flvByte(pos + 1)
                    pos += 2
                    if (length !in 2..(end - pos) || data.flvByte(pos) and 31 != type) return null
                    pos += length
                }
            }
            return width
        }

        fun index(input: PositionedInput, declaredUs: Long): SeekMap? {
            val length = input.size()
            if (length < 64L) return null
            val bytes = ByteArray(minOf(length, 256L * 1024).toInt())
            if (!input.fillFlv(bytes, 0, bytes.size) || bytes.flv32(0) != 0x464c5601 || bytes.flvByte(4) != 5) return null
            val head = bytes.flv32(5)
            if (head !in 9..65536 || head > bytes.size - 4 || bytes.flv32(head) != 0) return null
            var at = head + 4
            var audio = false
            var width = 0
            var firstDts = -1L
            var firstKey = -1
            var tags = 0
            while (at <= bytes.size - 15 && ++tags <= 128) {
                val count = bytes.flv24(at + 1)
                val data = at + 11
                val tail = data + count
                if (count == 0 || tail > bytes.size - 4 || bytes.flv32(tail) != 11 + count ||
                    bytes.flv24(at + 8) != 0) return null
                when (bytes.flvByte(at)) {
                    8 -> {
                        if (count < 2 || bytes.flvByte(data) ushr 4 != 10) return null
                        when (bytes.flvByte(data + 1)) {
                            0 -> audio = count >= 4
                            1 -> if (firstDts < 0 && audio && count > 2) firstDts = bytes.flvTimeUs(at)
                            else -> return null
                        }
                    }
                    9 -> {
                        if (count < 5 || bytes.flvByte(data) and 15 != 7) return null
                        when (bytes.flvByte(data + 1)) {
                            0 -> width = config(bytes, data, count) ?: return null
                            1 -> if (width != 0 && FlvAvcTags(width, 0).isKey(bytes, data, count)) {
                                firstKey = at
                                if (firstDts < 0) firstDts = bytes.flvTimeUs(at)
                            }
                        }
                    }
                    18 -> Unit
                    else -> return null
                }
                if (audio && firstKey >= 0) break
                at = tail + 4
            }
            if (!audio || firstKey < 0 || firstDts < 0) return null
            // Without a declared duration, FlvExtractor subtracts the first sample's DTS.
            val origin = if (declaredUs > 0) 0L else firstDts
            val duration = if (declaredUs > 0) declaredUs else (flvEndUs(input) ?: return null) - origin
            if (duration !in 1L..86_400_000_000L) return null
            val verifier = FlvAvcTags(width, origin)
            val index = FlvVp6Seek(duration, length, null, verifier)
            // Confirm another real keyframe before offering seek on an otherwise unindexed file.
            index.refine(duration - duration / 5, input)
            if (index.known(duration).position <= firstKey) return SeekMap.Unseekable(duration)
            return index
        }
    }
}
