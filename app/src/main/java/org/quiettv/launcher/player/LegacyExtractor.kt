package org.quiettv.launcher.player

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import java.io.IOException
import java.io.InterruptedIOException

/** Only selected local containers reach the callback-only FFmpeg demuxer. No path crosses JNI. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class LegacyExtractor(private val context: Context, private val uri: Uri) : Extractor {
    private var sequenceConfig: ByteArray? = null
    private var signature: LegacySignature? = null
    private lateinit var destination: ExtractorOutput
    private val packet = ParsableByteArray()
    private val meta = LongArray(3)
    private var streams: Array<Stream?> = emptyArray()
    private var pendingUs: Long? = null
    private var spark: FlvVp6Seek? = null
    private var handle = 0L
    private var reader: LegacyCursor? = null
    private var skipped = 0
    private var released = false

    private class Stream(val output: TrackOutput, val video: Boolean, val alignment: Int)

    override fun sniff(input: ExtractorInput): Boolean {
        if (input.position != 0L || input.length <= 0L || !canInspect(uri)) return false
        signature = try {
            LegacyProbe(confirmedRoutes, input.length) { data, at, n ->
                input.peekFully(data, at, n, true)
            }.let { header -> header.detect().also { sequenceConfig = header.sequenceConfig } }
        } finally {
            input.resetPeekPosition()
        }
        if (signature?.kind == LEGACY_PS && uri.lastPathSegment?.endsWith(".vob", true) == true) return false
        return signature != null && LegacyNative.available
    }

    override fun init(output: ExtractorOutput) {
        destination = output
    }

    @Synchronized
    override fun seek(position: Long, timeUs: Long) {
        if (released) return
        pendingUs = timeUs.coerceAtLeast(0)
        skipped = 0
    }

    @Synchronized
    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        if (released) throw InterruptedIOException()
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
        val known = signature ?: malformed()
        val size = input.length
        val cursor = reader ?: LegacyCursor(size) { legacyFile(context, uri, size) }.also { reader = it }
        cursor.bind(input)
        try {
            if (handle == 0L) {
                val kind = if (known.kind == LEGACY_PS && known.codec == 11) 5 else known.kind
                handle = LegacyNative.open(cursor, size, kind)
                if (cursor.failed) throw IOException("Media read failed")
                if (handle == 0L) malformed()
                try {
                    initialize(known, size)
                } catch (failure: Throwable) {
                    closeHandle()
                    throw failure
                }
                if (pendingUs == 0L) pendingUs = null
            }
            pendingUs?.let { timeUs ->
                cursor.reset()
                val key = spark?.let { map ->
                    inspectInput(context, uri) { input -> map.refine(timeUs, input) }
                } ?: 0L
                val moved = LegacyNative.seek(handle, timeUs, key)
                if (cursor.failed) throw IOException("Media seek failed")
                if (!moved) malformed()
                pendingUs = null
            }
            val count = LegacyNative.read(handle, packet.data, meta)
            if (cursor.failed) throw IOException("Media read failed")
            when (count) {
                0 -> return Extractor.RESULT_END_OF_INPUT
                -2 -> if (++skipped > 16384) malformed()
                in 1..MAX_PACKET -> {
                    skipped = 0
                    sample(count)
                }
                else -> throw ParserException.createForMalformedContainer("Legacy read code $count", null)
            }
            val next = cursor.rejoin() ?: return Extractor.RESULT_CONTINUE
            seekPosition.position = next
            return Extractor.RESULT_SEEK
        } catch (_: LinkageError) {
            throw ParserException.createForUnsupportedContainerFeature("Media decoder unavailable")
        } finally {
            cursor.unbind()
        }
    }

    private fun initialize(known: LegacySignature, size: Long) {
        val movie = LegacyNative.info(handle, -1) ?: malformed()
        if (movie.size != 2 || movie[0] !in 0L..MAX_US || movie[1] !in 1L..32L) malformed()
        var video = false
        streams = Array(movie[1].toInt()) { index ->
            val info = LegacyNative.info(handle, index) ?: malformed()
            if (info.size != 8) malformed()
            val format = Format.Builder().setId(index.toString())
            when (info[0]) {
                0L -> null
                1L -> {
                    if (video || info[1] != known.codec.toLong() || info[2] !in 1L..2048L || info[3] !in 1L..2048L) malformed()
                    video = true
                    format.setSampleMimeType("video/x-qt-" + (names.getOrNull(known.codec) ?: malformed()))
                        .setWidth(info[2].toInt()).setHeight(info[3].toInt())
                    if (info[6] in 1L..500_000L) format.setFrameRate(info[6] / 1000f)
                    if (info[7] in 1L..100_000L) format.setPixelWidthHeightRatio(info[7] / 1000f)
                    (LegacyNative.extra(handle, index)?.takeIf { it.isNotEmpty() } ?: sequenceConfig)?.let { extra ->
                        if (extra.size > 65536) malformed()
                        if (extra.isNotEmpty()) format.setInitializationData(listOf(extra))
                    }
                    val out = destination.track(index, C.TRACK_TYPE_VIDEO)
                    out.format(format.build())
                    Stream(out, true, 1)
                }
                2L -> {
                    if (info[4] !in 4000L..192000L || info[5] !in 1L..8L) malformed()
                    val channels = info[5].toInt()
                    format.setSampleRate(info[4].toInt()).setChannelCount(channels)
                    val mime = when (info[1]) {
                        100L -> MimeTypes.AUDIO_RAW
                        101L -> MimeTypes.AUDIO_AC3
                        102L -> MimeTypes.AUDIO_MPEG
                        103L -> MimeTypes.AUDIO_MPEG_L2
                        else -> malformed()
                    }
                    val pcm = mime == MimeTypes.AUDIO_RAW
                    if (pcm) format.setPcmEncoding(C.ENCODING_PCM_16BIT)
                    val out = destination.track(index, C.TRACK_TYPE_AUDIO)
                    out.format(format.setSampleMimeType(mime).build())
                    Stream(out, false, if (pcm) channels * 2 else 1)
                }
                else -> malformed()
            }
        }
        if (!video) malformed()
        packet.reset(MAX_PACKET)
        if (known.kind == LEGACY_FLV && movie[0] > 0) {
            spark = FlvVp6Seek(movie[0], size, null, spark = true)
        }
        destination.endTracks()
        destination.seekMap(if (movie[0] > 0) LegacyTimeline(movie[0]) else SeekMap.Unseekable(C.TIME_UNSET))
    }

    private fun sample(count: Int) {
        if (meta[0] !in 0L until streams.size.toLong() || meta[1] !in 0L..MAX_US || meta[2] !in 0L..1L) malformed()
        val stream = streams[meta[0].toInt()] ?: malformed()
        if (count % stream.alignment != 0) malformed()
        val flags = if (!stream.video || meta[2] == 1L) C.BUFFER_FLAG_KEY_FRAME else 0
        packet.reset(count)
        stream.output.sampleData(packet, count)
        stream.output.sampleMetadata(meta[1], flags, count, 0, null)
    }

    private fun malformed(): Nothing = throw ParserException.createForMalformedContainer("Invalid legacy media", null)

    private fun closeHandle() {
        val current = handle
        handle = 0L
        if (current != 0L) LegacyNative.close(current)
    }

    @Synchronized
    override fun release() {
        if (released) return
        released = true
        try {
            closeHandle()
        } finally {
            reader?.close()
            reader = null
            packet.reset(ByteArray(0))
            streams = emptyArray()
        }
    }

    private companion object {
        const val MAX_PACKET = 4 * 1024 * 1024
        const val MAX_US = 86_400_000_000L
        val names = listOf("", "wmv1", "wmv2", "wmv3", "vc1", "msmpeg4v1", "msmpeg4v2",
            "msmpeg4v3", "vp6", "flv1", "mpeg1video", "mpeg2video", "mpeg4")
    }
}

/** No file or network IO on seek-map lookups. The demuxer locates the preceding keyframe by time. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class LegacyTimeline(private val duration: Long) : SeekMap {
    override fun isSeekable() = true
    override fun getDurationUs() = duration
    override fun getSeekPoints(timeUs: Long) =
        SeekMap.SeekPoints(SeekPoint(timeUs.coerceIn(0L, duration - 1), 0L))
}
