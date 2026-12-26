package org.quiettv.launcher.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import org.junit.Assert.*
import org.junit.Test

@androidx.annotation.OptIn(UnstableApi::class)
class SoftwareVideoRetryTest {
    private val video = Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264)
        .setWidth(1280).setHeight(720).build()
    private fun codec(name: String, hw: Boolean, sw: Boolean, secure: Boolean = false) =
        MediaCodecInfo.newInstance(name, "video/avc", "video/avc", null, hw, sw, false, false, secure)
    private val hardware = codec("fast", true, false)
    private val software = codec("compatible", false, true)
    private val platform = MediaCodecSelector { _, _, _ ->
        listOf(hardware, codec("unknown", false, false), codec("ambiguous", true, true),
            codec("secure", false, true, true), codec("broken", false, true),
            codec("unsupported", false, true), software)
    }
    private val retry = SoftwareVideoRetry { info, format ->
        if (info.name == "broken") throw IllegalArgumentException()
        info === software && format.width <= 1280
    }
    private val error = IllegalStateException()

    private fun request(
        type: Int = ExoPlaybackException.TYPE_RENDERER, code: Int = PlaybackException.ERROR_CODE_DECODING_FAILED,
        renderer: String = "MediaCodecVideoRenderer", format: Format? = video, cause: Throwable = error,
    ) = retry.request(type, code, renderer, format, cause)

    @Test fun hardwareFailureSurvivesReleaseAndRestrictsMappingAndInitializationUntilNextOpen() {
        assertSame(platform, retry.selector(platform, video))
        retry.selected(platform, hardware, video, false)
        retry.codecError(error)
        retry.released()
        assertFalse(retry.requestStall(video))
        assertTrue(request())
        assertTrue(retry.active)
        assertFalse(request())
        val selector = retry.selector(platform, video)
        assertEquals(listOf(software), selector.getDecoderInfos("video/avc", false, false))
        assertTrue(selector.getDecoderInfos("video/avc", true, false).isEmpty())
        assertTrue(selector.getDecoderInfos("video/avc", false, true).isEmpty())
        val larger = video.buildUpon().setWidth(3840).build()
        assertTrue(retry.selector(platform, larger).getDecoderInfos("video/avc", false, false).isEmpty())
        retry.reset()
        assertSame(platform, retry.selector(platform, video))
        assertFalse(request())
        retry.selected(platform, hardware, video, false)
        assertTrue(retry.requestStall(video))
        assertFalse(retry.requestStall(video))
    }

    @Test fun onlyTheSameRuntimeDecoderErrorCanConsumeTheSingleAttempt() {
        retry.selected(platform, hardware, video, false)
        assertFalse(request())
        retry.codecError(error)
        assertFalse(request(type = ExoPlaybackException.TYPE_SOURCE))
        assertFalse(request(code = PlaybackException.ERROR_CODE_DECODER_INIT_FAILED))
        assertFalse(request(code = PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED))
        assertFalse(request(renderer = "MediaCodecAudioRenderer"))
        assertFalse(request(renderer = "QuietLegacyVideoRenderer"))
        assertFalse(request(format = null))
        assertFalse(request(cause = IllegalStateException()))
        assertFalse(request(format = video.buildUpon().setWidth(480).build()))
        assertTrue(request(code = PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED))
        assertFalse(retry.requestStall(video))
    }

    @Test fun noRetryForSoftwareOrUnverifiedHardwareAndNoDowngradeOfProtectedPlayback() {
        for (info in listOf(software, null, codec("unknown", false, false), codec("secure", true, false, true))) {
            retry.selected(platform, info, video, false)
            retry.codecError(error)
            assertFalse(request())
            assertFalse(retry.requestStall(video))
        }
        retry.selected(platform, hardware, video, true)
        assertFalse(retry.requestStall(video))
        for (format in listOf(
            video.buildUpon().setCryptoType(C.CRYPTO_TYPE_FRAMEWORK).build(),
            video.buildUpon().setSampleMimeType(FLV_VP6_MIME).build(),
            video.buildUpon().setSampleMimeType("video/x-qt-wmv3").build(),
            video.buildUpon().setSampleMimeType(MimeTypes.AUDIO_AAC).build(),
            video.buildUpon().setWidth(4096).build(),
        )) {
            retry.selected(platform, hardware, format, false)
            retry.codecError(error)
            assertFalse(request(format = format))
            assertFalse(retry.requestStall(format))
        }
    }

    @Test fun anUnavailableDecoderOrAdaptiveChangeDiscardsTheOldOffer() {
        for (source in listOf(
            MediaCodecSelector { _, _, _ -> listOf(hardware) },
            MediaCodecSelector { _, _, _ -> throw IllegalStateException() },
        )) {
            retry.selected(source, hardware, video, false)
            assertFalse(retry.requestStall(video))
        }
        retry.selected(platform, hardware, video, false)
        val next = video.buildUpon().setWidth(1920).build()
        assertFalse(retry.requestStall(next))
        retry.selected(platform, hardware, next, false)
        assertFalse(retry.requestStall(video))
        assertFalse(retry.requestStall(next))
    }

    @Test fun clearSamplesOnACryptoCodecAreIneligibleUntilTheCodecIsReleased() {
        retry.initialized(hasCrypto = true)
        retry.selected(platform, hardware, video.buildUpon().setCryptoType(C.CRYPTO_TYPE_FRAMEWORK).build(), false)
        retry.selected(platform, hardware, video, false)
        retry.codecError(error)
        assertFalse(request())
        assertFalse(retry.requestStall(video))
        retry.released()
        retry.initialized(hasCrypto = false)
        retry.selected(platform, hardware, video, false)
        assertTrue(retry.requestStall(video))
    }

    @Test fun switchingModeCannotRetainHardwareThatCompletedInitializationLate() {
        retry.initialized(hasCrypto = false)
        assertFalse(retry.mustReselect(hardware))
        retry.selected(platform, hardware, video, false)
        assertTrue(retry.requestStall(video))
        assertTrue(retry.mustReselect(hardware))
        retry.initialized(hasCrypto = false)
        assertTrue(retry.mustReselect(hardware))
        assertFalse(retry.mustReselect(software))
        retry.reset()
        assertTrue(retry.mustReselect(software))
    }
}
