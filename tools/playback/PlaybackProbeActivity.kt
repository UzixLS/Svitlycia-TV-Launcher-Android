package org.quiettv.launcher.player

import android.app.Activity
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.media3.common.PlaybackException
import androidx.media3.common.Tracks
import androidx.media3.common.util.Log as MediaLog
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderCounters
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind

/** Test-only activity in a separate package, outside all production source sets. */
@androidx.annotation.OptIn(UnstableApi::class)
class PlaybackProbeActivity : Activity(), AnalyticsListener {
    private val handler = Handler(Looper.getMainLooper())
    private var playback: Playback? = null
    private var startMs = 0L
    private var sought = false
    private var firstFrame = false
    private var ended = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MediaLog.setLogLevel(MediaLog.LOG_LEVEL_OFF)
        val uri = intent?.data
        if (intent?.component?.className != javaClass.name || uri == null || !allowed(uri)) {
            log("rejected")
            finishAndRemoveTask()
            return
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val surface = SurfaceView(this)
        setContentView(FrameLayout(this).apply {
            addView(surface, -1, -1)
            addView(View(context).apply { setBackgroundColor(Color.BLACK) }, -1, -1)
        })
        startMs = SystemClock.elapsedRealtime()
        val entry = Entry("probe", "probe", Kind.VIDEO, uri = uri)
        val session = Playback(this, listOf(entry), 0, muted = true) { ended = true }
        playback = session
        log("start")
        session.start()
        session.engine?.let {
            it.addAnalyticsListener(this)
            it.setVideoSurfaceView(surface)
        }
        handler.postDelayed(::sample, 500)
        handler.postDelayed({ stopProbe("timeout") }, 25_000)
    }

    private fun allowed(uri: Uri): Boolean {
        if (uri.scheme != "content" || uri.authority != "media" || uri.query != null || uri.fragment != null) {
            return false
        }
        val parts = uri.pathSegments
        if (parts.lastOrNull()?.toLongOrNull() == null) return false
        return (parts.size == 4 && parts[1] == "video" && parts[2] == "media") ||
            (parts.size == 3 && parts[1] == "file")
    }

    private fun sample() {
        val session = playback ?: return
        val engine = session.engine
        if (engine == null) return stopProbe("no_engine")
        val elapsed = SystemClock.elapsedRealtime() - startMs
        val counters = session.probeRenderers
        log(
            "ms=$elapsed state=${engine.playbackState} pos=${engine.currentPosition} dur=${engine.duration}" +
                " seekable=${engine.isCurrentMediaItemSeekable} sought=$sought first=$firstFrame" +
                " v=${summary(engine.videoDecoderCounters)} a=${summary(engine.audioDecoderCounters)}" +
                " pcmBlocks=${counters.pcmBlocks.get()} pcmBytes=${counters.pcmBytes.get()}",
        )
        if (session.failed || ended) return stopProbe(if (session.failed) "failed" else "ended")
        if (!sought && engine.currentPosition >= 5000 && engine.isCurrentMediaItemSeekable &&
            engine.duration > engine.currentPosition + 3000
        ) {
            val step = minOf(60_000L, (engine.duration - engine.currentPosition) / 2)
            log("seek from=${engine.currentPosition} delta=$step")
            // The first frame before the seek cannot satisfy the post-seek check.
            sought = true
            firstFrame = false
            session.seek(step)
        }
        handler.postDelayed(::sample, 1000)
    }

    private fun summary(counters: DecoderCounters?): String {
        if (counters == null) return "-"
        counters.ensureUpdated()
        return "in:${counters.queuedInputBufferCount},rendered:${counters.renderedOutputBufferCount}" +
            ",dropped:${counters.droppedBufferCount},skipped:${counters.skippedOutputBufferCount}"
    }

    override fun onTracksChanged(eventTime: EventTime, tracks: Tracks) {
        for (group in tracks.groups) for (i in 0 until group.length) {
            val f = group.getTrackFormat(i)
            log(
                "type=${group.type} mime=${token(f.sampleMimeType)} selected=${group.isTrackSelected(i)}" +
                    " support=${group.getTrackSupport(i)} w=${f.width} h=${f.height} fps=${f.frameRate}" +
                    " channels=${f.channelCount} hz=${f.sampleRate} bitrate=${f.bitrate}",
            )
        }
    }

    override fun onAudioDecoderInitialized(
        eventTime: EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long,
    ) = log("audioDecoder=${token(decoderName)}")

    override fun onVideoDecoderInitialized(
        eventTime: EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long,
    ) = log("videoDecoder=${token(decoderName)}")

    override fun onRenderedFirstFrame(eventTime: EventTime, output: Any, renderTimeMs: Long) {
        firstFrame = true
        log("firstFrame sought=$sought")
    }

    override fun onPlayerError(eventTime: EventTime, error: PlaybackException) =
        log("error=${error.errorCode} code=${token(error.errorCodeName)} causes=${causes(error)}")

    override fun onAudioCodecError(eventTime: EventTime, audioCodecError: Exception) =
        log("audioError=${causes(audioCodecError)}")

    override fun onVideoCodecError(eventTime: EventTime, videoCodecError: Exception) =
        log("videoError=${causes(videoCodecError)}")

    // Never log a throwable message, URI, title, labels, tags, encoded data or PCM samples.
    private fun causes(error: Throwable) = generateSequence(error) { it.cause }
        .take(6).joinToString(",") { token(it.javaClass.simpleName) }

    private fun token(value: String?) = value?.takeIf { it.matches(Regex("[A-Za-z0-9._+/\\-]{1,96}")) } ?: "-"

    private fun log(message: String) {
        android.util.Log.i("QuietTVProbe", message)
    }

    private fun stopProbe(reason: String) {
        val session = playback ?: return
        playback = null
        handler.removeCallbacksAndMessages(null)
        session.engine?.removeAnalyticsListener(this)
        session.close()
        log("finish=$reason")
        finishAndRemoveTask()
    }

    override fun onStop() {
        stopProbe("background")
        super.onStop()
    }

    override fun onDestroy() {
        stopProbe("destroy")
        super.onDestroy()
    }
}
