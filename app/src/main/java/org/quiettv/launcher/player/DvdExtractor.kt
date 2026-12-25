package org.quiettv.launcher.player

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ForwardingExtractor
import androidx.media3.extractor.ForwardingExtractorOutput
import androidx.media3.extractor.ForwardingTrackOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import java.io.EOFException

/** Preserve ordinary PS probing and extraction. No external files or seeks. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class DvdExtractor(extractor: Extractor) : ForwardingExtractor(extractor) {
    private var active: ExtractorInput? = null
    private var clock: DvdTimeline? = null
    private val header = ByteArray(DvdTimeline.HEADER)

    override fun init(output: ExtractorOutput) {
        super.init(object : ForwardingExtractorOutput(output) {
            override fun seekMap(seekMap: SeekMap) {
                val input = active
                if (input != null && input.position == 0L && DvdTimeline.suspect(input.length, seekMap.durationUs)) {
                    val bytes = ByteArray(input.length.coerceAtMost(DvdTimeline.PREFIX.toLong()).toInt())
                    if (peek(input, bytes)) clock = DvdTimeline.detect(bytes, input.length, seekMap.durationUs)
                }
                super.seekMap(if (clock == null) seekMap else SeekMap.Unseekable(C.TIME_UNSET))
            }

            override fun track(id: Int, type: Int): TrackOutput {
                val output = super.track(id, type)
                val timeline = clock ?: return output
                if (type != C.TRACK_TYPE_VIDEO && type != C.TRACK_TYPE_AUDIO) return output
                return object : ForwardingTrackOutput(output) {
                    override fun sampleMetadata(
                        timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?,
                    ) = super.sampleMetadata(timeline.timeUs(id, timeUs), flags, size, offset, cryptoData)
                }
            }
        })
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        active = input
        try {
            val timeline = clock
            if (timeline != null && input.position == timeline.nextPosition &&
                input.length - input.position >= header.size && peek(input, header)) {
                timeline.observe(input.position, header)
            }
            return super.read(input, seekPosition)
        } finally {
            active = null
        }
    }

    override fun seek(position: Long, timeUs: Long) {
        if (position == 0L) clock?.reset()
        super.seek(position, timeUs)
    }

    private fun peek(input: ExtractorInput, bytes: ByteArray): Boolean {
        input.resetPeekPosition()
        return try {
            input.peekFully(bytes, 0, bytes.size, true)
        } catch (_: EOFException) {
            false
        } finally {
            input.resetPeekPosition()
        }
    }
}
