package org.quiettv.launcher.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.AacUtil
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ForwardingExtractor
import androidx.media3.extractor.MpegAudioUtil
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.flv.FlvExtractor
import java.io.EOFException

internal const val FLV_VP6_MIME = "video/x-vnd.on2.vp6f"

internal data class Vp6Dimensions(val width: Int, val height: Int, val crop: Byte)

/** FLV VideoData includes a descriptor and one crop byte. Both precede the VP6 packet. */
internal fun vp6Dimensions(tag: ByteArray, start: Int, size: Int): Vp6Dimensions? {
    if (start < 0 || size < 10 || start > tag.size - size || tag.flvByte(start) != 0x14) return null
    val flags = tag.flvByte(start + 2)
    val profile = tag.flvByte(start + 3)
    if (flags and 128 != 0 || profile ushr 3 > 8) return null
    val split = flags and 1 != 0 || profile and 6 == 0
    val rows = start + if (split) 6 else 4
    val crop = tag.flvByte(start + 1)
    val height = tag.flvByte(rows) * 16 - (crop and 15)
    val width = tag.flvByte(rows + 1) * 16 - (crop ushr 4)
    if (width !in 1..2048 || height !in 1..2048) return null
    return Vp6Dimensions(width, height, crop.toByte())
}

/**
 * Retain the Media3 FLV extractor for everything except an explicit VP6F first video
 * tag. Inspect at most the initial script/audio prefix, never open another file to sniff.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class FlvVp6(
    delegate: FlvExtractor,
    private val probe: ((PositionedInput) -> Long?) -> Long?,
) : ForwardingExtractor(delegate) {
    private var vp6: Vp6Packets? = null

    override fun sniff(input: ExtractorInput): Boolean {
        vp6 = null
        val bytes = ByteArray(12)
        input.peekFully(bytes, 0, 3)
        if (bytes.flv24(0) != 0x464c56) return false
        input.peekFully(bytes, 3, 6)
        val start = bytes.flv32(5)
        if (start !in 9..65536) return false
        // Old muxers sometimes left one reserved bit set. Only accept that
        // signature if the independent VP6F reader can validate the first key.
        if (start == 9 && bytes.flvByte(3) == 1 && bytes.flvByte(4) == 0x0d) {
            return try {
                if (!confirmedVp6(input, bytes)) return false
                vp6 = Vp6Packets(probe)
                true
            } catch (_: EOFException) {
                false
            } finally {
                input.resetPeekPosition()
            }
        }
        input.resetPeekPosition()
        if (!super.sniff(input)) return false
        try {
            input.resetPeekPosition()
            input.advancePeekPosition(start + 4)
            repeat(128) {
                if (!input.peekFully(bytes, 0, 11, true)) return true
                val count = bytes.flv24(1)
                if (bytes.flvByte(0) == 9 && count > 0) {
                    input.peekFully(bytes, 11, 1)
                    if (bytes.flvByte(11) and 15 == 4) vp6 = Vp6Packets(probe)
                    return true
                }
                if (input.peekPosition - input.position + count + 4 > 2_097_152) return true
                input.advancePeekPosition(count + 4)
            }
        } catch (_: EOFException) {
            // Leave all other and incomplete streams to their standard parser.
        } finally {
            input.resetPeekPosition()
        }
        return true
    }

    private fun confirmedVp6(input: ExtractorInput, bytes: ByteArray): Boolean {
        input.peekFully(bytes, 0, 4)
        if (bytes.flv32(0) != 0) return false
        repeat(128) {
            input.peekFully(bytes, 0, 11)
            val type = bytes.flvByte(0)
            val count = bytes.flv24(1)
            if (count < 1 || input.peekPosition - input.position + count + 4 > 2_097_152 ||
                bytes.flv24(8) != 0) return false
            when (type) {
                9 -> {
                    if (count < 10) return false
                    input.peekFully(bytes, 0, 10)
                    if (vp6Dimensions(bytes, 0, 10) == null) return false
                    input.advancePeekPosition(count - 10)
                }
                8, 18 -> input.advancePeekPosition(count)
                else -> return false
            }
            input.peekFully(bytes, 0, 4)
            if (bytes.flv32(0) != count + 11) return false
            if (type == 9) return true
        }
        return false
    }

    override fun init(output: ExtractorOutput) {
        val packets = vp6 ?: return super.init(output)
        packets.output = output
    }

    override fun seek(position: Long, timeUs: Long) {
        val packets = vp6 ?: return super.seek(position, timeUs)
        packets.seek(timeUs)
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int =
        vp6?.read(input, seekPosition) ?: super.read(input, seekPosition)
}

/** A single reusable payload buffer, with type-specific caps before allocation. */
@androidx.annotation.OptIn(UnstableApi::class)
private class Vp6Packets(private val probe: ((PositionedInput) -> Long?) -> Long?) {
    lateinit var output: ExtractorOutput
    private val scratch = ByteArray(11)
    private var payload = ByteArray(4096)
    private val packet = ParsableByteArray()
    private var video: TrackOutput? = null
    private var audio: TrackOutput? = null
    private var metadata: FlvVp6Metadata? = null
    private var timeline: FlvVp6Seek? = null
    private var pendingUs: Long? = null
    private var dimensions: Vp6Dimensions? = null
    private var audioExpected = false
    private var audioCodec = -1
    private var initialTags = 0

    fun seek(us: Long) {
        pendingUs = us.coerceAtLeast(0)
    }

    private fun malformed(): Nothing = throw ParserException.createForMalformedContainer("Invalid VP6F tag", null)

    fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        val index = timeline
        val target = pendingUs
        pendingUs = null
        if (index != null && target != null) {
            val point = index.known(target)
            val where = if (index.isSeekable && target - point.timeUs > 1_500_000L) {
                probe { index.refine(target, it) } ?: point.position
            } else point.position
            if (where != input.position) {
                seekPosition.position = where
                return Extractor.RESULT_SEEK
            }
        }

        if (input.position == 0L) {
            input.readFully(scratch, 0, 9)
            val start = scratch.flv32(5)
            if (start !in 9..65536 || scratch.flv24(0) != 0x464c56) malformed()
            audioExpected = scratch.flvByte(4) and 4 != 0
            input.skipFully(start - 9 + 4)
        }
        val position = input.position
        if (!input.readFully(scratch, 0, 11, true)) {
            if (video == null) malformed()
            if (timeline == null) finish(input.length)
            return Extractor.RESULT_END_OF_INPUT
        }
        val type = scratch.flvByte(0)
        val size = scratch.flv24(1)
        val us = scratch.flvTimeUs(0)
        if (input.length >= 0 && input.length - input.position < size.toLong()) malformed()
        val limit = when (type) {
            8 -> 256 * 1024
            9 -> 4 * 1024 * 1024
            18 -> if (timeline == null && metadata == null) 2 * 1024 * 1024 else 0
            else -> 0
        }
        if (size > limit && (type == 8 || type == 9)) malformed()
        if (size in 1..limit) {
            if (payload.size < size) payload = ByteArray(maxOf(size, payload.size * 2).coerceAtMost(4 * 1024 * 1024))
            input.readFully(payload, 0, size)
            when (type) {
                9 -> picture(size, us, position)
                8 -> sound(size, us)
                18 -> metadata = FlvVp6Metadata.read(payload, size)
            }
        } else input.skipFully(size)
        if (input.length < 0 || input.length - input.position >= 4) input.skipFully(4)
        if (timeline == null) {
            initialTags++
            if (video != null && (!audioExpected || audio != null || initialTags >= 128)) finish(input.length)
            if (video == null && (initialTags > 1024 || input.position > 8_388_608L)) malformed()
        }
        return Extractor.RESULT_CONTINUE
    }

    private fun finish(length: Long) {
        val duration = metadata?.durationUs?.takeIf { it > 0 } ?: probe(::flvEndUs) ?: C.TIME_UNSET
        val seek = FlvVp6Seek(duration, length, metadata)
        timeline = seek
        output.seekMap(seek)
        output.endTracks()
    }

    private fun picture(size: Int, us: Long, position: Long) {
        val descriptor = payload.flvByte(0)
        if (descriptor ushr 4 == 5 || size <= 2) return
        if (descriptor and 15 != 4) malformed()
        val key = descriptor == 0x14 && payload.flvByte(2) and 128 == 0
        if (key) {
            val next = vp6Dimensions(payload, 0, size) ?: malformed()
            if (next != dimensions) {
                val track = video ?: output.track(9, C.TRACK_TYPE_VIDEO).also { video = it }
                track.format(Format.Builder().setSampleMimeType(FLV_VP6_MIME)
                    .setContainerMimeType(MimeTypes.VIDEO_FLV)
                    .setWidth(next.width).setHeight(next.height)
                    .setInitializationData(listOf(byteArrayOf(next.crop))).build())
                dimensions = next
            }
            timeline?.remember(us, position)
        }
        video?.let { sample(it, 2, size, us, key) }
    }

    private fun sound(size: Int, us: Long) {
        if (size < 2 || audio == null && timeline != null) return
        val tag = payload.flvByte(0)
        val codec = tag ushr 4
        if (audio != null && audioCodec != codec) return
        when (codec) {
            2, 14 -> {
                if (audio == null) {
                    val header = MpegAudioUtil.Header()
                    val valid = size >= 5 && header.setForHeaderData(payload.flv32(1))
                    val rate = if (valid) header.sampleRate else if (codec == 14) 8000
                        else 44100 shr (3 - ((tag ushr 2) and 3))
                    val channels = if (valid) header.channels else 1 + (tag and 1)
                    audio = output.track(8, C.TRACK_TYPE_AUDIO).also {
                        it.format(Format.Builder().setSampleMimeType(MimeTypes.AUDIO_MPEG)
                            .setSampleRate(rate).setChannelCount(channels).build())
                    }
                    audioCodec = codec
                }
                sample(requireNotNull(audio), 1, size, us, true)
            }
            10 -> when (payload.flvByte(1)) {
                0 -> {
                    if (size !in 4..4098) return
                    val bytes = payload.copyOfRange(2, size)
                    val config = try {
                        AacUtil.parseAudioSpecificConfig(bytes)
                    } catch (_: ParserException) {
                        return
                    } catch (_: RuntimeException) {
                        return
                    }
                    val track = audio ?: output.track(8, C.TRACK_TYPE_AUDIO).also { audio = it }
                    audioCodec = codec
                    track.format(Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC)
                        .setSampleRate(config.sampleRateHz).setChannelCount(config.channelCount)
                        .setCodecs(config.codecs).setInitializationData(listOf(bytes)).build())
                }
                1 -> if (size > 2) audio?.let { sample(it, 2, size, us, true) }
            }
        }
    }

    private fun sample(track: TrackOutput, start: Int, total: Int, us: Long, key: Boolean) {
        packet.reset(payload, total)
        packet.setPosition(start)
        track.sampleData(packet, total - start)
        track.sampleMetadata(us, if (key) C.BUFFER_FLAG_KEY_FRAME else 0, total - start, 0, null)
    }
}
