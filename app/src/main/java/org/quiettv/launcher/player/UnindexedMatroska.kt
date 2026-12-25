package org.quiettv.launcher.player

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.ForwardingExtractor
import androidx.media3.extractor.ForwardingExtractorOutput
import androidx.media3.extractor.ForwardingTrackOutput
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.flv.FlvExtractor
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser

/** Keep ordinary AVI, MP4 and all indexed Matroska streams on their original extraction path. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class LocalExtractors(
    private val context: Context,
    private val length: MovieLength?,
    private val defaults: ExtractorsFactory = AviExtractorsFactory(),
) : ExtractorsFactory by defaults {
    @Volatile var declaredVideo: Boolean = false
        private set
    // Mirror DefaultExtractorsFactory for our own local Matroska instance only.
    private var subtitles: SubtitleParser.Factory = DefaultSubtitleParserFactory()
    private var transcodeText = true

    override fun setSubtitleParserFactory(factory: SubtitleParser.Factory): ExtractorsFactory {
        defaults.setSubtitleParserFactory(factory)
        subtitles = factory
        return this
    }

    override fun experimentalSetTextTrackTranscodingEnabled(enabled: Boolean): ExtractorsFactory {
        defaults.experimentalSetTextTrackTranscodingEnabled(enabled)
        transcodeText = enabled
        return this
    }

    private fun localMatroska(original: MatroskaExtractor): MatroskaExtractor {
        if (defaults !is AviExtractorsFactory || original.javaClass != MatroskaExtractor::class.java) return original
        val flags = if (transcodeText) 0 else MatroskaExtractor.FLAG_EMIT_RAW_SUBTITLE_DATA
        return LocalMatroskaExtractor(subtitles, flags)
    }

    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> {
        val extractors = defaults.createExtractors(uri, responseHeaders)
        if (!canInspect(uri)) return extractors
        return Array(extractors.size + 1) { i ->
            if (i == 0) return@Array LegacyExtractor(context, uri)
            val extractor = extractors[i - 1]
            when (extractor) {
                is androidx.media3.extractor.mp4.Mp4Extractor -> ClassicMov(extractor) { declaredVideo = true }
                is androidx.media3.extractor.ts.PsExtractor -> DvdExtractor(extractor)
                is FlvExtractor -> FlvAvc(FlvVp6(extractor) { read -> inspectInput(context, uri, read) }) {
                    inspectInput(context, uri, it)
                }
                is MatroskaExtractor -> UnindexedMatroska(localMatroska(extractor), length) { us -> locate(uri, us) }.apply {
                    vfw = { id, format -> inspectInput(context, uri) { VfwAvc.format(it, id, format) } }
                }
                is LocalAviExtractor -> extractor.apply {
                    indexLoader = { data, offset, length ->
                        inspectInput(context, uri) { channel -> OpenDmlIndex.parse(data, offset, length, channel) }
                    }
                }
                else -> extractor
            }
        }
    }

    private fun locate(uri: Uri, durationUs: Long): ClusterLocator? {
        val index = inspectInput(context, uri) { MatroskaClusters.open(it, durationUs) } ?: return null
        return object : ClusterLocator {
            override fun known(timeUs: Long) = index.known(timeUs)
            override fun floor(timeUs: Long) = inspectInput(context, uri) { index.floor(it, timeUs) } ?: index.known(timeUs)
        }
    }

}

internal interface ClusterLocator {
    fun known(timeUs: Long): ClusterPoint
    fun floor(timeUs: Long): ClusterPoint
}

/**
 * The public map answers immediately with an already verified cluster. Refine the offset
 * only when Media3 actually loads after a seek, on the extractor thread. No file reads in
 * getSeekPoints, no synthetic timestamps and no scanning the whole movie at startup.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class UnindexedMatroska(
    extractor: Extractor,
    private val length: MovieLength? = null,
    private val locate: (Long) -> ClusterLocator?,
) : ForwardingExtractor(extractor) {
    var vfw: ((Int, Format) -> Format?)? = null
    private var clusters: ClusterLocator? = null
    private var pendingUs: Long? = null

    override fun init(output: ExtractorOutput) {
        super.init(object : ForwardingExtractorOutput(output) {
            override fun track(id: Int, type: Int): TrackOutput {
                val delegate = super.track(id, type)
                val adapt = vfw ?: return delegate
                if (type != C.TRACK_TYPE_VIDEO) return delegate
                return object : ForwardingTrackOutput(delegate) {
                    override fun format(format: Format) {
                        val adjusted = if (VfwAvc.candidate(format)) adapt(id, format) else null
                        super.format(adjusted ?: format)
                    }
                }
            }

            override fun seekMap(seekMap: SeekMap) {
                length?.notice(seekMap)
                val duration = seekMap.durationUs
                val backup = if (!seekMap.isSeekable && duration > 0) locate(duration) else null
                clusters = backup
                if (backup == null) return super.seekMap(seekMap)
                super.seekMap(object : SeekMap {
                    override fun isSeekable() = true
                    override fun getDurationUs() = duration
                    override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
                        val point = backup.known(preroll(timeUs))
                        return SeekMap.SeekPoints(SeekPoint(point.timeUs, point.position))
                    }
                })
            }
        })
    }

    // Allow time for a decoder to reach a keyframe even if clusters begin on audio.
    private fun preroll(timeUs: Long) = (timeUs.coerceAtLeast(0L) - 5_000_000L).coerceAtLeast(0L)

    override fun seek(position: Long, timeUs: Long) {
        val index = clusters
        if (index == null || timeUs <= 0L) {
            pendingUs = null
            super.seek(position, timeUs)
        } else {
            pendingUs = timeUs
        }
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        pendingUs?.let { timeUs ->
            pendingUs = null
            val point = clusters?.floor(preroll(timeUs))
            val position = point?.position ?: input.position
            super.seek(position, timeUs)
            if (position != input.position) {
                seekPosition.position = position
                return Extractor.RESULT_SEEK
            }
        }
        return super.read(input, seekPosition)
    }
}
