package org.quiettv.launcher.player

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ForwardingTrackOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import org.json.JSONArray
import org.json.JSONObject

/** Check whether a late seek targets time beyond a track's last packet. No payload is recorded. */
@androidx.annotation.OptIn(UnstableApi::class)
internal fun inspectTail(resolver: ContentResolver, uri: Uri): JSONObject {
    val result = JSONObject()
    val parser = MatroskaExtractor(DefaultSubtitleParserFactory(), 0)
    val samples = linkedMapOf<Int, JSONObject>()
    var index: SeekMap? = null
    var collect = false
    try {
        parser.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput {
                val row = JSONObject().put("id", id).put("type", type)
                if (type in listOf(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_AUDIO)) samples[id] = row
                return object : ForwardingTrackOutput(DiscardingTrackOutput()) {
                    override fun sampleMetadata(
                        timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?,
                    ) {
                        if (!collect || timeUs < 0 || !samples.containsKey(id)) return
                        row.put("lastUs", maxOf(timeUs, row.optLong("lastUs", -1)))
                        row.put("samples", row.optInt("samples", 0) + 1)
                    }
                }
            }
            override fun endTracks() = Unit
            override fun seekMap(seekMap: SeekMap) { index = seekMap }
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
            for (step in 0 until 500) {
                val status = parser.read(input, requested)
                if (index != null || status == Extractor.RESULT_END_OF_INPUT) break
                if (status == Extractor.RESULT_SEEK) input = at(requested.position)
            }
            val timeline = requireNotNull(index)
            val end = timeline.durationUs
            require(end > 0)
            val target = (end - 60_000_000L).coerceAtLeast(0)
            val start = if (timeline.isSeekable) timeline.getSeekPoints(target).first.position
            else requireNotNull(MatroskaClusters.open(stream.channel, end)).floor(stream.channel, target).position
            result.put("start", start).put("durationUs", end)
            require(total - start in 1..128_000_000L)
            input = at(start)
            parser.seek(start, target)
            collect = true
            for (step in 0 until 100_000) {
                when (parser.read(input, requested)) {
                    Extractor.RESULT_END_OF_INPUT -> {
                        result.put("eof", true)
                        break
                    }
                    Extractor.RESULT_SEEK -> break
                }
            }
            result.put("samples", JSONArray(samples.values.toList()))
        }
    } catch (error: Exception) {
        result.put("exception",error.javaClass.simpleName)
    } finally { parser.release() }
    return result
}
