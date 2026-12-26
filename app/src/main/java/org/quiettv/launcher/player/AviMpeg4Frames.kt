package org.quiettv.launcher.player

import android.content.Context
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Handler
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import java.nio.ByteBuffer

/** Decide after Media3 has selected and initialized a codec, including decoder fallback. */
@androidx.annotation.OptIn(UnstableApi::class)
internal open class QuietRenderers(context: Context) : DefaultRenderersFactory(context) {
    var localVideo = false
    val vp6Retry = Vp6Retry()
    val videoRetry = SoftwareVideoRetry()

    init {
        // Try the platform's other eligible codecs before allowing an extension renderer.
        setEnableDecoderFallback(true)
    }

    override fun buildVideoRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        eventHandler: Handler,
        eventListener: VideoRendererEventListener,
        allowedVideoJoiningTimeMs: Long,
        out: ArrayList<Renderer>,
    ) {
        // The format is known in the renderer, whereas a global MediaCodecSelector
        // sees only the MIME type. Keep optional Media3 extensions in their original order.
        val selector = vp6Retry.selector(mediaCodecSelector)
        val start = out.size
        super.buildVideoRenderers(
            context, extensionRendererMode, selector, enableDecoderFallback,
            eventHandler, eventListener, allowedVideoJoiningTimeMs, out,
        )
        val index = (start until out.size).firstOrNull { out[it].javaClass == MediaCodecVideoRenderer::class.java }
        if (index != null) {
            out[index] = FormatAwareVideoRenderer(
                MediaCodecVideoRenderer.Builder(context)
                    .setCodecAdapterFactory(getCodecAdapterFactory())
                    .setMediaCodecSelector(selector)
                    .setEnableDecoderFallback(enableDecoderFallback)
                    .setAllowedJoiningTimeMs(allowedVideoJoiningTimeMs)
                    .setEventHandler(eventHandler)
                    .setEventListener(eventListener)
                    .setMaxDroppedFramesToNotify(MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY),
                selector, videoRetry,
            )
        }
        if (extensionRendererMode != EXTENSION_RENDERER_MODE_OFF) {
            out.add(Vp6VideoRenderer(allowedVideoJoiningTimeMs, eventHandler, eventListener))
            out.add(LegacyVideoRenderer(allowedVideoJoiningTimeMs, eventHandler, eventListener, localVideo))
        }
    }

    override fun getCodecAdapterFactory(): MediaCodecAdapter.Factory {
        val factory = super.getCodecAdapterFactory()
        return MediaCodecAdapter.Factory { config ->
            val codec = factory.createAdapter(config)
            val info = config.codecInfo
            val hardware = info.hardwareAccelerated && !info.softwareOnly
            val avc = hardware && info.name == "c2.amlogic.avc.decoder" &&
                config.format.containerMimeType == MimeTypes.VIDEO_AVI &&
                config.format.sampleMimeType == MimeTypes.VIDEO_H264 &&
                config.format.width in 1..1024 && config.format.height in 1..576
            if ((AviMpeg4Frames.applies(config.format, hardware) || avc) &&
                config.crypto == null && !info.secure &&
                !config.mediaFormat.containsKey(MediaFormat.KEY_AUDIO_SESSION_ID)
            ) AviPictureAdapter(codec, avc) else codec
        }
    }
}

/**
 * One attempt per explicit open. Only the selector reads the decision from a separate
 * (playback) thread. No system-wide codec list or preference is ever modified.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class Vp6Retry {
    @Volatile private var enabled = false
    private var presented = false

    fun reset() {
        enabled = false
        presented = false
    }

    fun rendered() { presented = true }

    fun selector(platform: MediaCodecSelector) = MediaCodecSelector { mime, secure, tunnel ->
        // MappingTrackSelector queries this before consulting MediaCodecUtil's cached list.
        if (enabled && mime == FLV_VP6_MIME && !secure) emptyList()
        else platform.getDecoderInfos(mime, secure, tunnel)
    }

    fun request(
        type: Int, code: Int, renderer: String?, format: Format?, frames: Int,
        available: () -> Boolean,
    ): Boolean {
        if (enabled || presented || frames > 0 || type != ExoPlaybackException.TYPE_RENDERER ||
            code != PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
            renderer != "MediaCodecVideoRenderer" || format == null || format.sampleMimeType != FLV_VP6_MIME ||
            format.cryptoType != C.CRYPTO_TYPE_NONE || format.drmInitData != null ||
            format.width > 2048 || format.height > 2048 ||
            format.initializationData.singleOrNull()?.size != 1 || !available()) return false
        enabled = true
        return true
    }
}

/**
 * Leave the elementary stream, input timestamps and Media3 sample queues untouched.
 * On the playback thread, inspect the buffer already supplied to the renderer,
 * then forget it before ownership returns to MediaCodec.
 */
@androidx.annotation.OptIn(UnstableApi::class)
private class AviPictureAdapter(private val codec: MediaCodecAdapter, avc: Boolean) : MediaCodecAdapter by codec {
    private val frames = AviMpeg4Frames()
    private val order = if (avc) AviAvcFrames() else null

