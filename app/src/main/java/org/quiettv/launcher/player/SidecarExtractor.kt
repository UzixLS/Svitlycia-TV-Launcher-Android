package org.quiettv.launcher.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableBitArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Ac3Util
import androidx.media3.extractor.ConstantBitrateSeekMap
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ForwardingExtractor
import androidx.media3.extractor.ForwardingExtractorOutput
import androidx.media3.extractor.ForwardingSeekMap
import androidx.media3.extractor.ForwardingTrackOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.ts.Ac3Extractor

/**
 * A sidecar participates in seeks at the video's playhead, even when enabled mid-film.
 * Map positions into the file's own clock and return samples in the movie's clock.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class SidecarExtractor(
    extractor: Extractor,
    private val delayUs: Long,
    private val fileSize: Long = 0,
) : ForwardingExtractor(extractor) {
    private val rawAc3 = extractor is Ac3Extractor
    private var ac3Map: ConstantBitrateSeekMap? = null
    private var ac3BaseUs = 0L
    private var waitingForHeader: ExtractorOutput? = null

    override fun init(output: ExtractorOutput) {
        super.init(object : ForwardingExtractorOutput(output) {
            override fun seekMap(seekMap: SeekMap) {
                // Raw AC-3 extractor declares Unseekable before seeing its first header.
                if (rawAc3 && !seekMap.isSeekable) waitingForHeader = output
                else output.seekMap(shifted(seekMap))
            }

            override fun track(id: Int, type: Int): TrackOutput {
                val track = super.track(id, type)
                if (!rawAc3 && delayUs == 0L) return track
                return object : ForwardingTrackOutput(track) {
                    private var ac3Rate = 0

                    override fun format(format: Format) {
                        ac3Rate = if (rawAc3 && format.sampleMimeType == MimeTypes.AUDIO_AC3) format.sampleRate else 0
                        super.format(format)
                    }

                    override fun sampleMetadata(
                        timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?,
                    ) {
                        val localTimeUs = rawAc3TimeUs(timeUs, ac3Rate)
                        super.sampleMetadata(localTimeUs + ac3BaseUs + delayUs, flags, size, offset, cryptoData)
                    }
                }
            }
        })
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        waitingForHeader?.let { output ->
            ac3Map = readAc3Map(input)
            output.seekMap(shifted(ac3Map ?: SeekMap.Unseekable(C.TIME_UNSET)))
            waitingForHeader = null
        }
        return super.read(input, seekPosition)
    }

    override fun seek(position: Long, timeUs: Long) {
        // Ac3Extractor restarts its timestamp at zero on every seek. Use the actual
        // frame boundary, not the requested position between two frames.
        ac3BaseUs = ac3Map?.getTimeUsAtPosition(position) ?: 0L
        super.seek(position, sidecarPosition(timeUs, delayUs))
    }

    private fun shifted(map: SeekMap): SeekMap {
        if (delayUs == 0L) return map
        return object : ForwardingSeekMap(map) {
            override fun getDurationUs(): Long = map.durationUs.let {
                if (it == C.TIME_UNSET) it else (it + delayUs).coerceAtLeast(0)
            }

            override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
                val points = map.getSeekPoints(sidecarPosition(timeUs, delayUs))
                fun move(point: SeekPoint) = SeekPoint(point.timeUs + delayUs, point.position)
                return SeekMap.SeekPoints(move(points.first), move(points.second))
            }
        }
    }

    private fun readAc3Map(input: ExtractorInput): ConstantBitrateSeekMap? {
        val size = input.length.takeIf { it > 0 } ?: fileSize
        if (size <= 0 || input.position != 0L) return null
        val header = ByteArray(128)
        try {
            // No ID3, E-AC-3 or arbitrary-data guesses. The AC-3 sync frame carries its bitrate.
            input.peekFully(header, 0, header.size)
            return ac3SeekMap(header, size)
        } finally {
            input.resetPeekPosition()
        }
    }
}

internal fun sidecarPosition(movieTimeUs: Long, delayUs: Long) = (movieTimeUs - delayUs).coerceAtLeast(0L)


@androidx.annotation.OptIn(UnstableApi::class)
internal fun ac3SeekMap(header: ByteArray, size: Long): ConstantBitrateSeekMap? {
    if (header.size < 128 || size <= 0 || header[0] != 0x0b.toByte() || header[1] != 0x77.toByte()) return null
    // Enhanced AC-3 does not have a guaranteed constant bitrate.
    if (((header[5].toInt() and 0xff) ushr 3) > 10) return null
    val frame = Ac3Util.parseAc3SyncframeInfo(ParsableBitArray(header))
    if (frame.mimeType != MimeTypes.AUDIO_AC3 || frame.bitrate <= 0 || frame.frameSize <= 0) return null
    // 44.1 kHz interleaves two frame lengths. The extractor scans to the next sync word.
    val alignment = if (frame.sampleRate == 44100) 1 else frame.frameSize
    return ConstantBitrateSeekMap(size, 0, frame.bitrate, alignment)
}


/**
 * Ac3Reader 1.8 repeatedly adds the truncated duration of one 1536-sample frame.
 * Restore the fractional part before adding the seek anchor or the user-defined delay.
 * Raw time restarts at zero on seek, so the adjustment does not accumulate across seeks.
 */
internal fun rawAc3TimeUs(timeUs: Long, sampleRate: Int): Long {
    if (sampleRate != 44_100 || timeUs <= 0L) return timeUs
    val frameNumerator = 1536L * 1_000_000L
    val frames = timeUs / (frameNumerator / sampleRate)
    return timeUs + frames * (frameNumerator % sampleRate) / sampleRate
}
