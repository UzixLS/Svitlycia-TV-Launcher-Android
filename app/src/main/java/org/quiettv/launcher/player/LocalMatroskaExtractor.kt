package org.quiettv.launcher.player

import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.NalUnitUtil
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ForwardingExtractorInput
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.text.SubtitleParser

/**
 * Media3 1.8 rejects the reserved lengthSizeMinusOne=2 while parsing avcC.
 * Its Matroska reader already handles any 1..4 byte NAL prefix. Only the copy
 * passed to the configuration parser uses a different width. No media is rewritten.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class LocalMatroskaExtractor(subtitles: SubtitleParser.Factory, flags: Int) :
    MatroskaExtractor(subtitles, flags) {
    private var video = 0
    private var verified = false
    private val header = ByteArray(11)

    override fun seek(position: Long, timeUs: Long) {
        super.seek(position, timeUs)
        if (position == 0L) {
            // Seeking to the beginning also replays the TrackEntry elements.
            video = 0
            verified = false
        }
    }

    override fun endMasterElement(id: Int) {
        if (id != TRACK_ENTRY) return super.endMasterElement(id)
        val track = getCurrentTrack(id)
        // Media3 marks these fields MonotonicNonNull. At TrackEntry end they
        // are still optional, e.g. an MP3 track has no CodecPrivate at all.
        val raw: ByteArray? = track.codecPrivate
        if (track.codecId != "V_MPEG4/ISO/AVC" || raw == null || !ThreeByteAvc.reserved(raw)) {
            return super.endMasterElement(id)
        }
        val crypto: Any? = track.cryptoData
        val drm: Any? = track.drmInitData
        val stripped: ByteArray? = track.sampleStrippedBytes
        val dolbyVision: ByteArray? = track.dolbyVisionConfigBytes
        if (video != 0 || track.type != 1 || track.number <= 0 ||
            track.hasContentEncryption || crypto != null || drm != null ||
            stripped != null || dolbyVision != null ||
            track.maxBlockAdditionId != 0) unsupported()
        val config = ThreeByteAvc.config(raw, track.width, track.height) ?: unsupported()
        try {
            track.codecPrivate = config
            super.endMasterElement(id)
        } finally {
            track.codecPrivate = raw
        }
        if (track.nalUnitLengthFieldLength != 4) unsupported()
        track.nalUnitLengthFieldLength = 3
        video = track.number
    }

    override fun binaryElement(id: Int, contentSize: Int, input: ExtractorInput) {
        if (video == 0 || id != BLOCK && id != SIMPLE_BLOCK) {
            return super.binaryElement(id, contentSize, input)
        }
        val payload = try {
            inspectBlock(input, contentSize)
        } finally {
            input.resetPeekPosition()
        }
        if (payload == 0) return super.binaryElement(id, contentSize, input)
        val first = input.position + contentSize - payload
        val end = first + payload
        // Every subsequent prefix is checked at the point where Media3 reads it.
        // This avoids peeking or buffering entire frames during normal playback.
        val bounded = object : ForwardingExtractorInput(input) {
            var next = first
            var count = 0
            override fun readFully(target: ByteArray, offset: Int, length: Int) {
                val at = position
                if (at < first) {
                    if (at + length > first) unsupported()
                    return super.readFully(target, offset, length)
                }
                if (at != next || length != 3 || end - at < 4 || ++count > ThreeByteAvc.MAX_UNITS) unsupported()
                super.readFully(target, offset, length)
                val size = ThreeByteAvc.length(target, offset, 3)
                if (size <= 0 || size > end - position) unsupported()
                next = position + size
            }
        }
        super.binaryElement(id, contentSize, bounded)
        if (input.position != end || bounded.next != end) unsupported()
    }

    private fun inspectBlock(input: ExtractorInput, size: Int): Int {
        if (size < 4) unsupported()
        input.peekFully(header, 0, 1)
        val n = Integer.numberOfLeadingZeros(header[0].toInt() and 255) - 23
        if (n !in 1..8 || n + 3 > size) unsupported()
        input.peekFully(header, 1, n + 2)
        var number = (header[0].toInt() and (255 ushr n)).toLong()
        for (i in 1 until n) number = (number shl 8) or (header[i].toLong() and 255)
        if (number != video.toLong()) return 0
        val bytes = size - n - 3
        if (header[n + 2].toInt() and 6 != 0 || bytes !in 4..4 * 1024 * 1024) unsupported()
        if (!verified) {
            if (bytes > ThreeByteAvc.MAX_PROBE) unsupported()
            val sample = ByteArray(bytes)
            input.peekFully(sample, 0, bytes)
            if (!ThreeByteAvc.unambiguous(sample)) unsupported()
            verified = true
        }
        return bytes
    }

    private fun unsupported(): Nothing =
        throw ParserException.createForUnsupportedContainerFeature("Unsupported AVC packet layout")

    private companion object {
        const val TRACK_ENTRY = 0xae
        const val SIMPLE_BLOCK = 0xa3
        const val BLOCK = 0xa1
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
internal object ThreeByteAvc {
    const val MAX_PROBE = 256 * 1024
    const val MAX_UNITS = 512

    fun reserved(data: ByteArray) = data.size >= 5 && data[4].toInt() and 3 == 2

    fun length(data: ByteArray, at: Int, width: Int): Int {
        var n = 0
        for (i in 0 until width) n = (n shl 8) or (data[at + i].toInt() and 255)
        return n
    }

    /** Only one complete SPS and one linked PPS, with no trailing extension data. */
    fun config(data: ByteArray, width: Int, height: Int): ByteArray? {
        if (data.size !in 18..8192 || data[0].toInt() != 1 ||
            data[4].toInt() and 255 != 0xfe || data[5].toInt() and 255 != 0xe1) return null
        val spsEnd = 8 + length(data, 6, 2)
        if (spsEnd < 13 || spsEnd + 5 > data.size || data[8].toInt() and 0x9f != 7 ||
            data[spsEnd].toInt() != 1) return null
        val pps = spsEnd + 3
        if (pps + length(data, spsEnd + 1, 2) != data.size || data[pps].toInt() and 0x9f != 8) return null
        return try {
            val seq = NalUnitUtil.parseSpsNalUnit(data, 8, spsEnd)
            val pic = NalUnitUtil.parsePpsNalUnit(data, pps, data.size)
            if (seq.width != width || seq.height != height || seq.seqParameterSetId != pic.seqParameterSetId ||
                seq.profileIdc != (data[1].toInt() and 255) || seq.levelIdc != (data[3].toInt() and 255)) return null
            data.copyOf().apply { this[4] = 0xff.toByte() }
        } catch (_: RuntimeException) {
            null
        }
    }

    fun unambiguous(data: ByteArray): Boolean =
        data.size in 4..MAX_PROBE && framed(data, 3) && !framed(data, 1) && !framed(data, 2) && !framed(data, 4)

    private fun framed(data: ByteArray, width: Int): Boolean {
        var at = 0
        var picture = false
        var count = 0
        while (at < data.size) {
            if (++count > MAX_UNITS || data.size - at <= width) return false
            val n = length(data, at, width)
            at += width
            if (n <= 0 || n > data.size - at) return false
            val unit = data[at].toInt() and 0x9f
            if (unit !in 1..23) return false
            if (unit == 1 || unit == 5) {
                if (n < 2) return false
                picture = true
            }
            at += n
        }
        return picture
    }
}
