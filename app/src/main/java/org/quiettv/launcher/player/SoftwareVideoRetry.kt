package org.quiettv.launcher.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.mediacodec.MediaCodecDecoderException
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil

/** One software retry per open. Codec queries stay on the playback thread. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class SoftwareVideoRetry(
    private val supports: (MediaCodecInfo, Format) -> Boolean = MediaCodecInfo::isFormatSupported,
) {
    @Volatile var active = false
        private set
    @Volatile private var running: Format? = null
    @Volatile private var failure: Failure? = null
    private class Failure(val format: Format, val cause: Exception)

    // Playback-thread state follows the codec lifetime, even across a flush
    // or an adaptive transition to a clear sample within an encrypted session.
    private var usesCrypto = false
    private var softwareMode = false

    fun initialized(hasCrypto: Boolean) {
        usesCrypto = hasCrypto
        softwareMode = active
    }

    fun mustReselect(info: MediaCodecInfo): Boolean {
        val software = active
        // A hardware initialization already in flight can finish after the switch.
        return softwareMode != software || software && (usesCrypto || !isSoftware(info))
    }

    fun reset() {
        running = null
        failure = null
        active = false
    }

    private fun eligible(format: Format): Boolean =
        format.cryptoType == C.CRYPTO_TYPE_NONE && format.drmInitData == null &&
            MimeTypes.isVideo(format.sampleMimeType) && format.sampleMimeType != FLV_VP6_MIME &&
            legacyVideoCodec(format.sampleMimeType) == 0

    // PREFER_SOFTWARE still returns hardware codecs. Restrict both track mapping and
    // actual initialization, including every alternative MIME that Media3 may query.
    fun selector(platform: MediaCodecSelector, format: Format): MediaCodecSelector =
        if (active) softwareOnly(platform, format) else platform

    private fun isSoftware(info: MediaCodecInfo) =
        info.softwareOnly && !info.hardwareAccelerated && !info.secure

    private fun softwareOnly(platform: MediaCodecSelector, format: Format) =
        MediaCodecSelector { mime, secure, tunnel ->
            if (secure || tunnel || !eligible(format)) emptyList()
            else platform.getDecoderInfos(mime, false, false).filter { info ->
                isSoftware(info) &&
                    try {
                        supports(info, format)
                    } catch (_: Exception) {
                        false
                    }
            }
        }

    /** A tunneling-capable decoder can be used in a normal, non-tunneled session. */
    fun selected(platform: MediaCodecSelector, info: MediaCodecInfo?, format: Format?, tunneling: Boolean) {
        failure = null
        if (active || info == null || !info.hardwareAccelerated || info.softwareOnly || info.secure ||
            tunneling || usesCrypto || format == null || !eligible(format)
        ) {
            running = null
            return
        }
        if (format === running) return
        running = null
        val software = softwareOnly(platform, format)
        try {
            if (MediaCodecUtil.getDecoderInfosSoftMatch(software, format, false, false).isNotEmpty()) {
                running = format
            }
        } catch (_: Exception) {
            // A failed capability probe must never prevent ordinary playback.
        }
    }

    fun released() {
        running = null
        usesCrypto = false
    }

    // Media3 may release a recoverable codec before constructing the final exception,
    // leaving its codecInfo null. Match the precise original error across that release.
    fun codecError(cause: Exception) {
        failure = running?.let { Failure(it, cause) }
    }

    fun request(error: ExoPlaybackException): Boolean {
        val codec = error.cause as? MediaCodecDecoderException ?: return false
        return request(error.type, error.errorCode, error.rendererName, error.rendererFormat, codec.cause)
    }

    internal fun request(type: Int, code: Int, renderer: String?, format: Format?, cause: Throwable?): Boolean {
        val observed = failure ?: return false
        if (type != ExoPlaybackException.TYPE_RENDERER || renderer != "MediaCodecVideoRenderer" ||
            code != PlaybackException.ERROR_CODE_DECODING_FAILED &&
            code != PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED ||
            cause !== observed.cause || format != observed.format
        ) return false
        return enable()
    }

    fun requestStall(format: Format): Boolean = format == running && enable()

    private fun enable(): Boolean {
        if (active) return false
        active = true
        running = null
        failure = null
        return true
    }
}
