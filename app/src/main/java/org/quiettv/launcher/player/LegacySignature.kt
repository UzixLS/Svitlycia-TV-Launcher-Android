package org.quiettv.launcher.player

import java.io.EOFException
import java.util.Locale

internal const val LEGACY_ASF = 1
internal const val LEGACY_AVI = 2
internal const val LEGACY_FLV = 3
internal const val LEGACY_PS = 4
internal const val LEGACY_OGM = 6 // Native demuxer number 5 is reserved for small MPEG-2 PS.

/** This is an allow-list of container/codec combinations, not a general replacement demuxer. */
internal class LegacyRoutes(
    val asf: Set<String> = emptySet(),
    val avi: Set<String> = emptySet(),
    val flv1: Boolean = false,
    val mpeg1: Boolean = false,
    val smallMpeg2: Boolean = false,
    val ogmMpeg4: Boolean = false,
    val aviAdpcm: Boolean = false,
) {
    val enabled = asf.isNotEmpty() || avi.isNotEmpty() || flv1 || mpeg1 || smallMpeg2 || ogmMpeg4
}

internal val confirmedRoutes = LegacyRoutes(
    asf = setOf("WMV3"),
    avi = setOf("MP42", "DIV3", "DIV4", "DIV5", "DIV6", "MP43", "MPG3", "AP41", "COL1", "VP60", "VP61", "VP62"),
    flv1 = true,
    mpeg1 = true,
    smallMpeg2 = true,
    ogmMpeg4 = true,
    aviAdpcm = true,
)

internal data class LegacySignature(val kind: Int, val codec: Int)

