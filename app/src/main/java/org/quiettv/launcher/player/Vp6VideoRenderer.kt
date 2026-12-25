package org.quiettv.launcher.player

import android.os.Handler
import android.view.Surface
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.CryptoConfig
import androidx.media3.decoder.DecoderException
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.decoder.SimpleDecoder
import androidx.media3.decoder.VideoDecoderOutputBuffer
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.video.DecoderVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener

private const val MIME_VP6F = "video/x-vnd.on2.vp6f"
private const val MAX_FRAME_SIDE = 2048
private const val MAX_PACKET = 4 * 1024 * 1024

/** One VP6F packet per FLV sample. Media3 schedules the output against the normal playback clock. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class Vp6VideoRenderer(joinMs: Long, handler: Handler, listener: VideoRendererEventListener) :
    DecoderVideoRenderer(joinMs, handler, listener, DefaultRenderersFactory.MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY) {

    override fun getName() = "QuietVp6VideoRenderer"

    override fun supportsFormat(format: Format): Int = RendererCapabilities.create(
        when {
            format.sampleMimeType != MIME_VP6F -> C.FORMAT_UNSUPPORTED_TYPE
            format.cryptoType != C.CRYPTO_TYPE_NONE || format.drmInitData != null -> C.FORMAT_UNSUPPORTED_DRM
            format.width > MAX_FRAME_SIDE || format.height > MAX_FRAME_SIDE -> C.FORMAT_EXCEEDS_CAPABILITIES
            crop(format) == null || !Vp6Native.available -> C.FORMAT_UNSUPPORTED_SUBTYPE
            else -> C.FORMAT_HANDLED
        },
    )

    private fun crop(format: Format): Int? =
        format.initializationData.singleOrNull()?.singleOrNull()?.toInt()?.and(255)

    override fun createDecoder(format: Format, cryptoConfig: CryptoConfig?): Vp6Decoder {
        if (cryptoConfig != null || format.sampleMimeType != MIME_VP6F || !Vp6Native.available) {
            throw DecoderException("Unsupported VP6F input")
        }
        return Vp6Decoder(crop(format) ?: throw DecoderException("Missing VP6F configuration"))
    }

    // Only private frames for a Surface are produced. This also covers frames decoded before
    // PlayerView supplies its Surface. DecoderVideoRenderer handles late or absent outputs.
    override fun setDecoderOutputMode(outputMode: Int) = Unit

    override fun renderOutputBufferToSurface(outputBuffer: VideoDecoderOutputBuffer, surface: Surface) {
        try {
            if (!surface.isValid) return
            val frame = outputBuffer.decoderPrivate
            if (frame == 0L || (!Vp6Native.render(frame, surface) && surface.isValid)) {
                throw DecoderException("Unable to present VP6F frame")
            }
        } catch (error: LinkageError) {
            throw DecoderException("VP6F renderer unavailable", error)
        } finally {
            outputBuffer.release()
        }
    }
}

// Media3's Java constructor populates every slot before starting its decoder thread.
// Its Kotlin signature marks the array elements non-null even on input.
@Suppress("UNCHECKED_CAST")
private inline fun <reified T : Any> decoderPool(size: Int) = arrayOfNulls<T>(size) as Array<T>

@androidx.annotation.OptIn(UnstableApi::class)
internal class Vp6Decoder(private val crop: Int) :
    SimpleDecoder<DecoderInputBuffer, VideoDecoderOutputBuffer, DecoderException>(
        decoderPool<DecoderInputBuffer>(6), decoderPool<VideoDecoderOutputBuffer>(4),
    ) {
    private val dimensions = IntArray(2)
    private var context = 0L
    private var closed = false

    // SimpleDecoder.release stops the thread but need not return queued or currently held buffers.
    // Remember the fixed output pool independently so every AVFrame is released even on early exit.
    private val outputs = mutableSetOf<VideoDecoderOutputBuffer>()

    override fun getName() = "QuietFFmpegVP6F"

    override fun createInputBuffer() = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DIRECT)

    override fun createOutputBuffer() = VideoDecoderOutputBuffer(::releaseOutputBuffer)

    override fun createUnexpectedDecodeException(error: Throwable) = DecoderException("VP6F decode failed", error)

    @Synchronized
    override fun decode(
        inputBuffer: DecoderInputBuffer, outputBuffer: VideoDecoderOutputBuffer, reset: Boolean,
    ): DecoderException? {
        val data = inputBuffer.data
        if (closed || inputBuffer.isEncrypted || data == null || !data.isDirect || data.remaining() !in 1..MAX_PACKET) {
            return DecoderException("Invalid VP6F packet")
        }

        outputs.add(outputBuffer)
        try {
            // Create on the worker, only after receiving real data. Decode pre-roll on seek even
            // when SimpleDecoder has flagged this output for discard; VP6 needs its references.
            if (context == 0L) {
                val handle = Vp6Native.create(crop)
                if (handle == 0L) return DecoderException("Unable to initialize VP6F")
                context = handle
            } else if (reset) {
                Vp6Native.flush(context)
            }
            val frame = Vp6Native.decode(context, data, data.position(), data.remaining(), dimensions)
            if (frame == -1L) return DecoderException("VP6F packet rejected")
            if (frame == 0L) {
                outputBuffer.shouldBeSkipped = true
                return null
            }
            outputBuffer.decoderPrivate = frame
            if (dimensions[0] !in 1..MAX_FRAME_SIDE || dimensions[1] !in 1..MAX_FRAME_SIDE) {
                return DecoderException("Invalid VP6F dimensions")
            }
            outputBuffer.init(inputBuffer.timeUs, C.VIDEO_OUTPUT_MODE_SURFACE_YUV, null)
            outputBuffer.initForPrivateFrame(dimensions[0], dimensions[1])
            outputBuffer.format = inputBuffer.format
            return null
        } catch (error: LinkageError) {
            return DecoderException("VP6F decoder unavailable", error)
        }
    }

    private fun freeFrame(buffer: VideoDecoderOutputBuffer) = synchronized(buffer) {
        val frame = buffer.decoderPrivate
        buffer.decoderPrivate = 0
        if (frame != 0L) Vp6Native.release(frame)
    }

    override fun releaseOutputBuffer(outputBuffer: VideoDecoderOutputBuffer) {
        freeFrame(outputBuffer)
        super.releaseOutputBuffer(outputBuffer)
    }

    override fun release() {
        super.release()
        // SimpleDecoder's join can end early if interrupted. Serialize destruction with JNI decode.
        synchronized(this) {
            closed = true
            outputs.forEach(::freeFrame)
            outputs.clear()
            if (context != 0L) Vp6Native.destroy(context)
            context = 0L
        }
    }
}
