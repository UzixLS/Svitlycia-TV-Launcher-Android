package org.quiettv.launcher.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import org.junit.Assert.*
import org.junit.Test

/** The real retry gate and selector, with no platform decoder or native library required. */
@androidx.annotation.OptIn(UnstableApi::class)
class Vp6RetryTest {
    private val format = Format.Builder().setSampleMimeType(FLV_VP6_MIME)
        .setInitializationData(listOf(byteArrayOf(0))).setWidth(320).setHeight(240).build()
    private val retry = Vp6Retry()
    private var nativeChecks = 0

    private fun request(
        type: Int = ExoPlaybackException.TYPE_RENDERER,
        code: Int = PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        renderer: String? = "MediaCodecVideoRenderer",
        video: Format? = format,
        frames: Int = 0,
        available: Boolean = true,
    ) = retry.request(type, code, renderer, video, frames) {
        nativeChecks++
        available
    }

    @Test fun sameSelectorFallsBackOnceOnlyForUnencryptedVp6AndResetsOnNextOpen() {
        val system = mutableListOf<String>()
        val selector = retry.selector(MediaCodecSelector { mime, _, _ ->
            system += mime
            emptyList()
        })
        selector.getDecoderInfos(FLV_VP6_MIME, false, false)
        assertEquals(listOf(FLV_VP6_MIME), system)
        assertTrue(request())
        assertFalse(request())
        assertEquals(1, nativeChecks)
        selector.getDecoderInfos(FLV_VP6_MIME, false, false)
        selector.getDecoderInfos(FLV_VP6_MIME, false, true)
        assertEquals(1, system.size)
        selector.getDecoderInfos(MimeTypes.VIDEO_H264, false, false)
        selector.getDecoderInfos(FLV_VP6_MIME, true, false)
        assertEquals(listOf(FLV_VP6_MIME, MimeTypes.VIDEO_H264, FLV_VP6_MIME), system)
        retry.reset()
        selector.getDecoderInfos(FLV_VP6_MIME, false, false)
        assertEquals(4, system.size)
        assertTrue(request())
    }

    @Test fun noRetryAfterFirstFrameEvenIfCountersHaveAlreadyBeenReleased() {
        assertFalse(request(frames = 1))
        retry.rendered()
        assertFalse(request())
        assertEquals(0, nativeChecks)
        retry.reset()
        assertTrue(request())
    }

    @Test fun neverRepurposesNetworkDrmSourceAudioOrOrdinaryDecodeErrors() {
        assertFalse(request(type = ExoPlaybackException.TYPE_SOURCE))
        assertFalse(request(type = ExoPlaybackException.TYPE_UNEXPECTED))
        assertFalse(request(code = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
        assertFalse(request(code = PlaybackException.ERROR_CODE_DECODING_FAILED))
        assertFalse(request(code = PlaybackException.ERROR_CODE_DRM_SYSTEM_ERROR))
        assertFalse(request(renderer = "MediaCodecAudioRenderer"))
        assertFalse(request(renderer = "QuietVp6VideoRenderer"))
        assertFalse(request(video = null))
        assertFalse(request(video = format.buildUpon().setSampleMimeType(MimeTypes.VIDEO_H264).build()))
        assertFalse(request(video = format.buildUpon().setCryptoType(C.CRYPTO_TYPE_FRAMEWORK).build()))
        assertFalse(request(video = format.buildUpon().setInitializationData(emptyList()).build()))
        assertFalse(request(video = format.buildUpon().setWidth(4096).build()))
        assertEquals(0, nativeChecks)
        assertFalse(request(available = false))
        assertEquals(1, nativeChecks)
    }
}