/** Inspect structural fields, not file names or arbitrary FourCC-like substrings in media payloads. */
internal class LegacyProbe(
    private val routes: LegacyRoutes,
    private val length: Long,
    private val peek: (ByteArray, Int, Int) -> Boolean,
) {
    var sequenceConfig: ByteArray? = null
        private set
    private var bytes = ByteArray(32)
    private var available = 0

    private fun need(end: Int) {
        if (end < 0 || end > MAX_HEADER || end > length) throw EOFException()
        if (end <= available) return
        if (end > bytes.size) bytes = bytes.copyOf(maxOf(end, bytes.size * 2).coerceAtMost(MAX_HEADER))
        if (!peek(bytes, available, end - available)) throw EOFException()
        available = end
    }

    private fun b(at: Int) = bytes[at].toInt() and 255
    private fun le16(at: Int) = b(at) or (b(at + 1) shl 8)
    private fun le32(at: Int) = le16(at).toLong() or (le16(at + 2).toLong() shl 16)
    private fun small64(at: Int) = if (le32(at + 4) == 0L) le32(at) else -1L
    private fun be24(at: Int) = (b(at) shl 16) or (b(at + 1) shl 8) or b(at + 2)
    private fun four(at: Int) = String(bytes, at, 4, Charsets.ISO_8859_1)
    private fun guid(at: Int, value: ByteArray) = value.indices.all { bytes[at + it] == value[it] }

    fun detect(): LegacySignature? {
        if (!routes.enabled || length < 12) return null
        return try {
            need(12)
            when {
                four(0) == "RIFF" && four(8) == "AVI " && routes.avi.isNotEmpty() -> avi()
                four(0) == "RIFF" && four(8) == "CDXA" && routes.mpeg1 -> cdxa()
                le32(0) == 0x75b22630L && routes.asf.isNotEmpty() -> asf()
                be24(0) == 0x464c56 && routes.flv1 -> flv()
                be24(0) == 1 && b(3) == 0xba && b(4) and 0xc0 == 0x40 && routes.smallMpeg2 -> smallProgram()
                be24(0) == 1 && b(3) == 0xba && routes.mpeg1 -> program()
                four(0) == "OggS" && routes.ogmMpeg4 -> ogm()
                else -> null
            }
        } catch (_: EOFException) {
            null
        }
    }

    private fun video(kind: Int, code: String): LegacySignature? {
        val tag = code.uppercase(Locale.ROOT)
        if (tag !in (if (kind == LEGACY_AVI) routes.avi else routes.asf)) return null
        val id = when (tag) {
            "WMV1" -> 1
            "WMV2" -> 2
            "WMV3" -> 3
            "WVC1", "WMVA" -> 4
            "MPG4", "MP41" -> 5
            "MP42" -> 6
            "MP43", "DIV3", "DIV4", "DIV5", "DIV6", "MPG3", "AP41", "COL1" -> 7
            "VP60", "VP61", "VP62" -> 8
            else -> return null
        }
        return LegacySignature(kind, id)
    }

    /** Inspect only the first packet of each beginning-of-stream page. An audio
     * stream may precede the movie. Ordinary Ogg audio and Theora stay untouched. */
    private fun ogm(): LegacySignature? {
        var page = 0
        repeat(32) {
            need(page + 27)
            if (four(page) != "OggS" || b(page + 4) != 0 || b(page + 5) != 2) return null
            val segments = b(page + 26)
            if (segments == 0) return null
            val body = page + 27 + segments
            need(body)
            var end = body
            var firstEnd = 0
            for (at in page + 27 until body) {
                end += b(at)
                if (b(at) < 255 && firstEnd == 0) firstEnd = end
            }
            need(end)
            val size = firstEnd - body
            val tag = when {
                size >= 53 && guid(body, OGM_VIDEO) -> {
                    if (le32(body + 45) !in 1L..2048L || le32(body + 49) !in 1L..2048L) return null
                    if (small64(body + 17) == 0L || small64(body + 25) == 0L) return null
                    four(body + 9)
                }
                size >= 184 && guid(body, OGM_DSHOW) && le32(body + 96) == 0x05589f80L -> {
                    if (le32(body + 176) !in 1L..2048L || le32(body + 180) !in 1L..2048L) return null
                    if (small64(body + 164) == 0L) return null
                    four(body + 68)
                }
                else -> null
            }
            if (tag != null) {
                return if (tag.uppercase(Locale.ROOT) in OGM_MPEG4) LegacySignature(LEGACY_OGM, 12) else null
            }
            page = end
        }
        return null
    }

    private fun avi(): LegacySignature? {
        val root = le32(4) + 8
        if (root !in 24L..length) return null
        val header = list(12, root, "hdrl") ?: return null
        var position = header.first
        var adpcm = false
        var part2 = false
        repeat(64) {
            val stream = list(position, header.second, "strl") ?: return null
            position = (stream.second + (stream.second and 1L)).toInt()
            var at = stream.first
            var hasVideo = false
            var hasAudio = false
            var hasFormat = false
            for (chunk in 0 until 32) {
                if (at + 8 > stream.second) break
                need(at + 8)
                val size = le32(at + 4)
                val end = at + 8L + size
                if (end > stream.second || end > MAX_HEADER) return null
                when (four(at)) {
                    "strh" -> {
                        if (size < 48) return null
                        need(at + 12)
                        hasVideo = four(at + 8) == "vids"
                        hasAudio = four(at + 8) == "auds"
                    }
                    "strf" -> {
                        if (hasFormat) return null
                        hasFormat = true
                        if (hasVideo) {
                            if (size < 40 || part2) return null
                            need(at + 28)
                            if (le32(at + 8) !in 40L..size) return null
                            val tag = four(at + 24).uppercase(Locale.ROOT)
                            if (!routes.aviAdpcm || tag !in setOf("XVID", "DIVX", "DX50", "FMP4")) {
                                return video(LEGACY_AVI, tag)
                            }
                            part2 = true
                        } else if (hasAudio && size >= 22) {
                            // Only WAVE_FORMAT_ADPCM (Microsoft), never IMA ADPCM or PCM.
                            need(at + 30)
                            if (le16(at + 8) == 2 && le16(at + 10) in 1..2 &&
                                le16(at + 20) > 0 && le16(at + 22) == 4 &&
                                le16(at + 24).toLong() in 4L..(size - 18)) adpcm = true
                        }
                    }
                }
                at = (end + (size and 1L)).toInt()
            }
            if (hasVideo && !hasFormat) return null
            if (part2 && adpcm) return LegacySignature(LEGACY_AVI, 12)
        }
        return null
    }

    private fun list(first: Int, limit: Long, name: String): Pair<Int, Long>? {
        var at = first
        repeat(128) {
            if (at + 8 > limit) return null
            need(at + 8)
            val size = le32(at + 4)
            val end = at + 8L + size
            if (end > limit || end > MAX_HEADER) return null
            if (four(at) == "LIST" && size >= 4) {
                need(at + 12)
                if (four(at + 8) == name) return at + 12 to end
            }
            at = (end + (size and 1L)).toInt()
        }
        return null
    }

    private fun asf(): LegacySignature? {
        need(30)
        val limit = small64(16)
        val count = le32(24)
        if (!guid(0, HEADER) || limit !in 30L..length || count !in 1..512 || b(28) != 1 || b(29) != 2) return null
        if (limit > MAX_HEADER) return null
        // Check the whole header, including extension objects after the selected video stream.
        need(limit.toInt())
        for (i in 30..limit.toInt() - 16) {
            if (bytes[i] == ENCRYPTION[0] && guid(i, ENCRYPTION) ||
                bytes[i] == EXT_ENCRYPTION[0] && guid(i, EXT_ENCRYPTION) ||
                bytes[i] == ADVANCED_ENCRYPTION[0] && guid(i, ADVANCED_ENCRYPTION)) return null
        }
        var at = 30
        var selected: LegacySignature? = null
        repeat(count.toInt()) {
            if (at + 24 > limit) return null
            need(at + 24)
            val size = small64(at + 16)
            if (size !in 24L..(limit - at)) return null
            if (guid(at, STREAM)) {
                if (size < 78) return null
                need(at + 78)
                val typed = le32(at + 64)
                if (typed > size - 78 || le16(at + 72) and 0x8000 != 0) return null
                if (guid(at + 24, VIDEO)) {
                    if (typed < 51) return null
                    need(at + 109)
                    val bitmap = le16(at + 87)
                    if (bitmap !in 40..(typed - 11).toInt() || le32(at + 89) !in 40L..bitmap.toLong()) return null
                    if (selected != null) return null
                    selected = video(LEGACY_ASF, four(at + 105)) ?: return null
                }
            }
            if (size > MAX_HEADER - at) return null
            at += size.toInt()
        }
        return selected.takeIf { at.toLong() == limit }
    }

    private fun flv(): LegacySignature? {
        if (b(3) != 1 || b(4) !in setOf(1, 5) || b(5) != 0) return null
        var at = be24(6)
        if (at !in 9..65536) return null
        var previous = 0
        var firstScript = false
        repeat(128) { number ->
            need(at + 16)
            // Some muxers prepend metadata after writing the first media tag,
            // leaving its PreviousTagSize at zero. Never relax media-to-media links.
            val back = be24(at + 1)
            val prepended = number == 1 && firstScript && back == 0
            if (b(at) != 0 || (!prepended && back != previous) || be24(at + 12) != 0) return null
            firstScript = number == 0 && b(at + 4) == 18
            val size = be24(at + 5)
            if (size <= 0 || at + 15L + size + 4 > length) return null
            when (b(at + 4)) {
                9 -> {
                    val flags = b(at + 15)
                    return if (size >= 3 && flags ushr 4 in 1..4 && flags and 15 == 2) {
                        LegacySignature(LEGACY_FLV, 9)
                    } else null // Includes VP6F, which keeps its existing dedicated path.
                }
                8, 18 -> Unit
                else -> return null
            }
            previous = 11 + size
            at += previous + 4
        }
        return null
    }

    /** Require an MPEG-1 pack and a sequence header in a video PES. Never claim MPEG-2 packs. */
    private fun pack(at: Int): Boolean {
        need(at + 12)
        return be24(at) == 1 && b(at + 3) == 0xba && b(at + 4) and 0xf1 == 0x21 &&
            b(at + 6) and 1 != 0 && b(at + 8) and 1 != 0 && b(at + 9) and 0x80 != 0 &&
            b(at + 11) and 1 != 0
    }

    /** Raw mode-2 Video CD sectors. MPEG-PS skips the framing itself. */
    private fun cdxa(): LegacySignature? {
        need(44)
        if (le32(4) + 8 != length || four(12) != "fmt " || le32(16) != 16L ||
            four(36) != "data" || le32(40) != length - 44 || (length - 44) % 2352 != 0L) return null
        // Some VCDs precede their program with zero-filled sectors.
        for (i in 0 until 64) {
            val sector = 44 + i * 2352
            need(sector + 24)
            if (b(sector) != 0 || (1..10).any { b(sector + it) != 255 } || b(sector + 11) != 0 ||
                b(sector + 15) != 2 || b(sector + 18) and 32 == 0 ||
                le32(sector + 16) != le32(sector + 20)) return null
            val start = sector + 24
            if (pack(start)) program(start)?.let { return it }
        }
        return null
    }

    private fun program(start: Int = 0): LegacySignature? {
        if (!pack(start)) return null
        var at = start + 12
        repeat(64) {
            need(at + 6)
            if (be24(at) != 1) {
                // A Video CD can fill the tail of a 2324-byte sector with zeroes.
                // Only cross it at a confirmed PES boundary and a validated next pack.
                val tail = 2324 - at % 2324
                if (tail !in 1..32 || !pack(at + tail) || (at until at + tail).any { b(it) != 0 }) return null
                at += tail
            }
            val code = b(at + 3)
            if (code == 0xba) {
                if (!pack(at)) return null
                at += 12
            } else {
                if (code < 0xbb) return null
                val size = b(at + 4) * 256 + b(at + 5)
                val end = at + 6 + size
                if (size == 0 || end > length) return null
                if (code in 0xe0..0xef) {
                    need(end)
                    var sequence = false
                    var i = at + 6
                    while (i + 4 <= end) {
                        if (be24(i) == 1) when (b(i + 3)) {
                            0xb3 -> {
                                sequence = true
                                // Some encoders only supply the resolution and quantizer
                                // matrices at the start of the entire program, not at each GOP.
                                if (i + 12 <= end) {
                                    var size = 12
                                    if (b(i + 11) and 2 != 0) size += 64
                                    if (i + size <= end && b(i + size - 1) and 1 != 0) size += 64
                                    if (i + size + 4 <= end && be24(i + size) == 1) {
                                        sequenceConfig = bytes.copyOfRange(i, i + size)
                                    }
                                }
                            }
                            0xb5 -> return null
                            0xb8, 0 -> if (sequence) return LegacySignature(LEGACY_PS, 10)
                        }
                        i++
                    }
                }
                at = end
            }
        }
        return null
    }

    /** A small MPEG-2 system stream must prove both its dimensions and its MPEG audio.
     * Exclude DVD private streams (including NAV), encrypted PES and extended-size video. */
    private fun smallProgram(): LegacySignature? {
        var at = 0
        var audio = false
        var sequence = false
        var extension = false
        var videoId = -1
        var packets = 0
        while (at + 4 <= length && at < 128 * 1024 && ++packets <= 256) {
            need(at + 4)
            if (be24(at) != 1) return null
            val code = b(at + 3)
            if (code == 0xb9) break
            if (code == 0xba) {
                need(at + 14)
                if (b(at + 4) and 0xc4 != 0x44 || b(at + 6) and 4 == 0 || b(at + 8) and 4 == 0 ||
                    b(at + 9) and 1 == 0 || b(at + 12) and 3 != 3 || b(at + 13) and 0xf8 != 0xf8) return null
                val count = b(at + 13) and 7
                at += 14
                need(at + count)
                repeat(count) { if (b(at++) != 0xff) return null }
                continue
            }
            if (code < 0xbb || code == 0xbd || code == 0xbf) return null
            need(at + 6)
            val size = b(at + 4) * 256 + b(at + 5)
            if (size == 0) return null
            val end = at + 6 + size
            need(end)
            if (code in 0xc0..0xef) {
                if (size < 3 || b(at + 6) and 0xf0 != 0x80) return null
                val start = at + 9 + b(at + 8)
                if (start > end) return null
                if (code < 0xe0) {
                    if (!audio && start + 4 <= end) audio = mpegAudio(start)
                } else {
                    if (videoId != -1 && videoId != code) return null
                    videoId = code
                    var i = start
                    while (i + 8 <= end) {
                        if (be24(i) == 1) when (b(i + 3)) {
                            0xb3 -> {
                                val width = (b(i + 4) shl 4) or (b(i + 5) ushr 4)
                                val height = ((b(i + 5) and 15) shl 8) or b(i + 6)
                                if (width !in 1..352 || height !in 1..288) return null
                                sequence = true
                            }
                            0xb5 -> if (sequence && b(i + 4) ushr 4 == 1) {
                                if (b(i + 5) and 1 != 0 || b(i + 6) and 0xe0 != 0) return null
                                extension = true
                            }
                        }
                        i++
                    }
                }
            }
            at = end
        }
        return if (extension && audio) LegacySignature(LEGACY_PS, 11) else null
    }

    private fun mpegAudio(at: Int): Boolean = b(at) == 0xff && b(at + 1) and 0xe0 == 0xe0 &&
        b(at + 1) and 0x18 != 8 && b(at + 1) and 6 != 0 && b(at + 2) ushr 4 in 1..14 &&
        b(at + 2) and 12 != 12 && b(at + 3) and 3 != 2

    private companion object {
        const val MAX_HEADER = 512 * 1024
        val OGM_VIDEO = "\u0001video".toByteArray()
        val OGM_DSHOW = "\u0001Direct Show Samples embedded in Ogg".toByteArray()
        val OGM_MPEG4 = setOf("XVID", "DIVX", "DX50", "FMP4", "MP4V", "MP4S", "M4S2", "3IV2")
        fun guidBytes(value: String) = value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val HEADER = guidBytes("3026b2758e66cf11a6d900aa0062ce6c")
        val STREAM = guidBytes("9107dcb7b7a9cf118ee600c00c205365")
        val VIDEO = guidBytes("c0ef19bc4d5bcf11a8fd00805f5c442b")
        val ENCRYPTION = guidBytes("fbb3112223bdd211b4b700a0c955fc6e")
        val EXT_ENCRYPTION = guidBytes("14e68a292226174cb935dae07ee9289c")
        val ADVANCED_ENCRYPTION = guidBytes("338505438169e6499b74ad12cb86d58c")
    }
}
