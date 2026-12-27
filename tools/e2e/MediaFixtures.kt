package org.quiettv.launcher.e2e

import android.content.Context
import android.net.Uri
import android.system.Os
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.MediaCodecDecoderException
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import java.io.Closeable
import java.io.FileNotFoundException
import java.util.concurrent.atomic.AtomicInteger
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.player.Playback
import org.quiettv.launcher.player.PlaybackInput
import org.quiettv.launcher.smb.SmbFile
import org.quiettv.launcher.smb.SmbReadAllowance
import org.quiettv.launcher.smb.SmbReader

/** Only the disposable test application contains this source and these observations. */
@androidx.annotation.OptIn(UnstableApi::class)
internal object MediaFixtures {
    const val SHARE = "00000000-0000-4000-8000-000000000023"
    private val files = setOf("seek.mp4", "tracks.mp4", "ending.mp4", "part2.mp4", "part10.mp4",
        "short.m4a", "long.m4a", "wide.png", "tall.png")
    @Volatile var restored = false
    @Volatile var softwareOnly = false
    val handles = AtomicInteger()
    val wireBytes = java.util.concurrent.atomic.AtomicLong()

    fun slowRead(position: Long, next: Long, count: Int): Int {
        delayedReads.incrementAndGet()
        Thread.sleep(if (position != next) 370L else 55L)
        return minOf(count, 64 * 1024)
    }
    val delayedReads = AtomicInteger()
    val missingOpens = AtomicInteger()

    var session: Playback? = null
        private set
    var input: PlaybackInput? = null
    var photo: Triple<String, Int, Int>? = null
    @Volatile var pts = -1L
        private set
    @Volatile var frames = 0
        private set
    var deferred = 0
        private set
    val heldSteps = mutableListOf<Long>()
    val progress = mutableListOf<Long>()
    private val pictures = mutableListOf<Long>()
    // Keep only the final timestamps across independently prepared SMB batches.
    private val sequencePts = mutableMapOf<Int, Long>()
    fun lastFrame(width: Int): Long = synchronized(pictures) { sequencePts[width] ?: -1L }

    @Volatile var armed = false
    @Volatile private var injected: IllegalStateException? = null
    @Volatile var hardware = false
        private set
    @Volatile var software = false
        private set
    @Volatile var softwareSupported = false
        private set
    val expectFallback get() = hardware && softwareSupported
    @Volatile var nextSoftware: Boolean? = null
        private set
    var faultConfirmed = false
        private set
    var errorShown = false
    var errorVisible = false
    var errors = 0
        private set
    var errorCode = 0
        private set
    var errorPosition = -1L
        private set
    var framesBeforeError = 0
        private set

    /** Observe the actual AVC decoder and independently query Android for this clear format. */
    fun inject(info: MediaCodecInfo, format: Format?): IllegalStateException? {
        fun isSoftware(candidate: MediaCodecInfo) =
            candidate.softwareOnly && !candidate.hardwareAccelerated && !candidate.secure
        if (!armed) {
            if (injected != null && nextSoftware == null) nextSoftware = isSoftware(info)
            return null
        }
        armed = false
        check(format != null && format.sampleMimeType == MimeTypes.VIDEO_H264)
        hardware = info.hardwareAccelerated && !info.softwareOnly && !info.secure
        software = isSoftware(info)
        softwareSupported = MediaCodecSelector.DEFAULT
            .getDecoderInfos(MimeTypes.VIDEO_H264, false, false)
            .any { isSoftware(it) && it.isFormatSupported(format) }
        return IllegalStateException("E2E decoder failure").also { injected = it }
    }

    fun attach(owner: Playback, player: ExoPlayer) {
        check(player.volume == 0f)
        session = owner
        synchronized(pictures) {
            frames = 0
            pts = -1L
            pictures.clear()
        }
        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                errors++
                val fault = injected
                faultConfirmed = fault != null && error is ExoPlaybackException &&
                    error.type == ExoPlaybackException.TYPE_RENDERER &&
                    error.rendererFormat?.sampleMimeType == MimeTypes.VIDEO_H264 &&
                    (error.cause as? MediaCodecDecoderException)?.cause === fault
                errorCode = error.errorCode
                errorPosition = player.currentPosition
                framesBeforeError = frames
            }
        })
        player.setVideoFrameMetadataListener { timestampUs, _, format, _ ->
            synchronized(pictures) {
                pts = timestampUs / 1000
                if (format.width == 192 || format.width == 224) sequencePts[format.width] = pts
                frames++
                if (pictures.size < 512) pictures.add(pts)
            }
        }
    }

    fun beginHold() {
        heldSteps.clear()
        progress.clear()
        synchronized(pictures) { pictures.clear() }
    }

    fun duringHold(): List<Long> = synchronized(pictures) { pictures.toList() }

    fun step(held: Boolean, defer: Boolean, amount: Long) {
        if (held) heldSteps.add(amount)
        if (defer) deferred++
    }

    fun draw(x: Float, width: Float, duration: Long) {
        if (width > 0 && duration > 0 && progress.size < 512) {
            progress.add((duration * (x / width)).toLong())
        }
    }

    private fun asset(path: String) = when (path) {
        "missing.mp4" -> "seek.mp4"
        "next.m4a" -> "long.m4a"
        "Series/part2.mp4", "Series/Disc 2/part2.mp4" -> "part2.mp4"
        "Series/part10.mp4", "Series/Disc 10/part10.mp4" -> "part10.mp4"
        in files -> path
        else -> throw FileNotFoundException()
    }

    fun entry(context: Context, path: String): Entry {
        val kind = when (path.substringAfterLast('.')) {
            "mp4" -> Kind.VIDEO
            "m4a" -> Kind.AUDIO
            else -> Kind.PHOTO
        }
        val size = context.assets.openFd(asset(path)).use { it.length }
        return Entry(path, path, kind, Uri.parse("smbqt://$SHARE/$path"), size = size)
    }

    /** Substitute remote byte reads beneath the real SmbReader, SmbDataSource and extractors. */
    fun open(context: Context, path: String, byteLimit: ((Long) -> Long)?): SmbFile {
        if (path == "missing.mp4" && !restored) {
            missingOpens.incrementAndGet()
            throw FileNotFoundException()
        }
        val source = context.assets.openFd(asset(path))
        handles.incrementAndGet()
        val close = Closeable {
            try { source.close() } finally { handles.decrementAndGet() }
        }
        try {
            val allowance = byteLimit?.let { SmbReadAllowance(it(source.length)) }
            var next = -1L
            return SmbReader(source.length, close) { buffer, position, offset, count ->
                val chunk = if (path == "seek.mp4") slowRead(position, next, count) else count
                val request = allowance?.request(chunk) ?: chunk
                val n = Os.pread(source.fileDescriptor, buffer, offset, request, source.startOffset + position)
                next = position + n
                n
            }
        } catch (error: Throwable) {
            close.close()
            throw error
        }
    }
}
