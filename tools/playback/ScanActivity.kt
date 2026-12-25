package org.quiettv.launcher.player

import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.*
import androidx.media3.common.util.Log as MediaLog
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.UsbSource
import org.quiettv.launcher.data.VolumeStatus
import java.io.File

internal object BoundaryProbe {
    @Volatile var offset: Long = -1L
    @Volatile var atUs: Long = -1L
}

/** Lab only. Only opaque media IDs and quantitative decoder results leave the activity. */
@androidx.annotation.OptIn(UnstableApi::class)
class ScanActivity : ComponentActivity() {
    private lateinit var screen: SurfaceView
    private var scan: Job? = null
    private var session: Playback? = null
    private val now get() = SystemClock.elapsedRealtime()

    private class Stats : AnalyticsListener {
        var first = 0
        var error = ""
        val codecs = linkedSetOf<String>()
        override fun onRenderedFirstFrame(eventTime: EventTime, output: Any, renderTimeMs: Long) { first++ }
        override fun onAudioDecoderInitialized(e: EventTime, name: String, n: Long, ms: Long) { codecs.add(name) }
        override fun onVideoDecoderInitialized(e: EventTime, name: String, n: Long, ms: Long) { codecs.add(name) }
        override fun onPlayerError(e: EventTime, ex: PlaybackException) {
            val cause = generateSequence<Throwable>(ex) { it.cause }.last()
            // Class, method and source line only. Throwable messages can contain private paths.
            val location = cause.stackTrace.take(5).joinToString("|") {
                it.className.substringAfterLast('.') + "." + it.methodName + "." + it.lineNumber
            }
            error = ex.errorCode.toString() + ":" + cause.javaClass.simpleName + ":" + location
        }
    }

