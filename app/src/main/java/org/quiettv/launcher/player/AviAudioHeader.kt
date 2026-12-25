package org.quiettv.launcher.player

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Media3 1.8 ignores WAVE_FORMAT_MPEG (0x50). Its 0x55 parser reads the same common
 * WAVEFORMATEX fields. Use that parser only for positively identified Layer II tracks.
 * Media3 also recognizes H264 and X264 compression tags but omits their lowercase
 * spellings. Normalize only the video BITMAPINFOHEADER compression field.
 * The file and all elementary streams remain untouched.
 */
internal object AviAudioHeader {
    private const val MPEG = 0x0050
    private const val MPEG_LAYER_II = 2
    private const val MPEG_LAYER_III = 0x0055
    private const val WAVE_FORMAT_EX_SIZE = 18
    private const val MPEG_EXTRA_SIZE = 22

    /** Receives only the body of LIST hdrl, excluding its four-byte list type. */
    fun adapt(
        bytes: ByteArray, offset: Int, length: Int,
        labels: MutableMap<Int, String> = mutableMapOf(),
        indexed: () -> Unit = {},
    ): Set<Int> {
        if (offset !in 0..bytes.size || length !in 0..(bytes.size - offset)) return emptySet()
        val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val edits = mutableMapOf<Int, Int>()
        val paddedSizes = mutableMapOf<Int, Int>()
        val avcTags = mutableListOf<Int>()
        val names = mutableMapOf<Int, String>()
        var streamId = 0
        var superIndex = false
        data.chunks(offset, offset + length) { header, body, end ->
            if (data.tag(header, "LIST") && end - body >= 4 && data.tag(body, "strl")) {
                var audio = false
                var video = false
                var seenHeader = false
                var seenFormat = false
                data.chunks(body + 4, end) { chunk, content, limit ->
                    // RIFF aligns each subchunk to two bytes. Media3 1.8 ListChunk
                    // advances exactly by the declared length, so an odd strn would
                    // leave the reader one byte before the next chunk header.
                    val size = limit - content
                    if (size % 2 == 1 && limit < end && data.tag(chunk, "strn")) {
                        paddedSizes[chunk + 4] = size + 1
                    }
                    when {
                        data.tag(chunk, "indx") && size >= 40 -> superIndex = true
                        data.tag(chunk, "strn") && size in 1..4096 -> {
                            val raw = bytes.copyOfRange(content, limit)
                            val text = raw.toString(Charsets.UTF_8)
                            val label = if ('\uFFFD' in text) {
                                runCatching { raw.toString(charset("windows-1251")) }.getOrNull()
                            } else text
                            label?.substringBefore(0.toChar())?.trim()?.takeIf(String::isNotBlank)?.let {
                                names[streamId] = it
                            }
                        }
                        data.tag(chunk, "strh") -> {
                            if (seenHeader || seenFormat || limit - content < 4) return emptySet()
                            seenHeader = true
                            audio = data.tag(content, "auds")
                            video = data.tag(content, "vids")
                        }
                        data.tag(chunk, "strf") -> {
                            if (seenFormat) return emptySet()
                            seenFormat = true
                            if (audio && data.layerTwo(content, limit)) edits[streamId] = content
                            if (video && size >= 40 && data.getInt(content) in 40..size &&
                                (data.tag(content + 16, "h264") || data.tag(content + 16, "x264"))
                            ) avcTags += content + 16
                        }
                    }
                } || return emptySet()
                // Media3 numbers every strl, including unsupported streams.
                streamId++
            }
        } || return emptySet()
        // Apply only after validating the whole list. This is Media3's transient read buffer.
        for ((at, size) in paddedSizes) data.putInt(at, size)
        for (at in avcTags) data.put(at, 'H'.code.toByte())
        labels.putAll(names)
        edits.values.forEach { data.putShort(it, MPEG_LAYER_III.toShort()) }
        if (superIndex) indexed()
        return edits.keys
    }

    private fun ByteBuffer.layerTwo(start: Int, end: Int): Boolean {
        if (end - start < WAVE_FORMAT_EX_SIZE + MPEG_EXTRA_SIZE) return false
        val extra = getShort(start + 16).toInt() and 0xffff
        return getShort(start).toInt() == MPEG &&
            extra in MPEG_EXTRA_SIZE..(end - start - WAVE_FORMAT_EX_SIZE) &&
            getShort(start + WAVE_FORMAT_EX_SIZE).toInt() == MPEG_LAYER_II
    }

    private fun ByteBuffer.tag(start: Int, name: String) =
        name.indices.all { get(start + it).toInt() == name[it].code }

    /** Bounded RIFF walk. Never search arbitrary payload bytes for a matching marker. */
    private inline fun ByteBuffer.chunks(
        start: Int,
        end: Int,
        visit: (header: Int, body: Int, end: Int) -> Unit,
    ): Boolean {
        var header = start
        while (header < end) {
            if (end - header < 8) return false
            val size = getInt(header + 4)
            val body = header + 8
            if (size !in 0..(end - body)) return false
            val limit = body + size
            visit(header, body, limit)
            header = limit
            if ((size and 1) != 0 && header < end) header++
        }
        return true
    }
}