    private fun resetOrder() {
        order?.reset() ?: frames.reset()
    }

    private val inputs = mutableMapOf<Int, ByteBuffer>()

    override fun getInputBuffer(index: Int): ByteBuffer? {
        val buffer = codec.getInputBuffer(index)
        if (buffer != null) inputs[index] = buffer else inputs.remove(index)
        return buffer
    }

    override fun queueInputBuffer(index: Int, offset: Int, size: Int, presentationTimeUs: Long, flags: Int) {
        val buffer = inputs.remove(index)
        if (size > 0 && flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
            order?.queue(presentationTimeUs) ?: frames.queue(buffer, offset, size, presentationTimeUs)
        }
        codec.queueInputBuffer(index, offset, size, presentationTimeUs, flags)
    }

    override fun dequeueOutputBufferIndex(bufferInfo: MediaCodec.BufferInfo): Int {
        val index = codec.dequeueOutputBufferIndex(bufferInfo)
        if (index >= 0 && bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
            val end = bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
            // A surface-backed decoder may report a zero size for an actual picture.
            if (!end || bufferInfo.size > 0) {
                bufferInfo.presentationTimeUs = order?.output(bufferInfo.presentationTimeUs)
                    ?: frames.output(bufferInfo.presentationTimeUs)
            }
            if (end) resetOrder()
        }
        return index
    }

    override fun flush() {
        inputs.clear()
        resetOrder()
        codec.flush()
    }

    override fun release() {
        inputs.clear()
        resetOrder()
        codec.release()
    }

    override fun registerOnBufferAvailableListener(listener: MediaCodecAdapter.OnBufferAvailableListener) =
        codec.registerOnBufferAvailableListener(listener)
}

/**
 * AVI gives decoder-order timestamps. Some hardware displays B pictures before
 * their reference but returns each picture's original input timestamp. In that
 * case 0,2,3,1 must become 0,1,2,3. Other decoders already return 0,1,2,3.
 *
 * Only rotate a contiguous run of explicitly identified single B-VOPs when the
 * output actually overtakes a reference. Never interpolate a clock or blindly
 * consume one timestamp for every output: a decoder can drop a frame on seek.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class AviMpeg4Frames {
    private class Picture(val pts: Long, val type: Int)
    private val pending = ArrayDeque<Picture>()
    private var reference = NONE
    private var packed = false

    fun reset() {
        pending.clear()
        reference = NONE
        // A seek does not turn a packed stream into an unpacked stream.
    }

    fun queue(buffer: ByteBuffer?, offset: Int, size: Int, pts: Long) {
        if (packed) return
        val type = pictureType(buffer, offset, size)
        if (type == PACKED) {
            packed = true
            reset()
            return
        }
        if (pending.size >= MAX_PENDING || (pending.isNotEmpty() && pts <= pending.last().pts)) {
            reset()
        }
        if (pts >= 0) pending.addLast(Picture(pts, type))
    }

    fun output(pts: Long): Long {
        val first = pending.firstOrNull() ?: return pts
        if (pts == first.pts) {
            pending.removeFirst()
            reference = NONE
            return pts
        }
        if (reference != NONE && pts == reference) {
            // The delayed reference completes the permutation.
            pending.removeFirst()
            reference = NONE
            return first.pts
        }
        if (pending.size > 1 && pending[1].pts == pts && pending[1].type == B &&
            (first.type == I || first.type == P || reference != NONE)
        ) {
            if (reference == NONE) reference = first.pts
            pending.removeFirst()
            return first.pts
        }

        // A dropped input, unrecognized packet, or a codec's own timestamp.
        // Match again from the next intact picture, without carrying an offset.
        while (pending.isNotEmpty() && pending.first().pts <= pts) pending.removeFirst()
        reference = NONE
        return pts
    }

    private fun pictureType(buffer: ByteBuffer?, offset: Int, size: Int): Int {
        if (buffer == null || size !in 8..MAX_PICTURE || offset < 0 || offset > buffer.limit() - size) {
            return UNKNOWN
        }
        val end = offset + size
        var word = -1
        var start = -1
        for (i in offset until end) {
            word = (word shl 8) or (buffer.get(i).toInt() and 255)
            if (word == VOP) {
                if (start >= 0) return PACKED
                start = i + 1
            }
        }
        // Ignore missing headers and short N-VOP placeholders.
        if (start < 0 || end - start < 4) return UNKNOWN
        return (buffer.get(start).toInt() and 255) ushr 6
    }

    companion object {
        private const val VOP = 0x000001b6
        private const val I = 0
        private const val P = 1
        private const val B = 2
        private const val UNKNOWN = -1
        private const val PACKED = -2
        private const val NONE = Long.MIN_VALUE
        private const val MAX_PENDING = 64
        private const val MAX_PICTURE = 4 * 1024 * 1024

        fun applies(format: Format, hardware: Boolean) = hardware &&
            format.containerMimeType == MimeTypes.VIDEO_AVI && format.sampleMimeType == MimeTypes.VIDEO_MP4V
    }
}