    private fun report(s: String) = android.util.Log.i("QAudit", s)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        screen = SurfaceView(this)
        setContentView(FrameLayout(this).apply {
            addView(screen, -1, -1)
            addView(View(context).apply { setBackgroundColor(Color.BLACK) }, -1, -1)
        })
        MediaLog.setLogLevel(MediaLog.LOG_LEVEL_OFF)
        val volume = intent.getStringExtra("volume") ?: return finish()
        val key = intent.getStringExtra("run") ?: return finish()
        if (!key.matches(Regex("[a-zA-Z0-9_-]{1,48}"))) return finish()
        val only = intent.getStringExtra("only")?.split(',')?.map { it.toLongOrNull() ?: return finish() }
            ?.toSet().orEmpty()
        val type = intent.getStringExtra("group").orEmpty()
        if (type !in setOf("plain", "paired", "avi", "images", "all")) return finish()
        val log = File(filesDir, "$key.jsonl")
        val limit = intent.getIntExtra("timeout", 5400).coerceIn(2000,30000)
        scan = lifecycleScope.launch {
            try {
                val volumes = withTimeout(60_000L) {
                    UsbSource(applicationContext).volumes(false).first { items ->
                        items.any { it.id == "usb:$volume" && it.status == VolumeStatus.READY }
                    }
                }
                val disk = volumes.single { it.id == "usb:$volume" }
                val queue = mutableListOf<Entry>()
                fun walk(files: List<Entry>) {
                    val sidecar = files.any { it.kind == Kind.AUDIO }
                    for (entry in files) {
                        if (entry.kind == Kind.FOLDER) { walk(entry.children); continue }
                        if (entry.kind != Kind.VIDEO && entry.kind != Kind.AUDIO &&
                            !(type == "images" && entry.kind == Kind.PHOTO)) continue
                        val id = entry.uri?.lastPathSegment?.toLongOrNull() ?: continue
                        if (only.isNotEmpty() && id !in only) continue
                        val eligible = when(type) {
                            "images" -> entry.kind == Kind.PHOTO
                            "plain" -> !sidecar && !entry.id.endsWith(".avi", true)
                            "avi" -> !sidecar && entry.id.endsWith(".avi", true)
                            "paired" -> sidecar
                            else -> true
                        }
                        if (eligible) queue.add(entry)
                    }
                }
                walk(disk.entries)
                val completed = if (!log.exists()) emptySet() else log.readLines().mapNotNull {
                    runCatching { JSONObject(it).getLong("id") }.getOrNull()
                }.toSet()
                val remaining = queue.filter { it.uri!!.lastPathSegment!!.toLong() !in completed }
                report("start run=$key total=${queue.size} remaining=${remaining.size}")
                val start = now
                delay(240)
                for ((i,entry) in remaining.withIndex()) {
                    ensureActive()
                    val id = entry.uri!!.lastPathSegment!!.toLong()
                    report("testing=$id number=${i+1}")
                    val result = JSONObject().put("id",id)
                    val began = now
                    try {
                        if (entry.kind == Kind.PHOTO) withContext(Dispatchers.IO) {
                            val bitmap = decode(contentResolver, requireNotNull(entry.uri))
                            result.put("decoded", bitmap != null)
                            bitmap?.recycle()
                        } else {
                            test(entry, result, limit)
                            if (intent.getBooleanExtra("trackEnds", false) && entry.id.endsWith(".mkv", true)) {
                                session?.close()
                                result.put("tail", withContext(Dispatchers.IO) {
                                    inspectTail(contentResolver, requireNotNull(entry.uri))
                                })
                            }
                            if (result.optBoolean("seek", true).not() && !result.optBoolean("timeout") &&
                                entry.id.endsWith(".mkv", ignoreCase = true)
                            ) {
                                session?.close()
                                result.put("seekInfo", withContext(Dispatchers.IO) {
                                    inspectSeek(contentResolver, requireNotNull(entry.uri))
                                })
                            }
                        }
                    }
                    catch (e: CancellationException) { throw e }
                    catch (e: Exception) { result.put("exception",e.javaClass.simpleName) }
                    finally {
                        session?.close()
                        session = null
                    }
                    result.put("ms", now-began)
                    log.appendText(result.toString()+"\n")
                    report("progress=${i+1}/${remaining.size} id=$id ms=${now-began} elapsed=${now-start}")
                    yield()
                }
                report("done run=$key total=${queue.size}")
            } catch (e: Exception) {
                report("interrupted=" + e.javaClass.simpleName)
            } finally { finishAndRemoveTask() }
        }
    }

    private suspend fun test(entry: Entry, row: JSONObject, limit: Int) {
        row.put("externalAudio",entry.externalAudio.size).put("externalText",entry.externalText.size)
        val video = entry.kind == Kind.VIDEO
        var ended = false
        val s = Playback(this, listOf(entry), 0, true) { ended = true }
        session = s
        BoundaryProbe.offset = intent.getLongExtra("boundary", -1L)
        BoundaryProbe.atUs = -1L
        s.start()
        val player = s.engine ?: return run { row.put("error","no_player"); Unit }
        val stats = Stats()
        player.addAnalyticsListener(stats)
        if (video) player.setVideoSurfaceView(screen)
        val sink = s.probeRenderers
        val tracks = JSONArray()
        val probes = JSONArray()
        row.put("tracks",tracks).put("probes", probes)
        val start = now
        while (player.playbackState != Player.STATE_READY && !s.failed && !ended && now-start < limit) delay(24)
        val all = player.currentTracks.groups
        val audio = mutableListOf<Pair<Tracks.Group,Int>>()
        for (g in all) for (ix in 0 until g.length) {
            val f = g.getTrackFormat(ix)
            tracks.put(JSONObject().put("type",g.type).put("mime",f.sampleMimeType).put("support",g.getTrackSupport(ix))
                .put("selected", g.isTrackSelected(ix)).put("channels",f.channelCount)
                .put("w",f.width).put("h",f.height).put("rate",f.sampleRate))
            if (g.type == C.TRACK_TYPE_AUDIO) audio += g to ix
        }
        var dur = player.duration
        row.put("duration",dur).put("seek",player.isCurrentMediaItemSeekable)
        fun frames() = player.videoDecoderCounters?.let { it.ensureUpdated();it.renderedOutputBufferCount } ?: 0
        fun active() = audio.indexOfFirst { (g, ix) ->
            player.currentTracks.groups.any { it.mediaTrackGroup == g.mediaTrackGroup && it.isTrackSelected(ix) }
        }
        suspend fun sample(place: String, target: Long, track: Int, select: Boolean = false) {
            val initial = place == "start"
            val f = if (initial) 0 else frames()
            val block = if (initial) 0 else sink.pcmBlocks.get()
            val wanted = if (initial || select) 0 else stats.first
            val begin = now
            if (select) {
                val (group,index) = audio[track]
                val override = TrackSelectionOverride(group.mediaTrackGroup, index)
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO,false).setOverrideForType(override).build()
            } else if (!initial) player.seekTo(target)
            var okay = false
            while (!ended && !s.failed && now-begin < limit) {
                val p = player.currentPosition
                val matched = track < 0 || (active() == track && sink.pcmBlocks.get() - block >= (if(select) 4 else 2) &&
                    // Renderers timestamp in a separate clock domain. Media3 applies a large
                    // period offset. Count fresh output, not uncorrected absolute timestamps.
                    sink.pcmTimeUs.get() != C.TIME_UNSET)
                val rendered = !video || (stats.first > wanted && frames() - f >= 2)
                if (matched && rendered && p >= target + (if (select) 115 else 52) &&
                    player.playbackState == Player.STATE_READY
                ) { okay = true; break }
                delay(24)
            }
            probes.put(JSONObject().put("p",place).put("at",target).put("got",player.currentPosition)
                .put("a",track).put("active",active()).put("frames",frames()-f).put("pcm",sink.pcmBlocks.get()-block)
                .put("pcmAt",sink.pcmTimeUs.get()/1000).put("first",stats.first).put("ok",okay)
                .put("ended",ended).put("ms",now-begin))
        }
        if (!ended && !s.failed && player.playbackState == Player.STATE_READY) {
            val selected = active()
            sample("start",0,selected)
            if (intent.hasExtra("fpsAt")) {
                require(video && player.isCurrentMediaItemSeekable)
                val target = intent.getLongExtra("fpsAt", 0)
                val track = intent.getIntExtra("sound", selected)
                val span = intent.getLongExtra("period", 12_000).coerceIn(2_500, 45_000)
                require(target in 0..(dur - span - 4_000))
                if (track < 0) {
                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).build()
                    delay(450)
                } else if (track != selected) {
                    require(track in audio.indices)
                    sample("track", player.currentPosition, track, true)
                }
                sample("seek", target, track)
                if (intent.getBooleanExtra("pause", false)) {
                    delay(450)
                    player.pause()
                    delay(150)
                    val held = player.currentPosition
                    delay(500)
                    row.put("pausedProgressMs", player.currentPosition - held)
                    player.play()
                }
                delay(1_200)
                require(player.isPlaying && active() == track)
                val counters = checkNotNull(player.videoDecoderCounters)
                fun snapshot(): List<Int> {
                    counters.ensureUpdated()
                    return listOf(
                        counters.queuedInputBufferCount, counters.renderedOutputBufferCount,
                        counters.droppedBufferCount, counters.skippedOutputBufferCount,
                    )
                }
                val stamps = mutableListOf<Pair<Long, Long>>()
                // Media3 invokes this listener on the playback thread.
                player.setVideoFrameMetadataListener { ptsUs, releaseNs, _, _ ->
                    synchronized(stamps) { stamps.add(ptsUs to releaseNs) }
                }
                val before = snapshot()
                val position = player.currentPosition
                val pcm = sink.pcmBlocks.get()
                val firstPcm = sink.pcmTimeUs.get()
                report("measure target=$target period=$span track=" + active())
                val begin = now
                delay(span)
                val elapsed = now - begin
                val after = snapshot()
                val pairs = synchronized(stamps) { stamps.toList() }
                val reversed = pairs.zipWithNext().count { (a, b) -> b.first < a.first }
                val played = player.currentPosition - position
                if (track >= 0) row.put("pcmProgressUs", sink.pcmTimeUs.get() - firstPcm)
                row.put("reversedPts", reversed).put("speed", player.playbackParameters.speed)
                row.put("fpsAt", target).put("track", active()).put("sampleMs", elapsed)
                    .put("positionMs", position).put("playedMs", played)
                    .put("pcm", sink.pcmBlocks.get() - pcm).put("codecs", JSONArray(stats.codecs))
                    .put("counts", JSONArray(after.indices.map { after[it] - before[it] }))
                    .put("ptsUs", JSONArray(pairs.map { it.first }))
                    .put("releaseNs", JSONArray(pairs.map { it.second }))
                when {
                    s.failed || ended || !player.isPlaying -> row.put("error", "Sampling interrupted")
                    active() != track || (track >= 0 && sink.pcmBlocks.get() == pcm) ->
                        row.put("error", "Missing selected audio")
                    pairs.size < 2 -> row.put("error", "No continuous video")
                    reversed > 0 -> row.put("error", "Non-monotonic presentation timestamps")
                }
                return
            }
            // Measure actual startup before waiting for optional duration inspection.
            val initialElapsed = now - start
            row.put("startupMs", initialElapsed)
            val waiting = s.inspectingLength
            while (s.inspectingLength && now - start - initialElapsed < 8000) delay(24)
            s.updateTime()
            if (waiting || dur != s.duration) {
                row.put("declaredMs",dur).put("adjustmentMs",now - start - initialElapsed)
                dur = s.duration
                row.put("duration",dur)
            }
            if (!ended && !s.failed && player.isCurrentMediaItemSeekable && dur > 4000) {
                sample("mid",dur/2,selected)
            }
            for ((ix,g) in audio.withIndex()) {
                if (s.failed || ended) break
                if (ix != selected && g.first.isTrackSupported(g.second,true)) {
                    sample("track",player.currentPosition,ix,true)
                }
            }
            if (!ended && !s.failed && active() != selected && selected >= 0) {
                sample("restore", player.currentPosition, selected, true)
            }
            if (!ended && !s.failed && player.isCurrentMediaItemSeekable && dur > 4000) {
                if (BoundaryProbe.offset > 0) {
                    val boundary = BoundaryProbe.atUs / 1000
                    row.put("boundaryMs", boundary)
                    if (boundary in 3000 until dur - 3000) {
                        sample("beforeSplit", boundary - 2300, selected)
                        // No seek between these two measurements. Require new output
                        // on each side as the decoder crosses the RIFF segment boundary.
                        suspend fun follow(phase: String, target: Long) {
                            val at = player.currentPosition
                            val f = frames()
                            val pcm = sink.pcmBlocks.get()
                            val begin = now
                            var polls = 0
                            var stalled = 0
                            while (!s.failed && !ended && player.currentPosition < target && now - begin < limit) {
                                if (player.playbackState != Player.STATE_READY) stalled++
                                polls++
                                delay(28)
                            }
                            val fresh = frames() - f
                            val blocks = sink.pcmBlocks.get() - pcm
                            val got = player.currentPosition
                            val ok = !s.failed && !ended && got >= target && fresh >= 2 &&
                                (selected < 0 || (blocks >= 2 && active() == selected))
                            probes.put(JSONObject().put("p",phase).put("at",at).put("got",got)
                                .put("a",selected).put("active",active()).put("frames",fresh).put("pcm",blocks)
                                .put("pcmAt",sink.pcmTimeUs.get()/1000).put("first",stats.first).put("ok",ok)
                                .put("stalled",stalled).put("polls",polls).put("ended",ended).put("ms",now-begin))
                        }
                        follow("crossSplit", boundary + 350)
                        follow("afterSplit", boundary + 2100)
                    } else row.put("error", "split_not_mapped")
                }
                val beforeEnd = intent.getIntExtra("beforeEndMs", 12_000).coerceIn(5_000, 180_000)
                sample("end", dur - minOf(dur / 8, beforeEnd.toLong()), selected)
                if (intent.getBooleanExtra("followEnd", false)) {
                    // Stay on the same timeline after the final seek. Keep only the
                    // quantitative output, with a second counter for the last 12 s.
                    val deadline = now + minOf(190_000L, beforeEnd + 20_000L)
                    val at = player.currentPosition
                    val f = frames()
                    val pcm = sink.pcmBlocks.get()
                    var atTwelve = -1
                    var pcmTwelve = -1L
                    var lastFrameAt = at
                    var lastPcmAt = at
                    var seenFrames = f
                    var seenPcm = pcm
                    var polls = 0
                    var stalls = 0
                    while (!ended && !s.failed && now < deadline) {
                        val pos = player.currentPosition
                        if (atTwelve < 0 && pos >= dur - 12_000) {
                            atTwelve = frames()
                            pcmTwelve = sink.pcmBlocks.get().toLong()
                        }
                        if (frames() > seenFrames) {
                            seenFrames = frames()
                            lastFrameAt = pos
                        }
                        if (sink.pcmBlocks.get() > seenPcm) {
                            seenPcm = sink.pcmBlocks.get()
                            lastPcmAt = pos
                        }
                        if (player.playbackState != Player.STATE_READY) stalls++
                        polls++
                        delay(36)
                    }
                    row.put("finish", JSONObject().put("at", at).put("ended", ended)
                        .put("got", player.currentPosition).put("stalls", stalls).put("polls", polls)
                        .put("frames", seenFrames - f).put("pcm", seenPcm - pcm)
                        .put("last12Frames", if (atTwelve < 0) -1 else seenFrames - atTwelve)
                        .put("last12Pcm", if (pcmTwelve < 0) -1L else seenPcm - pcmTwelve)
                        .put("lastFrameAt", lastFrameAt).put("lastPcmAt", lastPcmAt))
                }
            }
        } else if (!s.failed && !ended) row.put("timeout",true)
        if (s.failed || stats.error.isNotEmpty()) row.put("error", stats.error.ifEmpty { "failed" })
        row.put("codecs",JSONArray(stats.codecs)).put("pcmBytes",sink.pcmBytes.get()).put("frames",frames())
        player.removeAnalyticsListener(stats)
    }

    override fun onStop() {
        scan?.cancel()
        session?.close()
        super.onStop()
    }
}
