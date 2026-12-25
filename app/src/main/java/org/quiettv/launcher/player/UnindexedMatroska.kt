package org.quiettv.launcher.player

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.ForwardingExtractor
import androidx.media3.extractor.ForwardingExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.mkv.MatroskaExtractor
import java.io.IOException
import java.nio.channels.FileChannel

/** Keep ordinary AVI, MP4 and all indexed Matroska streams on their original extraction path. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class LocalExtractors(
    private val resolver: ContentResolver,
    private val length: MovieLength?,
    private val defaults: ExtractorsFactory = AviExtractorsFactory(),
) : ExtractorsFactory by defaults {
    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> {
        val extractors = defaults.createExtractors(uri, responseHeaders)
        if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority != MediaStore.AUTHORITY) return extractors
        return Array(extractors.size) { i ->
            val extractor = extractors[i]
            when (extractor) {
                is MatroskaExtractor -> UnindexedMatroska(extractor, length) { us -> locate(uri, us) }
                is LocalAviExtractor -> extractor.apply {
                    indexLoader = { data, offset, length ->
                        this@LocalExtractors.read(uri) { channel -> OpenDmlIndex.parse(data, offset, length, channel) }
                    }
                }
                else -> extractor
            }
        }
    }

    private fun locate(uri: Uri, durationUs: Long): ClusterLocator? {
        val index = read(uri) { MatroskaClusters.open(it, durationUs) } ?: return null
        return object : ClusterLocator {
            override fun known(timeUs: Long) = index.known(timeUs)
            override fun floor(timeUs: Long) = read(uri) { index.floor(it, timeUs) } ?: index.known(timeUs)
        }
    }

    // Open a separate read-only descriptor only while refining a position. A non-seekable
    // provider, unplug or revocation always leaves the last validated point in force.
    private inline fun <T> read(uri: Uri, operation: (FileChannel) -> T?): T? {
        return try {
            val file = resolver.openFileDescriptor(uri, "r") ?: return null
            ParcelFileDescriptor.AutoCloseInputStream(file).use { operation(it.channel) }
        } catch (_: IOException) {
            null
        } catch (_: RuntimeException) {
            null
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
    private var clusters: ClusterLocator? = null
    private var pendingUs: Long? = null

    override fun init(output: ExtractorOutput) {
        super.init(object : ForwardingExtractorOutput(output) {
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
