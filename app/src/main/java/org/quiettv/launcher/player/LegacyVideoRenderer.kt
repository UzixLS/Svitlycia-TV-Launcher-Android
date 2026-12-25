package org.quiettv.launcher.player

import android.os.Handler
import android.view.Surface
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.CryptoConfig
import androidx.media3.decoder.Decoder
import androidx.media3.decoder.DecoderException
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.decoder.VideoDecoderOutputBuffer
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.video.DecoderVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import java.util.ArrayDeque

private const val SIDE = 2048
private const val MAX_PACKET_BYTES = 4 * 1024 * 1024
private const val MAX_CONFIG = 64 * 1024

@androidx.annotation.OptIn(UnstableApi::class)
internal class LegacyVideoRenderer(
    joinMs: Long, handler: Handler, listener: VideoRendererEventListener, private val localVideo: Boolean,
) :
    DecoderVideoRenderer(joinMs, handler, listener, DefaultRenderersFactory.MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY) {

    override fun getName() = "QuietLegacyVideoRenderer"

    private fun support(format: Format) = when {
        legacyVideoCodec(format.sampleMimeType) == 0 &&
            !(localVideo && High10Avc.accepts(format.sampleMimeType, format.initializationData)) ->
            C.FORMAT_UNSUPPORTED_TYPE
        format.cryptoType != C.CRYPTO_TYPE_NONE || format.drmInitData != null -> C.FORMAT_UNSUPPORTED_DRM
        format.width !in 1..SIDE || format.height !in 1..SIDE -> C.FORMAT_UNSUPPORTED_SUBTYPE
        format.initializationData.size > 1 && format.sampleMimeType != "video/avc" ||
            format.initializationData.any { it.size > MAX_CONFIG } ||
            !Vp6Native.available -> C.FORMAT_UNSUPPORTED_SUBTYPE
        else -> C.FORMAT_HANDLED
    }

    override fun supportsFormat(format: Format): Int = RendererCapabilities.create(support(format))

    override fun createDecoder(format: Format, cryptoConfig: CryptoConfig?):
        Decoder<DecoderInputBuffer, VideoDecoderOutputBuffer, DecoderException> {
        if (cryptoConfig != null || support(format) != C.FORMAT_HANDLED) {
            throw DecoderException("Unsupported legacy video")
        }
        return LegacyVideoDecoder(format)
    }

    override fun setDecoderOutputMode(outputMode: Int) = Unit

    override fun renderOutputBufferToSurface(outputBuffer: VideoDecoderOutputBuffer, surface: Surface) {
        try {
            if (!surface.isValid) return
            val frame = outputBuffer.decoderPrivate
            if (frame == 0L || !Vp6Native.render(frame, surface) && surface.isValid) {
                throw DecoderException("Unable to present video frame")
            }
        } catch (error: LinkageError) {
            throw DecoderException("Video renderer unavailable", error)
        } finally {
            outputBuffer.release()
        }
    }
}

/**
 * SimpleDecoder assumes one output per input and bypasses decode() on EOS.
 * These codecs can instead delay a reference picture until the next packet
 * or EOS. A single worker owns AVCodecContext and drains before publishing EOS.
 */
