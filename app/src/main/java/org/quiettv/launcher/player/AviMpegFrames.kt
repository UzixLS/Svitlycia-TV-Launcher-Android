package org.quiettv.launcher.player

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.ForwardingTrackOutput
import androidx.media3.extractor.MpegAudioUtil
import androidx.media3.extractor.TrackOutput
import java.io.EOFException
import java.nio.ByteBuffer

/** AVI interleaving may concatenate MP2 / MP3 frames or divide one frame across several chunks. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class AviMpegFrames(private val output: TrackOutput) : ForwardingTrackOutput(output) {
    private val pending by lazy { ByteBuffer.allocate(64 * 1024) }
    private val header = MpegAudioUtil.Header()
    private val following = MpegAudioUtil.Header()
    private val frame = ParsableByteArray()
    private var mpegMime: String? = null
    private var rate = 0
    private var channels = 0
    private var length = 0
    private var resync = false
    private var anchorUs = C.TIME_UNSET
    private var fallbackUs = 0L
    private var samples = 0L

    override fun format(format: Format) {
        mpegMime = format.sampleMimeType?.takeIf {
            it == MimeTypes.AUDIO_MPEG_L2 || it == MimeTypes.AUDIO_MPEG
        }
        rate = format.sampleRate
        channels = format.channelCount
        reset(0L)
        super.format(format)
    }

    /** Called on every extractor seek. No bytes from the old position may reach the decoder. */
    fun reset(timeUs: Long) {
        length = 0
        resync = false
        anchorUs = C.TIME_UNSET
        fallbackUs = timeUs.coerceAtLeast(0)
        samples = 0L
    }

    override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean): Int =
        sampleData(input, length, allowEndOfInput, TrackOutput.SAMPLE_DATA_PART_MAIN)

    override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
        if (mpegMime == null) return super.sampleData(input, length, allowEndOfInput, sampleDataPart)
        if (this.length == pending.capacity()) drain(fallbackUs)
        val count = input.read(pending.array(), this.length, minOf(length, pending.capacity() - this.length))
        if (count == C.RESULT_END_OF_INPUT) {
            if (allowEndOfInput) return count
            throw EOFException()
        }
        this.length += count
        return count
    }

    override fun sampleData(data: ParsableByteArray, length: Int) =
        sampleData(data, length, TrackOutput.SAMPLE_DATA_PART_MAIN)

    override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
        if (mpegMime == null) return super.sampleData(data, length, sampleDataPart)
        var remaining = length
        while (remaining > 0) {
            if (this.length == pending.capacity()) drain(fallbackUs)
            val count = minOf(remaining, pending.capacity() - this.length)
            data.readBytes(pending.array(), this.length, count)
            this.length += count
            remaining -= count
        }
    }

    override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
        if (mpegMime == null) return super.sampleMetadata(timeUs, flags, size, offset, cryptoData)
        require(cryptoData == null && offset == 0)
        drain(if (timeUs == C.TIME_UNSET) fallbackUs else timeUs)
    }

    private fun valid(at: Int, parsed: MpegAudioUtil.Header): Boolean =
        pending.get(at) == 0xff.toByte() &&
            parsed.setForHeaderData(pending.getInt(at)) &&
            parsed.mimeType == mpegMime &&
            parsed.frameSize in 4..MpegAudioUtil.MAX_FRAME_SIZE_BYTES &&
            (rate <= 0 || parsed.sampleRate == rate) &&
            (channels <= 0 || parsed.channels == channels)

    private fun drain(timeUs: Long) {
        if (length == 0) return
        if (anchorUs == C.TIME_UNSET) anchorUs = timeUs
        var at = 0
        while (at <= length - 4) {
            if (!valid(at, header)) {
                at++
                resync = true
                continue
            }
            val end = at + header.frameSize
            if (end > length) break
            // After a cut, sync bits can occur inside the previous frame. When present,
            // verify the next header at the exact byte predicted by the MPEG header.
            if (resync && end <= length - 4 &&
                (!valid(end, following) || following.sampleRate != header.sampleRate)
            ) {
                at++
                continue
            }
            resync = false
            if (rate <= 0) rate = header.sampleRate
            if (channels <= 0) channels = header.channels
            frame.reset(pending.array(), end)
            frame.setPosition(at)
            output.sampleData(frame, header.frameSize)
            // Individual AVI chunk timestamps can overlap a long preroll chunk. Derive
            // every PTS from the total sample count, avoiding cumulative 44.1 kHz drift.
            val pts = anchorUs + samples * 1_000_000L / rate
            output.sampleMetadata(pts, C.BUFFER_FLAG_KEY_FRAME, header.frameSize, 0, null)
            samples += header.samplesPerFrame
            at = end
        }
        if (at > 0) {
            pending.array().copyInto(pending.array(), 0, at, length)
            length -= at
        }
    }
}
