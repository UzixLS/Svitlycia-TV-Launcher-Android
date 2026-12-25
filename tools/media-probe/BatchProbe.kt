package org.quiettv.launcher.player

import android.app.Instrumentation
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.PixelFormat
import android.media.ImageReader
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.MutableState
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.Log as MediaLog
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.smb.SmbException

private fun now() = SystemClock.elapsedRealtime()

/** Only id and measurements leave this runner. Test assets contain hashed path components. */
@androidx.annotation.OptIn(UnstableApi::class)
class BatchProbe : Instrumentation() {
    private var args = Bundle()
    override fun onCreate(arguments: Bundle?) { args = arguments ?: Bundle(); start() }
    private fun arg(key: String, default: Int) = args.getString(key)?.toIntOrNull() ?: default
    private fun report(data: JSONObject) {
        sendStatus(2, Bundle().apply { putString("metrics", data.toString()) })
    }

    private fun <T> ui(action: () -> T): T {
        val result = AtomicReference<Result<T>>()
        runOnMainSync { result.set(runCatching(action)) }
        return result.get().getOrThrow()
    }

    override fun onStart() {
        val level = MediaLog.getLogLevel()
        val watchdog = Executors.newSingleThreadScheduledExecutor()
        val stopped = AtomicBoolean()
        var completed = 0
        var success = false
        try {
            MediaLog.setLogLevel(MediaLog.LOG_LEVEL_OFF)
            val app = targetContext.applicationContext
            val profile = args.getString("profile") ?: "scan"
            require(profile == "full" || profile == "quick" || profile == "scan")
            val cases = readCases(context)
            val order = args.getString("ids")?.takeIf { it.isNotBlank() }?.split(',')?.map { it.trim().toInt() }
                ?: cases.keys.drop(arg("first", 0).coerceAtLeast(0))
                    .take(arg("limit", if (profile == "scan") cases.size else 20).coerceIn(0, 100_000))
            val alias = args.getString("alias").orEmpty().trim()
            require(alias.isNotEmpty())
            val catalog = ProbeCatalog(app, alias)
            val lookup = arg("lookup", 25_000).coerceIn(2000, 120_000).toLong()
            val timeout = arg("timeout", 12_000).coerceIn(2000, 90_000).toLong()
            val span = arg("span", 1500).coerceIn(300, 125_000).toLong()
            val switches = arg("switches", 4).coerceIn(0, 12)
            val budget = lookup + 8000 + when (profile) {
                "scan" -> 0L
                "quick" -> timeout + span
                else -> (timeout + span) * 3 + minOf(timeout, 11000) * (switches + 1)
            }
            for (id in order) {
                if (stopped.get()) break
                val epoch = now()
                val reported = AtomicBoolean()
                fun result(event: String) = JSONObject().put("event", event).put("id", id).put("profile", profile)
                if (profile != "scan") report(result("begin"))
                val row = result("done").put("visible", false).put("stage", "lookup")
                // Most timeouts are recoverable per-window/per-list. Only a stuck native call,
                // UI loop or release ends this batch; the host can resume at the next numeric id.
                val timer = watchdog.schedule({
                    if (reported.compareAndSet(false, true)) {
                        stopped.set(true)
                        report(result("done").put("status", "timeout").put("stage", "watchdog").put("ms", now() - epoch))
                        finish(-1, Bundle().apply { putBoolean("watchdog", true) })
                    }
                }, budget, TimeUnit.MILLISECONDS)
                val status = try {
                    val spec = cases[id] ?: throw ProbeStop("invalid")
                    val entry = runBlocking { catalog.find(spec, row, lookup) }
                    row.put("lookupMs", now() - epoch)
                    when {
                        profile == "scan" -> "ok"
                        entry.kind != Kind.VIDEO && entry.kind != Kind.AUDIO -> "unsupported"
                        else -> Trial(app, entry, row, timeout, span, arg("pause", 0) > 0).run(profile == "full", switches)
                    }
                } catch (stop: ProbeStop) {
                    stop.status
                } catch (_: TimeoutCancellationException) {
                    "timeout"
                } catch (e: SmbException) {
                    row.put("smb", e.reason.name)
                    "lookup_error"
                } catch (_: Throwable) {
                    if (row.optString("stage") == "lookup") "lookup_error" else "fixture"
                } finally {
                    timer.cancel(false)
                }
                if (!reported.compareAndSet(false, true)) break
                report(row.put("status", status).put("ms", now() - epoch))
                completed++
            }
            success = !stopped.get()
        } catch (stop: ProbeStop) {
            report(JSONObject().put("event", "abort").put("status", stop.status))
        } catch (_: Throwable) {
            report(JSONObject().put("event", "abort").put("status", "fixture"))
        } finally {
            watchdog.shutdown()
            MediaLog.setLogLevel(level)
            if (!stopped.get()) finish(if (success) 0 else -1, Bundle().apply { putInt("completed", completed) })
        }
    }

