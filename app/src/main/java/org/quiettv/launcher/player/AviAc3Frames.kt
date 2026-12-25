package org.quiettv.launcher.player

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Ac3Util
import androidx.media3.extractor.ForwardingTrackOutput
import androidx.media3.extractor.TrackOutput
import java.io.EOFException

/**
 * AVI divides AC-3 by interleave time, sometimes in the middle of a sync frame.
 * Feed the decoder exactly one complete frame per sample, even across AVI chunks.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class AviAc3Frames(private val output: TrackOutput) : ForwardingTrackOutput(output) {
    private var ac3 = false
    private val pending by lazy { ByteArray(64 * 1024) }
    private val scratch = ByteArray(6)
    private val packet = ParsableByteArray()
    private var length = 0
    private var startUs = C.TIME_UNSET
    private var fallbackUs = 0L
    private var samples = 0L

    override fun format(format: Format) {
        ac3 = format.sampleMimeType == MimeTypes.AUDIO_AC3
        super.format(format)
    }

    fun reset(timeUs: Long) {
        length = 0
        startUs = C.TIME_UNSET
        fallbackUs = timeUs
        samples = 0L
    }

    override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean): Int =
        sampleData(input, length, allowEndOfInput, TrackOutput.SAMPLE_DATA_PART_MAIN)

    override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
        if (!ac3) return super.sampleData(input, length, allowEndOfInput, sampleDataPart)
        if (this.length == pending.size) drain(fallbackUs)
        val n = input.read(pending, this.length, minOf(length, pending.size - this.length))
        if (n == C.RESULT_END_OF_INPUT) {
            if (allowEndOfInput) return n
            throw EOFException()
        }
        this.length += n
        return n
    }

    override fun sampleData(data: ParsableByteArray, length: Int) =
        sampleData(data, length, TrackOutput.SAMPLE_DATA_PART_MAIN)

    override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
        if (!ac3) return super.sampleData(data, length, sampleDataPart)
        var remaining = length
        while (remaining > 0) {
            if (this.length == pending.size) drain(fallbackUs)
            val n = minOf(remaining, pending.size - this.length)
            data.readBytes(pending, this.length, n)
            this.length += n
            remaining -= n
        }
    }

    override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
        if (!ac3) return super.sampleMetadata(timeUs, flags, size, offset, cryptoData)
        require(cryptoData == null && offset == 0)
        drain(timeUs)
    }

    private fun drain(timeUs: Long) {
        if (startUs == C.TIME_UNSET) startUs = timeUs
        var position = 0
        while (position <= length - 6) {
            if (pending[position] != 0x0b.toByte() || pending[position + 1] != 0x77.toByte()) {
                position++
                continue
            }
            pending.copyInto(scratch, 0, position, position + 6)
            val size = Ac3Util.parseAc3SyncframeSize(scratch)
            val hz = when ((scratch[4].toInt() and 0xff) ushr 6) {
                0 -> 48000
                1 -> 44100
                2 -> 32000
                else -> 0
            }
            if (hz == 0 || size !in 128..3840 || ((scratch[5].toInt() and 0xff) ushr 3) > 10) {
                position++
                continue
            }
            if (size > length - position) break
            packet.reset(pending, position + size)
            packet.setPosition(position)
            output.sampleData(packet, size)
            output.sampleMetadata(startUs + samples * 1_000_000L / hz, C.BUFFER_FLAG_KEY_FRAME, size, 0, null)
            samples += 1536L
            position += size
        }
        if (position > 0) {
            pending.copyInto(pending, 0, position, length)
            length -= position
        }
    }
}
