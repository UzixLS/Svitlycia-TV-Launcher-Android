package org.quiettv.launcher.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.ForwardingExtractor
import androidx.media3.extractor.ForwardingExtractorInput
import androidx.media3.extractor.ForwardingExtractorOutput
import androidx.media3.extractor.ForwardingTrackOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.avi.AviExtractor
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Check RIFF/AVI first, preserving the relative order and behavior of every other extractor. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class AviExtractorsFactory(
    private val defaults: ExtractorsFactory = DefaultExtractorsFactory(),
) : ExtractorsFactory by defaults {
    override fun createExtractors() = adapt(defaults.createExtractors())

    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>) =
        adapt(defaults.createExtractors(uri, responseHeaders))

    private fun adapt(extractors: Array<out Extractor>): Array<Extractor> {
        // MP3 sniffing may find consecutive MP2 frames inside an AVI before the AVI
        // extractor runs. AviExtractor.sniff requires RIFF at 0 and "AVI " at 8.
        val avi = extractors.indexOfFirst { it is AviExtractor }
        return Array(extractors.size) { i ->
            when {
                avi < 0 || i > avi -> extractors[i]
                i == 0 -> AviLayerTwoExtractor(extractors[avi] as AviExtractor)
                else -> extractors[i - 1]
            }
        }
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
private class AviLayerTwoExtractor(delegate: AviExtractor) : ForwardingExtractor(delegate) {
    private var headerSize = -1
    private var layerTwoTracks: Set<Int> = emptySet()
    private val labels = mutableMapOf<Int, String>()
    private val resetters = mutableListOf<(Long) -> Unit>()

    override fun seek(position: Long, timeUs: Long) {
        resetters.forEach { reset -> reset(timeUs) }
        super.seek(position, timeUs)
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        // Media3 1.8 reads RIFF/AVI, then the 12-byte LIST hdrl header, then its body
        // in one readFully. If the layout changes, fall back to the untouched extractor.
        val start = input.position
        if (start != 12L && start != 24L) return super.read(input, seekPosition)
        val headerInput = object : ForwardingExtractorInput(input) {
            override fun readFully(target: ByteArray, offset: Int, length: Int) {
                val position = this.position
                super.readFully(target, offset, length)
                if (position == 12L && length == 12) {
                    val bytes = ByteBuffer.wrap(target).order(ByteOrder.LITTLE_ENDIAN)
                    val size = bytes.getInt(offset + 4)
                    headerSize = if (
                        bytes.getInt(offset) == AviExtractor.FOURCC_LIST &&
                        bytes.getInt(offset + 8) == AviExtractor.FOURCC_hdrl && size >= 4
                    ) size - 4 else -1
                } else if (position == 24L && length == headerSize) {
                    labels.clear()
                    layerTwoTracks = AviAudioHeader.adapt(target, offset, length, labels)
                }
            }
        }
        return super.read(headerInput, seekPosition)
    }

    override fun init(output: ExtractorOutput) {
        super.init(object : ForwardingExtractorOutput(output) {
            override fun track(id: Int, type: Int): TrackOutput {
                val delegate = super.track(id, type)
                if (type != C.TRACK_TYPE_AUDIO) return delegate
                val ac3 = AviAc3Frames(delegate).also { resetters.add(it::reset) }
                val track = AviMpegFrames(ac3).also { resetters.add(it::reset) }
                if (id !in layerTwoTracks && id !in labels) return track
                return object : ForwardingTrackOutput(track) {
                    override fun format(format: Format) {
                        val builder = format.buildUpon()
                        if (id in layerTwoTracks) builder.setSampleMimeType(MimeTypes.AUDIO_MPEG_L2)
                        labels[id]?.let { builder.setLabels(emptyList()).setLabel(it) }
                        super.format(builder.build())
                    }
                }
            }
        })
    }
}