    // Playback(muted=true) never constructs a PlaybackHistory. Open ordinary track selection
    // only after installing our muted player and PCM discard sink. No real AudioTrack is built.
    @Suppress("UNCHECKED_CAST")
    private fun bind(session: Playback, p: ExoPlayer, renderers: ProbeRenderers) {
        fun field(name: String) = Playback::class.java.getDeclaredField(name).apply { isAccessible = true }
        check(field("history").get(session) == null && p.volume == 0f)
        field("vp6Retry").set(session, renderers.vp6Retry)
        val state = field("engine\$delegate").get(session) as MutableState<ExoPlayer?>
        state.value = p
        check(session.engine === p)
        p.addListener(session)
        p.addAnalyticsListener(field("analytics").get(session) as AnalyticsListener)
        field("muted").setBoolean(session, false)
        check(!field("muted").getBoolean(session) && field("history").get(session) == null)
    }

    private inner class Trial(
        val app: Context, val entry: Entry, val row: JSONObject, val limit: Long, val span: Long, val pause: Boolean,
    ) {
        private val rr = ProbeRenderers(app)
        private val video = entry.kind == Kind.VIDEO
        private val windows = JSONArray()
        private val tracks = JSONArray()
        private var session: Playback? = null
        private var engine: ExoPlayer? = null
        private var reader: ImageReader? = null
        private val player get() = checkNotNull(engine)
        private val playback get() = checkNotNull(session)
        private var ended = false
        private var err = 0
        private var errType = -1
        private var failures = 0
        private var vdec = ""
        private var adec = ""
        private var surfaceErrors = 0
        private var waits = 0
        private var window: Window? = null
        private val mime = Regex("(video|audio)/[A-Za-z0-9._+-]{1,48}")
        private val decoder = Regex("(?i)(c2[.]|omx[.]|ffmpeg|quiet)[a-z0-9_.+-]{1,70}")

        private fun setup() {
            rr.setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            session = Playback(app, listOf(entry), 0, muted = true) { ended = true }
            val p = ExoPlayer.Builder(app, rr).setUsePlatformDiagnostics(false).build()
            engine = p
            p.volume = 0f
            p.setAudioAttributes(AudioAttributes.DEFAULT, false)
            p.setHandleAudioBecomingNoisy(false)
            bind(playback, p, rr)
            p.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    err = error.errorCode
                    val summary = mutableListOf<String>()
                    var cause: Throwable? = error
                    repeat(7) {
                        val at = cause ?: return@repeat
                        val points = at.stackTrace.filter {
                            it.className.startsWith("org.quiettv.launcher.") ||
                                it.className.startsWith("androidx.media3.")
                        }.take(6).joinToString("-") { (it.fileName ?: "n").substringBefore(".") + it.lineNumber }
                        summary += at.javaClass.simpleName + "_" + points
                        val tag = Regex("Legacy read code (-?[0-9]{1,6})").find(at.message ?: "")
                        if (tag != null) row.put("native",tag.groupValues[1])
                        cause = at.cause
                    }
                    row.put("where",summary.joinToString("/").take(630))
                    errType = (error as? ExoPlaybackException)?.type ?: -1
                    failures++
                }
                override fun onPlaybackStateChanged(playbackState: Int) {
                    val w = window ?: return
                    if (playbackState == Player.STATE_BUFFERING && w.ready >= 0) waits++
                    if (playbackState == Player.STATE_READY && w.ready < 0) w.ready = now() - w.epoch
                }
                override fun onRenderedFirstFrame() { window?.rendered() }
            })
            p.addAnalyticsListener(object : AnalyticsListener {
                override fun onVideoDecoderInitialized(
                    eventTime: AnalyticsListener.EventTime, decoderName: String,
                    initializedTimestampMs: Long, initializationDurationMs: Long,
                ) { vdec = decoderName.takeIf(decoder::matches) ?: "other" }
                override fun onAudioDecoderInitialized(
                    eventTime: AnalyticsListener.EventTime, decoderName: String,
                    initializedTimestampMs: Long, initializationDurationMs: Long,
                ) { adec = decoderName.takeIf(decoder::matches) ?: "other" }
            })
            if (video) {
                val pix = when (arg("pix", ImageFormat.PRIVATE)) {
                    PixelFormat.RGBA_8888 -> PixelFormat.RGBA_8888
                    ImageFormat.YV12 -> ImageFormat.YV12
                    else -> ImageFormat.PRIVATE
                }
                val surface = ImageReader.newInstance(arg("width", 1280).coerceIn(32, 3840),
                    arg("height", 720).coerceIn(32, 2160), pix, 5)
                reader = surface
                surface.setOnImageAvailableListener({ images ->
                    try {
                        // Only acquire and release. No planes, timestamps, thumbnails or pixels leave the queue.
                        images.acquireNextImage()?.use { window?.arrived() }
                    } catch (_: Exception) { surfaceErrors++ }
                }, Handler(Looper.getMainLooper()))
                p.setVideoSurface(surface.surface)
            }
        }

        private fun sounds() = playback.choices.filter { it.type == C.TRACK_TYPE_AUDIO }

        private fun summary() {
            val p = player
            val streams = JSONArray()
            for (g in p.currentTracks.groups) for (ix in 0 until g.length) {
                val fmt = g.getTrackFormat(ix)
                streams.put(JSONObject().put("type",g.type).put("mime",fmt.sampleMimeType?.takeIf(mime::matches))
                    .put("selected",g.isTrackSelected(ix)).put("support",g.getTrackSupport(ix))
                    .put("w",fmt.width).put("h",fmt.height))
            }
            row.put("streams",streams)
            row.put("unsupported", playback.unsupportedVideo)
            if (playback.unsupportedVideo || arg("codec",0) > 0) {
                val infos = android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).codecInfos
                    .filter { !it.isEncoder && it.supportedTypes.contains("video/av01") }
                    .mapNotNull { runCatching { it.getCapabilitiesForType("video/av01").videoCapabilities }.getOrNull() }
                row.put("av1", infos.size).put("av1max", infos.maxOfOrNull { it.supportedWidths.upper } ?: 0)
                    .put("av1hd", infos.count { it.isSizeSupported(1920,1080) })
                    .put("av1uhd", infos.count { it.isSizeSupported(3840,2160) })
                    .put("av1eight", infos.count { it.isSizeSupported(7680,4320) })
                    .put("av1eight30", infos.count { it.areSizeAndRateSupported(7680,4320,29.97) })
            }
            val v = p.videoFormat
            val a = p.audioFormat
            val sound = sounds()
            val active = sound.indexOfFirst { it.active }
            row.put("duration", playback.duration).put("seekable", p.isCurrentMediaItemSeekable)
                .put("video", v?.sampleMimeType?.takeIf(mime::matches).orEmpty())
                .put("audio", a?.sampleMimeType?.takeIf(mime::matches).orEmpty())
                .put("width", v?.width ?: -1).put("height", v?.height ?: -1)
                .put("fps1000", v?.frameRate?.takeIf { it > 0 }?.let { (it * 1000 + .5f).toInt() } ?: -1)
                .put("vdec", vdec).put("adec", adec)
                .put("audioTracks", sound.size).put("selected", active)
                .put("source", sound.getOrNull(active)?.source ?: -1)
                .put("textTracks", playback.choices.count { it.type == C.TRACK_TYPE_TEXT && it.selection != null })
                .put("pcmRate", rr.pcmRate.get()).put("pcmChannels", rr.pcmChannels.get())
        }

        private fun drops(): Int {
            val stats = player.videoDecoderCounters ?: return 0
            stats.ensureUpdated()
            return stats.droppedBufferCount
        }

        // All window measurements are made on the app looper apart from the atomic PCM counters.
        private inner class Window(val at: String, val target: Long) {
            val epoch = now()
            val bytes = rr.pcmBytes.get()
            val blocks = rr.pcmBlocks.get()
            val dropped = drops()
            val sent = player.videoDecoderCounters?.renderedOutputBufferCount ?: 0
            var receivedBeforeCallback = 0
            var firstArrival = -1L
            val buffering = waits
            var ready = -1L
            var landing = -1L
            var first = -1L
            var firstNs = 0L
            var lastNs = 0L
            var maxGap = 0L
            var frames = 0
            var beat = 0L
            val sampling = JSONArray()

            fun rendered() {
                if (first < 0) first = now() - epoch
            }
            fun arrived() {
                // A previously queued frame can reach the reader just after a seek.
                if (target > 0 && first < 0) {
                    receivedBeforeCallback++
                    return
                }
                if (firstArrival < 0) firstArrival = now() - epoch
                val stamp = SystemClock.elapsedRealtimeNanos()
                if (frames == 0) firstNs = stamp else maxGap = maxOf(maxGap, stamp - lastNs)
                lastNs = stamp
                frames++
            }

            fun done(): Boolean {
                playback.tick()
                val elapsed = now() - epoch
                if (player.isPlaying) {
                    if (ready < 0) ready = elapsed
                    if (landing < 0) landing = player.currentPosition
                }
                if (!video && first < 0 && rr.pcmBlocks.get() > blocks) first = elapsed
                if (span > 30000 && ready >= 0 && elapsed - ready >= beat) {
                    sampling.put(JSONArray().put(elapsed - ready).put(player.currentPosition).put(frames).put(rr.pcmBlocks.get()))
                    beat += 1000
                }
                if (playback.failed || ended || elapsed >= limit + span) return true
                if (first < 0 || ready < 0) return elapsed >= limit
                return elapsed - maxOf(first, ready) >= span
            }

            fun finish(): String {
                val count = rr.pcmBlocks.get() - blocks
                val needsAudio = !video || sounds().isNotEmpty() ||
                    player.currentTracks.groups.any { it.type == C.TRACK_TYPE_AUDIO }
                val time = now() - epoch
                val position = player.currentPosition
                val rate = if (frames > 1) (frames - 1) * 1_000_000_000_000L / (lastNs - firstNs).coerceAtLeast(1) else -1
                val status = when {
                    playback.failed -> "failed"
                    ready < 0 && !ended -> "timeout"
                    video && first < 0 -> "no_video"
                    video && frames == 0 -> "surface"
                    needsAudio && count == 0L -> "no_audio"
                    !ended && target > 0 && landing >= 0 && kotlin.math.abs(landing - target) > 2500 -> "seek"
                    !ended && landing >= 0 && position - landing < span / 4 -> "stalled"
                    !ended && video && frames < 2 -> "stalled"
                    else -> "ok"
                }
                windows.put(JSONObject().put("at", at).put("target", target).put("firstMs", first)
                    .put("readyMs", ready).put("ms", time).put("pos", position).put("landing", landing)
                    .put("arrivedMs", firstArrival).put("early", receivedBeforeCallback)
                    .put("rendered", (player.videoDecoderCounters?.renderedOutputBufferCount ?: sent) - sent)
                    .put("frames", frames).put("fps1000", rate).put("maxGap", maxGap / 1_000_000L)
                    .put("drop", (drops() - dropped).coerceAtLeast(0)).put("waits", waits - buffering)
                    .put("pcm", rr.pcmBytes.get() - bytes).put("blocks", count).put("ended", ended)
                    .put("status", status))
                if (at == "start") row.put("pcmMs", rr.firstPcmMs.get().takeIf { it > 0 }?.minus(epoch) ?: -1L)
                if (span > 30000) row.put("beats", sampling)
                window = null
                return status
            }
        }

        private fun sample(at: String, target: Long): String {
            row.put("stage", at)
            val trial = ui {
                val next = Window(at, target)
                window = next
                if (at == "start") playback.start() else playback.seek(target - player.currentPosition)
                next
            }
            while (!ui { trial.done() }) Thread.sleep(45)
            return ui {
                if (at == "start") summary()
                trial.finish()
            }
        }

        private fun trySound(index: Int, expected: TrackChoice): Boolean {
            val info = JSONObject().put("index", index).put("source", expected.source)
            tracks.put(info)
            if (!expected.selectable) {
                info.put("status", "unsupported")
                return false
            }
            val since = now()
            val baseline = rr.pcmBytes.get()
            var change = -1L
            var status = "timeout"
            val started = ui {
                playback.clearConfirmation()
                val choice = sounds().getOrNull(index)?.takeIf { it.selection == expected.selection }
                if (choice == null || choice.active || playback.failed || ended) false
                else { playback.select(choice); true }
            }
            if (!started) status = "skipped"
            while (started && now() - since < minOf(limit, 11000L)) {
                Thread.sleep(50)
                val stop = ui {
                    playback.tick()
                    when {
                        playback.failed -> { status = "failed"; true }
                        ended -> { status = "ended"; true }
                        playback.confirmedSound?.selection == expected.selection &&
                            sounds().any { it.active && it.selection == expected.selection } -> {
                            if (change < 0) change = rr.pcmBytes.get()
                            if (rr.pcmBytes.get() > change) {
                                status = "ok"
                                info.put("audio", player.audioFormat?.sampleMimeType?.takeIf(mime::matches).orEmpty())
                                true
                            } else false
                        }
                        else -> false
                    }
                }
                if (stop) break
            }
            info.put("status", status).put("ms", now() - since).put("pcm", rr.pcmBytes.get() - baseline)
            return status == "ok"
        }

        private fun switchSounds(max: Int): Boolean {
            val choices = ui { sounds() }
            val original = choices.indexOfFirst { it.active }
            if (max == 0 || choices.size < 2 || original < 0) return true
            row.put("stage", "tracks")
            var passed = true
            val other = choices.indices.filter { it != original }.sortedByDescending { choices[it].source > 0 }
            for (index in other.take(max)) {
                if (ui { playback.failed || ended }) break
                if (!trySound(index, choices[index])) passed = false
            }
            if (ui { !playback.failed && !ended && sounds().getOrNull(original)?.active == false }) {
                if (!trySound(original, choices[original])) passed = false
            }
            return passed
        }

        fun run(full: Boolean, maxSwitches: Int): String {
            row.put("stage", "bind").put("windows", windows).put("tracks", tracks)
            try {
                ui { setup() }
                val start = sample("start", 0)
                if (start != "ok" || !full) return start
                var passed = switchSounds(maxSwitches)
                if (pause && !ui { ended }) {
                    val before = ui { playback.toggle(); player.currentPosition }
                    Thread.sleep(360)
                    val held = ui { val x = player.currentPosition; playback.toggle(); x }
                    Thread.sleep(480)
                    val after = ui { player.currentPosition }
                    row.put("paused", JSONArray().put(before).put(held).put(after))
                    if (kotlin.math.abs(held-before)>60 || after-held<180) passed = false
                }
                if (ui { playback.failed }) return "failed"
                val duration = ui { playback.duration }
                if (!ui { player.isCurrentMediaItemSeekable } || duration <= 0) {
                    row.put("seek", "unavailable")
                    return "partial"
                }
                if (duration <= span * 2 || ui { ended }) {
                    row.put("seek", "short")
                    return if (passed) "ok" else "partial"
                }
                if (sample("middle", duration / 2) != "ok") passed = false
                if (ui { playback.failed }) return "failed"
                if (!ui { ended }) {
                    if (sample("end", (duration - span).coerceAtLeast(1L)) != "ok") passed = false
                } else passed = false
                return if (passed) "ok" else "partial"
            } finally {
                ui {
                    row.put("err", err).put("errType", errType).put("errors", failures)
                        .put("surfaceErrors", surfaceErrors)
                    reader?.setOnImageAvailableListener(null, null)
                    try {
                        if (session?.engine != null) session?.close() else engine?.release()
                    } finally {
                        reader?.close()
                    }
                }
            }
        }
    }
}