@androidx.annotation.OptIn(UnstableApi::class)
private class LegacyVideoDecoder(private val format: Format) :
    Decoder<DecoderInputBuffer, VideoDecoderOutputBuffer, DecoderException> {

    private val lock = Object()
    private val inputs = ArrayDeque<DecoderInputBuffer>().apply {
        repeat(5) { add(DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DIRECT)) }
    }
    private val packets = ArrayDeque<DecoderInputBuffer>()
    private val ready = ArrayDeque<VideoDecoderOutputBuffer>()
    private val held = mutableSetOf<VideoDecoderOutputBuffer>()
    private var input: DecoderInputBuffer? = null
    private var startUs = Long.MIN_VALUE
    private var skipped = 0
    private var generation = 0L
    private var closed = false
    private var error: DecoderException? = null

    // Worker only. A changed generation always starts at a fresh reference picture.
    private val info = LongArray(3)
    private var context = 0L
    private var epoch = -1L
    private var timing = LegacyVideoTiming()
    private val worker = Thread(::consume, "QuietTV.LegacyVideo").apply { start() }

    private val avc = format.sampleMimeType == "video/avc"
    override fun getName() = if (avc) "QuietFFmpeg-high10" else
        "QuietFFmpeg-" + format.sampleMimeType?.substringAfterLast('-')

    override fun setOutputStartTimeUs(outputStartTimeUs: Long) {
        synchronized(lock) { startUs = outputStartTimeUs }
    }

    override fun dequeueInputBuffer(): DecoderInputBuffer? = synchronized(lock) {
        error?.let { throw it }
        check(!closed && input == null)
        inputs.pollFirst()?.also { input = it }
    }

    override fun queueInputBuffer(inputBuffer: DecoderInputBuffer) {
        synchronized(lock) {
            error?.let { throw it }
            check(!closed && input === inputBuffer)
            input = null
            packets.addLast(inputBuffer)
            lock.notifyAll()
        }
    }

    override fun dequeueOutputBuffer(): VideoDecoderOutputBuffer? = synchronized(lock) {
        error?.let { throw it }
        ready.pollFirst()
    }

    override fun flush() {
        synchronized(lock) {
            generation++
            startUs = Long.MIN_VALUE
            skipped = 0
            input?.let(::recycle)
            input = null
            while (packets.isNotEmpty()) recycle(packets.removeFirst())
            while (ready.isNotEmpty()) ready.removeFirst().release()
            lock.notifyAll()
        }
    }

    override fun release() {
        synchronized(lock) {
            closed = true
            flush()
            // The renderer can retain the final EOS or an unpresented picture.
            held.toList().forEach { it.release() }
        }
        try {
            worker.join()
        } catch (_: InterruptedException) {
            // The worker still owns and will release its native context.
            Thread.currentThread().interrupt()
        }
    }

    private fun recycle(buffer: DecoderInputBuffer) {
        buffer.clear()
        inputs.addLast(buffer)
    }

    private fun releaseFrame(output: VideoDecoderOutputBuffer) {
        synchronized(lock) {
            held.remove(output)
            val handle = output.decoderPrivate
            output.decoderPrivate = 0L
            if (handle != 0L) Vp6Native.release(handle)
            lock.notifyAll()
        }
    }

    private fun consume() {
        try {
            while (true) {
                val packet: DecoderInputBuffer
                val version: Long
                synchronized(lock) {
                    while (!closed && (packets.isEmpty() || held.size >= 4)) lock.wait()
                    if (closed) return
                    packet = packets.removeFirst()
                    version = generation
                }
                try {
                    decode(packet, version)
                } catch (failure: Throwable) {
                    synchronized(lock) {
                        if (version == generation && !closed) {
                            error = DecoderException("Legacy video decode failed", failure)
                            return
                        }
                    }
                } finally {
                    synchronized(lock) { recycle(packet) }
                }
            }
        } finally {
            if (context != 0L) LegacyVideoNative.close(context)
        }
    }

    private fun decode(packet: DecoderInputBuffer, version: Long) {
        val end = packet.isEndOfStream
        if (version != epoch) {
            if (context != 0L) LegacyVideoNative.close(context)
            context = 0L
            timing = LegacyVideoTiming()
            epoch = version
            if (end) return publishEnd(version)
            val config = if (avc) {
                val parts = format.initializationData
                java.nio.ByteBuffer.allocate(parts.sumOf { it.size }).apply {
                    for (part in parts) put(part)
                }.array()
            } else format.initializationData.singleOrNull() ?: byteArrayOf()
            context = LegacyVideoNative.open(
                if (avc) High10Avc.CODEC else legacyVideoCodec(format.sampleMimeType),
                format.width, format.height, config,
            )
            check(context != 0L) { "Video decoder unavailable" }
        }
        check(!packet.isEncrypted)
        val data = if (end) null else requireNotNull(packet.data)
        if (!end) {
            check(data != null && data.isDirect && data.remaining() in 1..MAX_PACKET_BYTES)
            timing.push(packet.timeUs)
        }
        check(LegacyVideoNative.send(context, data, data?.position() ?: 0, data?.remaining() ?: 0,
            packet.timeUs, packet.isKeyFrame)) { "Video packet rejected" }
        while (true) {
            synchronized(lock) {
                while (!closed && generation == version && held.size >= 4) lock.wait()
                if (closed || generation != version) return
            }
            val frame = LegacyVideoNative.receive(context, info)
            when (frame) {
                0L -> { check(!end); return }
                -1L -> error("Invalid video picture")
                -2L -> { check(end); return publishEnd(version) }
            }
            var accepted = false
            try {
                val time = timing.pop(info[2])
                synchronized(lock) {
                    if (closed || generation != version) return
                    if (time < startUs) {
                        skipped++
                    } else {
                        val output = VideoDecoderOutputBuffer(::releaseFrame)
                        output.init(time, C.VIDEO_OUTPUT_MODE_SURFACE_YUV, null)
                        output.initForPrivateFrame(info[0].toInt(), info[1].toInt())
                        output.format = format
                        output.decoderPrivate = frame
                        publish(output)
                        accepted = true
                    }
                }
            } finally {
                if (!accepted) Vp6Native.release(frame)
            }
        }
    }

    private fun publishEnd(version: Long) {
        synchronized(lock) {
            if (closed || version != generation) return
            val output = VideoDecoderOutputBuffer(::releaseFrame)
            output.addFlag(C.BUFFER_FLAG_END_OF_STREAM)
            publish(output)
        }
    }

    private fun publish(output: VideoDecoderOutputBuffer) {
        output.skippedOutputBufferCount = skipped
        skipped = 0
        held.add(output)
        ready.addLast(output)
    }
}
