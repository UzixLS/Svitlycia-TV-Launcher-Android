package org.quiettv.launcher.player

import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ForwardingExtractorOutput
import androidx.media3.extractor.ForwardingExtractor
import androidx.media3.extractor.ForwardingExtractorInput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.mp4.Mp4Extractor
import java.io.EOFException

/** Older QuickTime files can start with moov and omit ftyp. A v1 AAC entry then
 * has 16 bytes of extra fields and its esds may be nested inside a wave box.
 * Supply the missing QuickTime brand to Media3's existing parser for such files.
 * No disk offset, track table, sample, subtitle or playback time is rewritten. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class ClassicMov(
    extractor: Mp4Extractor, private val declaredVideo: () -> Unit = {},
) : ForwardingExtractor(extractor) {
    private var readingHeaders = true

    override fun init(output: ExtractorOutput) {
        super.init(object : ForwardingExtractorOutput(output) {
            override fun endTracks() {
                readingHeaders = false
                super.endTracks()
            }
        })
    }

    // The MP4 extractor discards video sample entries with missing initialization
    // boxes, e.g. av01 without av1C. Inspect only the sample description already
    // read into the parser's leaf buffer. Never issue an extra read or scan media.
    private fun observe(input: ExtractorInput) = object : ForwardingExtractorInput(input) {
        private fun description(target: ByteArray, offset: Int, length: Int) {
            if (offset == 8 && MovBoxes.videoDescription(target, length + offset)) {
                readingHeaders = false
                declaredVideo()
            }
        }

        override fun readFully(target: ByteArray, offset: Int, length: Int, allowEndOfInput: Boolean): Boolean {
            if (!super.readFully(target, offset, length, allowEndOfInput)) return false
            description(target, offset, length)
            return true
        }

        override fun readFully(target: ByteArray, offset: Int, length: Int) {
            super.readFully(target, offset, length)
            description(target, offset, length)
        }
    }

    private var classic = false
    private var prefix = 0

    override fun sniff(input: ExtractorInput): Boolean {
        if (input.position == 0L && input.length >= 32) {
            classic = try {
                val header = ByteArray(8)
                input.peekFully(header, 0, header.size)
                val size = MovBoxes.leadingMovie(header)
                if (size in 32..1_048_576 && size <= input.length) {
                    val movie = header.copyOf(size)
                    input.peekFully(movie, 8, size - 8)
                    MovBoxes.quickTimeAudio(movie)
                } else false
            } catch (_: EOFException) {
                false
            } finally {
                input.resetPeekPosition()
            }
        }
        return classic || super.sniff(input)
    }

    override fun seek(position: Long, timeUs: Long) {
        if (position == 0L) prefix = 0
        super.seek(position, timeUs)
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        if (!classic || input.position != 0L || prefix >= brand.size) {
            return super.read(if (readingHeaders) observe(input) else input, seekPosition)
        }
        return super.read(object : ForwardingExtractorInput(input) {
            // The first real atom still begins at offset zero. Only the two reads for
            // the brand are virtual; media data never goes through this adapter.
            override fun readFully(target: ByteArray, offset: Int, length: Int, allowEndOfInput: Boolean): Boolean {
                val n = minOf(length, brand.size - prefix)
                if (n > 0) {
                    brand.copyInto(target, offset, prefix, prefix + n)
                    prefix += n
                }
                return n == length || super.readFully(target, offset + n, length - n, allowEndOfInput && n == 0)
            }

            override fun readFully(target: ByteArray, offset: Int, length: Int) {
                readFully(target, offset, length, false)
            }
        }, seekPosition)
    }

    private companion object {
        val brand = byteArrayOf(0, 0, 0, 16, 102, 116, 121, 112, 113, 116, 32, 32, 0, 0, 0, 0)
    }
}

internal object MovBoxes {
    fun leadingMovie(data: ByteArray): Int =
        if (data.size >= 8 && data.int(4) == 0x6d6f6f76) data.int(0) else 0

    private fun ByteArray.int(i: Int) = (this[i].toInt() shl 24) or
        ((this[i + 1].toInt() and 255) shl 16) or ((this[i + 2].toInt() and 255) shl 8) or
        (this[i + 3].toInt() and 255)

    /** One complete ISO VisualSampleEntry including its 16-bit width and height. */
    fun videoDescription(data: ByteArray, length: Int): Boolean {
        if (length !in 102..data.size || data.int(0) != length || data.int(4) != 0x73747364 ||
            data.int(8) != 0 || data.int(12) != 1 || data.int(16) != length - 16) return false
        val dimensions = data.int(48)
        if (dimensions ushr 16 == 0 || dimensions and 65535 == 0) return false
        return when (data.int(20)) {
            0x61763031, 0x61766331, 0x61766333, 0x68766331, 0x68657631, 0x76703039, 0x6d703476 -> true
            else -> false
        }
    }

    fun quickTimeAudio(data: ByteArray): Boolean {
        if (leadingMovie(data) != data.size || data.size < 8) return false
        // Strictly descend moov/trak/mdia/minf/stbl/stsd/mp4a/wave/esds. Reject
        // zero-sized, extended, out-of-bounds and encrypted sample descriptions.
        val chain = intArrayOf(0x7472616b, 0x6d646961, 0x6d696e66, 0x7374626c,
            0x73747364, 0x6d703461, 0x77617665, 0x65736473)
        fun find(start: Int, limit: Int, depth: Int): Boolean {
            var at = start
            while (at <= limit - 8) {
                val n = data.int(at)
                if (n !in 8..(limit - at)) return false
                if (data.int(at + 4) == chain[depth]) {
                    val skip = when (depth) {
                        4 -> 16
                        5 -> {
                            if (n < 60 || data.int(at + 16) ushr 16 != 1) return false
                            52
                        }
                        7 -> return n >= 14
                        else -> 8
                    }
                    if (skip < n && find(at + skip, at + n, depth + 1)) return true
                }
                at += n
            }
            return false
        }
        return find(8, data.size, 0)
    }
}
