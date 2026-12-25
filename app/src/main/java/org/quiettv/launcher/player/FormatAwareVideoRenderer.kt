package org.quiettv.launcher.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer

@androidx.annotation.OptIn(UnstableApi::class)
internal class FormatAwareVideoRenderer(builder: Builder) : MediaCodecVideoRenderer(builder) {
    override fun getDecoderInfos(
        mediaCodecSelector: MediaCodecSelector,
        format: Format,
        requiresSecureDecoder: Boolean,
    ): List<MediaCodecInfo> {
        val standard = super.getDecoderInfos(mediaCodecSelector, format, requiresSecureDecoder)
        if (requiresSecureDecoder || format.cryptoType != C.CRYPTO_TYPE_NONE || format.drmInitData != null ||
            format.sampleMimeType != MimeTypes.VIDEO_H264 || standard.firstOrNull()?.secure != false
        ) return standard
        return SlowAvc.order(
            standard, standard.first().name, format.width, format.height, format.frameRate,
        ) { decoder ->
            decoder.softwareOnly && !decoder.secure && !decoder.tunneling &&
                runCatching { decoder.isFormatSupported(format) }.getOrDefault(false)
        }
    }
}

/**
 * This Codec2 implementation can silently lose whole runs of low-rate AVC pictures.
 * Keep acceleration for ordinary frame rates and larger streams. Only move a usable
 * software candidate to the front, retaining every decoder for initialization fallback.
 */
internal object SlowAvc {
    inline fun <T> order(
        candidates: List<T>, firstName: String, width: Int, height: Int, frameRate: Float,
        usableSoftware: (T) -> Boolean,
    ): List<T> {
        if (candidates.size < 2 || firstName != "c2.amlogic.avc.decoder" ||
            width !in 1..720 || height !in 1..576 || frameRate !in 1f..21f
        ) return candidates
        val index = candidates.indexOfFirst(usableSoftware)
        if (index <= 0) return candidates
        return candidates.toMutableList().apply { add(0, removeAt(index)) }
    }
}
