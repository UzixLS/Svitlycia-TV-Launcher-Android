package org.quiettv.launcher.player

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import org.json.JSONObject

/** Optional diagnostics for Matroska files without a usable timeline. No media or names are logged. */
@androidx.annotation.OptIn(UnstableApi::class)
internal fun inspectSeek(resolver: ContentResolver, uri: Uri): JSONObject {
    val result = JSONObject()
    val parser = object : MatroskaExtractor(DefaultSubtitleParserFactory(), 0) {
        var cues = 0
        override fun startMasterElement(id: Int, position: Long, size: Long) {
            when (id) {
                0x18538067 -> result.put("segment", position).put("segmentLength", size)
                0x114D9B74 -> result.put("head", position)
                0x1C53BB6B -> result.put("cuesOffset", position)
                0x1F43B675 -> result.put("cluster", position)
                0xBB -> cues++
            }
            super.startMasterElement(id, position, size)
        }
    }
    try {
        parser.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int) = DiscardingTrackOutput()
            override fun endTracks() = Unit
            override fun seekMap(seekMap: SeekMap) {
                result.put("map", seekMap.javaClass.simpleName)
                    .put("canSeek", seekMap.isSeekable).put("cues", parser.cues)
            }
        })
        val file = requireNotNull(resolver.openFileDescriptor(uri, "r"))
        ParcelFileDescriptor.AutoCloseInputStream(file).use { stream ->
            val total = stream.channel.size()
            fun at(position: Long): DefaultExtractorInput {
                stream.channel.position(position)
                return DefaultExtractorInput(stream::read, position, total)
            }
            var input = at(0L)
            val requested = PositionHolder()
            var seeks = 0
            for (step in 0 until 500) {
                val status = parser.read(input, requested)
                if (result.has("map") || status == Extractor.RESULT_END_OF_INPUT) break
                if (status == Extractor.RESULT_SEEK) {
                    if (++seeks > 4 || requested.position !in 0 until total) break
                    result.put("target", requested.position)
                    input = at(requested.position)
                }
            }
        }
    } catch (error: Exception) {
        result.put("exception",error.javaClass.simpleName)
    } finally { parser.release() }
    return result
}
