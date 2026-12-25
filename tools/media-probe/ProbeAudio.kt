package org.quiettv.launcher.player

import android.content.Context
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicLong

@androidx.annotation.OptIn(UnstableApi::class)
internal class ProbeRenderers(context: Context): QuietRenderers(context) {
    init { localVideo = true }
    val pcmBlocks = AtomicLong()
    val pcmBytes = AtomicLong()
    val pcmTimeUs = AtomicLong(C.TIME_UNSET)
    val firstPcmMs = AtomicLong()
    val pcmRate = AtomicLong()
    val pcmChannels = AtomicLong()

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean,
    ): AudioSink = DiscardPcmSink(context, this)
}

/**
 * Keep the usual MediaCodec audio renderer and its real decoder. Never advertise passthrough
 * or offload. Only settings and listener plumbing use the delegate, which is never configured
 * with media and never sees a decoded buffer. Emulate an audio clock to exercise A/V timing.
 */
@androidx.annotation.OptIn(UnstableApi::class)
private class DiscardPcmSink(
    context: Context,
    private val stats: ProbeRenderers,
) : ForwardingAudioSink(DefaultAudioSink.Builder(context).build()) {
    private var playing = false
    private var ended = false
    private var baseUs = C.TIME_UNSET
    private var startedUs = 0L
    private var lastUs = C.TIME_UNSET
    private fun nowUs() = SystemClock.elapsedRealtimeNanos() / 1000

    override fun supportsFormat(format: Format) = format.sampleMimeType == MimeTypes.AUDIO_RAW

    override fun getFormatSupport(format: Format) = if (supportsFormat(format)) {
        AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
    } else {
        AudioSink.SINK_FORMAT_UNSUPPORTED
    }

    override fun getFormatOffloadSupport(format: Format) = AudioOffloadSupport.DEFAULT_UNSUPPORTED

    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        check(supportsFormat(inputFormat))
        stats.pcmRate.set(inputFormat.sampleRate.toLong())
        stats.pcmChannels.set(inputFormat.channelCount.toLong())
        flush()
    }

    override fun handleDiscontinuity() = flush()

    override fun play() {
        if (!playing) startedUs = nowUs()
        playing = true
    }

    override fun pause() {
        if (playing && baseUs != C.TIME_UNSET) baseUs = getCurrentPositionUs(false)
        playing = false
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long = when {
        baseUs == C.TIME_UNSET -> AudioSink.CURRENT_POSITION_NOT_SET
        !playing -> baseUs
        else -> baseUs + nowUs() - startedUs
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        if (baseUs == C.TIME_UNSET) {
            baseUs = presentationTimeUs
            startedUs = nowUs()
        }
        // Exert back pressure instead of draining the entire audio track ahead of the video.
        if (presentationTimeUs > getCurrentPositionUs(false) + 120_000L) return false
        if (buffer.hasRemaining()) {
            stats.firstPcmMs.compareAndSet(0L, SystemClock.elapsedRealtime())
            stats.pcmBlocks.incrementAndGet()
            stats.pcmBytes.addAndGet(buffer.remaining().toLong())
            buffer.position(buffer.limit())
            lastUs = presentationTimeUs
            stats.pcmTimeUs.set(presentationTimeUs)
        }
        return true
    }

    override fun playToEndOfStream() { ended = true }
    override fun hasPendingData() = lastUs != C.TIME_UNSET && lastUs > getCurrentPositionUs(false)
    override fun isEnded() = ended && !hasPendingData()

    override fun flush() {
        baseUs = C.TIME_UNSET
        lastUs = C.TIME_UNSET
        ended = false
    }

    override fun reset() {
        playing = false
        flush()
        super.reset()
    }
}
