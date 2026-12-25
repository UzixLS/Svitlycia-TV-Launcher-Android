package org.quiettv.launcher.player

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.FilteringMediaSource
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MediaSourceEventListener
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleExtractor
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import java.io.IOException

/**
 * Attach only the related files already matched by the catalog. No directory walks,
 * file-name probing or alternate URIs. The primary video owns the timeline.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class MovieSources(private val context: Context) {
    private val data = DefaultDataSource.Factory(context, SmbDataSource.Factory(context))
    var length: MovieLength? = null
        private set
    private val handler = Handler(Looper.getMainLooper())
    private var generation = 0
    private var primaryExtractors: LocalExtractors? = null
    val declaredVideo get() = primaryExtractors?.declaredVideo == true
    var sidecars: List<Entry> = emptyList()
        private set
    var failedSidecar: Entry? = null
        private set

    fun create(file: Entry, exclude: Set<String>): MediaSource {
        val token = ++generation
        primaryExtractors = null
        failedSidecar = null
        sidecars = emptyList()
        length?.cancel()
        file.live?.let { live ->
            length = null
            return live.client.source(live.program)
        }
        val uri = requireNotNull(file.uri)
        val media = MediaItem.fromUri(uri)
        length = if (file.kind == Kind.VIDEO && file.externalAudio.isEmpty() && file.id.endsWith(".mkv", true)) {
            MovieLength(context, uri, file.size)
        } else null
        if (file.kind == Kind.AUDIO && file.id.endsWith(".ac3", ignoreCase = true)) {
            return sound(file, media, 0)
        }
        val extractors = LocalExtractors(context, length)
        primaryExtractors = extractors
        val primary = DefaultMediaSourceFactory(data, extractors).createMediaSource(media)
        if (file.kind != Kind.VIDEO) return primary

        val children = mutableListOf(primary)
        val attached = mutableListOf<Entry>()
        fun attach(entry: Entry, isText: Boolean) {
            val uri = entry.uri ?: return
            if (entry.id in exclude || uri == file.uri || attached.any { it.uri == uri }) return
            val offsetUs = entry.offsetMs * 1000L
            val child = try {
                if (isText) text(entry, uri, offsetUs) ?: return
                else FilteringMediaSource(sound(entry, MediaItem.fromUri(uri), offsetUs), C.TRACK_TYPE_AUDIO)
            } catch (_: RuntimeException) {
                return // Optional companion cannot prevent preparing the movie.
            }
            child.addEventListener(handler, object : MediaSourceEventListener {
                override fun onLoadError(
                    windowIndex: Int, mediaPeriodId: MediaSource.MediaPeriodId?, loadEventInfo: LoadEventInfo,
                    mediaLoadData: MediaLoadData, error: IOException, wasCanceled: Boolean,
                ) {
                    // Media3 sets wasCanceled for terminal, non-retried load errors.
                    // A transient read that will be retried must not blacklist this source.
                    if (generation == token && wasCanceled) failedSidecar = entry
                }
            })
            children.add(child)
            attached.add(entry)
        }
        file.externalAudio.forEach { attach(it, false) }
        file.externalText.forEach { attach(it, true) }
        sidecars = attached
        // Never clip a film to the length of a shorter audio file or the final subtitle.
        return if (attached.isEmpty()) primary else MergingMediaSource(false, false, *children.toTypedArray())
    }

    private fun sound(entry: Entry, media: MediaItem, offsetUs: Long): MediaSource {
        // MediaStore may call ADTS "audio/mp4" or a container may have a .aac suffix.
        // Leave sniffing to the extractors instead of selecting a demuxer by extension.
        val defaults = DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true)
        val extractors = ExtractorsFactory {
            defaults.createExtractors().map<Extractor, Extractor> {
                SidecarExtractor(it, offsetUs, entry.size)
            }.toTypedArray()
        }
        return ProgressiveMediaSource.Factory(data, extractors).createMediaSource(media)
    }

    private fun text(entry: Entry, uri: Uri, offsetUs: Long): MediaSource? {
        val mime = when (entry.id.substringAfterLast('.', "").lowercase()) {
            "srt" -> MimeTypes.APPLICATION_SUBRIP
            "ass", "ssa" -> MimeTypes.TEXT_SSA
            "vtt" -> MimeTypes.TEXT_VTT
            else -> return null
        }
        val config = MediaItem.SubtitleConfiguration.Builder(uri).setMimeType(mime).build()
        val format = Format.Builder().setSampleMimeType(config.mimeType)
            .setLanguage(config.language).setLabel(config.label)
            .setSelectionFlags(config.selectionFlags).setRoleFlags(config.roleFlags).build()
        // Same parser as DefaultMediaSourceFactory, with a separate child to support an
        // independent offset, load errors and retry without the damaged subtitle file.
        val factory = ExtractorsFactory {
            val parser = DefaultSubtitleParserFactory().create(format)
            arrayOf(SidecarExtractor(SubtitleExtractor(parser, format), offsetUs))
        }
        return ProgressiveMediaSource.Factory(data, factory).createMediaSource(MediaItem.fromUri(config.uri))
    }
}
