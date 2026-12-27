package org.quiettv.launcher.player

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.analytics.AnalyticsListener
import org.quiettv.launcher.iptv.IptvException
import org.quiettv.launcher.iptv.StreamIssue
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind

/** A missing track list during preparation is not a verdict about decoder support. */
internal fun unsupportedFileVideo(
    kind: Kind, live: Boolean, hasVideo: Boolean, selected: Boolean, supported: Boolean,
): Boolean = kind == Kind.VIDEO && !live && hasVideo && !selected && !supported

/** Owns a foreground-only player. One item at a time lets each long track resume independently. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class Playback(
    context: Context,
    private val queue: List<Entry>,
    startIndex: Int,
    private val muted: Boolean,
    fromBeginning: Boolean = false,
    playAll: Boolean = false,
    private val onEnd: () -> Unit,
) : Player.Listener, PlaybackTarget {
    val playAll = playAll && !queue[startIndex].isLiveChannel() &&
        (queue[startIndex].kind == Kind.VIDEO || queue[startIndex].kind == Kind.AUDIO)
    // Test playback must never restore, overwrite or clear a viewer's saved position.
    private val history = if (muted || queue[startIndex].isLiveChannel()) null else PlaybackHistory.local(context)
    var onLiveChannel: (String) -> Unit = {}
    var onOpened: (Entry) -> Unit = {}
    private val opened = OpenGate()
    private val locale = context.resources.configuration.locales[0]
    private val sources = MovieSources(context.applicationContext)
    private val excluded = mutableSetOf<String>()
    private var videoSource: MediaSource? = null
    private var vp6Retry: Vp6Retry? = null
    private var videoRetry: SoftwareVideoRetry? = null
    private val stall = VideoStallGuard()
    private val pendingSeek = PendingSeek()
    private var initialAudio = true
    private var restored = false
    private var restart = RestartGate(fromBeginning && (this.playAll || queue[startIndex].kind == Kind.VIDEO)) {
        history?.clear(current)
    }
    private var pendingSound: TrackChoice? = null
    private var baseline = -1
    var confirmedSound by mutableStateOf<TrackChoice?>(null)
        private set
    private val analytics = object : AnalyticsListener {
        override fun onRenderedFirstFrame(
            eventTime: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long,
        ) = rendered(eventTime, video = true)

        override fun onAudioPositionAdvancing(
            eventTime: AnalyticsListener.EventTime, playoutStartSystemTimeMs: Long,
        ) = rendered(eventTime, video = false)

        override fun onAudioInputFormatChanged(
            eventTime: AnalyticsListener.EventTime, format: Format, decoderReuseEvaluation: DecoderReuseEvaluation?,
        ) {
            val player = engine ?: return
            if (closed || playAll && (failed || completed || !player.owns(eventTime))) return
            if (player.currentTracks.groups.any { it.isAdaptiveSupported && it.type == C.TRACK_TYPE_AUDIO }) {
                refreshChoices(player.currentTracks, format.id)
            }
            if (pendingSound != null) baseline = renderedAudio()
        }
    }
    override var index by mutableIntStateOf(startIndex)
        private set
    override val current get() = queue[index]
    val count get() = queue.size
    var engine by mutableStateOf<ExoPlayer?>(null)
        private set
    var position by mutableLongStateOf(0L)
        private set
    var duration by mutableLongStateOf(0L)
        private set
    override var playing by mutableStateOf(true)
        private set
    var loading by mutableStateOf(true)
        private set
    var streamIssue by mutableStateOf<StreamIssue?>(null)
        private set
    var unsupportedVideo by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    var choices by mutableStateOf(emptyList<TrackChoice>())
        private set
    val inspectingLength get() = sources.length?.inspecting == true
    private var prepared = false
    private var completed by mutableStateOf(false)
    val awaitingQueue get() = playAll && completed
    private var closed = false
    private val app = context.applicationContext

    fun start() {
        if (closed || awaitingQueue) return
        try {
            if (engine == null) {
                val renderers = QuietRenderers(app).also { it.localVideo = !live && current.kind == Kind.VIDEO }
                    .also {
                        vp6Retry = it.vp6Retry
                        videoRetry = it.videoRetry
                    }
                    .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
                engine = ExoPlayer.Builder(app, renderers).build().apply {
                    volume = if (muted) 0f else 1f
                    // Route focus acquisition, transient suppression and permanent loss through Media3.
                    setAudioAttributes(AudioAttributes.DEFAULT, !muted)
                    setHandleAudioBecomingNoisy(!muted)
                    addListener(this@Playback)
                    addAnalyticsListener(analytics)
                }
            }
            open(index)
        } catch (_: RuntimeException) {
            fail()
        }
    }

    private fun open(target: Int, automatic: Boolean = false) {
        val player = engine ?: return
        if (closed || target !in queue.indices) return
        save()
        pendingSeek.take()
        prepared = false
        completed = false
        player.stop()
        // Play all is an explicit choice of each file. Ordinary audio autoplay stays out of Recent.
        opened.start(explicit = !muted && (!automatic || playAll))
        videoSource = null
        vp6Retry?.reset()
        videoRetry?.reset()
        stall.reset()
        val changed = index != target
        index = target
        if (playAll) restart = restart.forSequence(changed)
        if (changed && live) onLiveChannel(current.id)
        position = 0L
        duration = if (live) 0L else current.durationMs.coerceAtLeast(0)
        loading = true
        failed = false
        unsupportedVideo = false
        streamIssue = null
        restored = false
        excluded.clear()
        try {
            prepare(player, 0, true)
        } catch (_: RuntimeException) {
            // Opening a later source can fail synchronously, including inside the ENDED callback.
            fail()
        }
    }

    private fun prepare(player: ExoPlayer, startMs: Long, autoplay: Boolean) {
        initialAudio = true
        pendingSound = null
        confirmedSound = null
        choices = emptyList()
        prepared = false
        restart.preparing()
        opened.preparing()
        loading = true
        if (!live && current.uri == null) return fail()
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverrides()
            // Disabling the track also covers receivers that bypass PCM volume controls.
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, muted)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .build()
        val source = sources.create(current, excluded)
        videoSource = source.takeIf { current.kind == Kind.VIDEO }
        // The default position is the live edge for HLS. Passing zero can start at the DVR window's beginning.
        if (live) player.setMediaSource(source) else player.setMediaSource(source, startMs)
        player.playWhenReady = autoplay
        playing = autoplay
        player.prepare()
    }

    override fun onPlaybackStateChanged(state: Int) {
        val player = engine ?: return
        if (closed || unsupportedVideo) return
        if (playAll && (failed || completed || player.playerError != null || state != player.playbackState)) return
        stall.reset()
        loading = state == Player.STATE_BUFFERING
        when (state) {
            Player.STATE_BUFFERING, Player.STATE_IDLE -> Unit
            Player.STATE_READY -> {
                if (pendingSeek.target != null) {
                    updateTime()
                    finishSeek()
                    if (player.playbackState != Player.STATE_READY) return
                }
                sources.length?.afterReady()
                updateTime()
                if (!prepared) {
                    prepared = true
                    restart.ready()
                    if (!live && !restored && !restart.requested && duration > 0) {
                        restored = true
                        val resume = history?.restore(current, player.duration.takeIf { it > 0 } ?: duration) ?: 0L
                        if (resume > 0 && player.isCurrentMediaItemSeekable) {
                            player.seekTo(resume)
                            position = resume
                        }
                    }
                }
                confirmOpen()
            }
            Player.STATE_ENDED -> if (live) fail() else finishItem()
        }
    }

    private fun finishItem() {
        if (completed || closed || failed) return
        completed = true
        prepared = false
        if (restart.canWrite) history?.clear(current)
        val next = queueNeighbour(queue, index, 1, playAll)
        if (next != null) open(next, automatic = true) else onEnd()
    }

    // Renderers may still report the previous file or channel after a transition.
    private fun ExoPlayer.owns(event: AnalyticsListener.EventTime): Boolean {
        val timeline = currentTimeline
        if (timeline.isEmpty) return false
        val period = event.mediaPeriodId?.periodUid
        return if (period == null) event.timeline === timeline else timeline.getIndexOfPeriod(period) != C.INDEX_UNSET
    }

    private fun rendered(event: AnalyticsListener.EventTime, video: Boolean) {
        val player = engine ?: return
        if (muted || closed || failed || completed || player.playerError != null || !player.owns(event)) return
        // Only output belonging to this item can supersede its previous bookmark.
        if (playAll && video == (current.kind == Kind.VIDEO)) restart.frame()
        if (playAll && video) vp6Retry?.rendered()
        opened.rendered(video)
        confirmOpen()
    }

    override fun onSurfaceSizeChanged(width: Int, height: Int) = stall.reset()

    override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) = stall.reset()

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int,
    ) = stall.reset()

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        stall.reset()
        if (isPlaying) confirmOpen()
    }

    private fun confirmOpen() {
        val player = engine ?: return
        if (muted || closed || !prepared || failed || player.playerError != null) return
        val tracks = player.currentTracks
        val video = current.kind == Kind.VIDEO && tracks.isTypeSelected(C.TRACK_TYPE_VIDEO)
        val audioOnly = tracks.isTypeSelected(C.TRACK_TYPE_AUDIO) &&
            (current.kind == Kind.AUDIO || live && !tracks.containsType(C.TRACK_TYPE_VIDEO))
        if (opened.consume(player.isPlaying, video, audioOnly)) onOpened(current)
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (playAll && (closed || awaitingQueue || engine?.playWhenReady != playWhenReady)) return
        playing = playWhenReady
        if (!playWhenReady) save()
    }

    override fun onRenderedFirstFrame() {
        if (playAll) return // See rendered(), which also verifies the media period.
        if (!closed && !failed) restart.frame()
        vp6Retry?.rendered()
    }

    private fun requestVp6(player: ExoPlayer, error: ExoPlaybackException): Boolean {
        val policy = vp6Retry ?: return false
        val counters = player.videoDecoderCounters
        counters?.ensureUpdated()
        return !live && policy.request(error.type, error.errorCode, error.rendererName, error.rendererFormat,
            counters?.renderedOutputBufferCount ?: 0) { Vp6Native.available }
    }

    /** Keep the player, source, selected audio/subtitles and playback state. Only the decoder changes. */
    private fun retryVideo(player: ExoPlayer, error: ExoPlaybackException?): Boolean {
        val source = videoSource ?: return false
        val resume = pendingSeek.target ?: player.currentPosition.takeIf { it > 0L } ?: position
        if (!live && resume > 0 && !player.isCurrentMediaItemSeekable) return false
        val accepted = when {
            error == null -> videoRetry?.requestStall(player.videoFormat ?: return false)
            error.rendererFormat?.sampleMimeType == FLV_VP6_MIME -> requestVp6(player, error)
            else -> videoRetry?.request(error)
        }
        if (accepted != true) return false
        pendingSeek.take()
        // Back or a second failure during buffering must keep the last good position.
        if (prepared && !live && restart.canWrite && resume in 1 until duration) {
            history?.save(current, resume, player.duration.takeIf { it > 0 } ?: duration)
        }
        prepared = false
        loading = true
        stall.reset()
        fun restartSource() {
            if (closed || engine !== player || videoSource !== source || player.playerError !== error) return
            try {
                val autoplay = player.playWhenReady
                if (error == null) player.stop()
                loading = true
                opened.preparing()
                restart.preparing()
                if (pendingSound != null) baseline = -1
                if (live) player.setMediaSource(source) else player.setMediaSource(source, resume)
                player.playWhenReady = autoplay
                player.prepare()
            } catch (_: RuntimeException) {
                fail()
            }
        }
        // Media3 still dispatches IDLE after the error. A new channel or a closed viewer cancels the retry.
        if (error == null) restartSource() else android.os.Handler(player.applicationLooper).post { restartSource() }
        return true
    }

    override fun onPlayerError(error: PlaybackException) {
        val player = engine ?: return
        if (closed || awaitingQueue || unsupportedVideo || player.playerError !== error) return
        if (error.type == ExoPlaybackException.TYPE_RENDERER &&
            error.rendererName == "MediaCodecVideoRenderer"
        ) {
            // A video decoder failure does not implicate the external soundtrack.
            if (!retryVideo(player, error)) {
                save()
                fail()
            }
            return
        }
        if (live) {
            streamIssue = generateSequence<Throwable>(error) { it.cause }.take(8)
                .filterIsInstance<IptvException>().firstNotNullOfOrNull { it.stream }
            return fail()
        }
        if (sources.sidecars.isNotEmpty()) {
            // A failed optional load must not strand the primary movie. Every attempt
            // removes at least one source, so a broken movie can never retry forever.
            val failedFile = sources.failedSidecar
                ?: pendingSound?.source?.let { sources.sidecars.getOrNull(it - 1) }
            if (failedFile != null) excluded.add(failedFile.id)
            else excluded.addAll(sources.sidecars.map { it.id })
            if (pendingSeek.target != null) save()
            val target = pendingSeek.take() ?: player.currentPosition
            val resume = if (player.isCurrentMediaItemSeekable) target.coerceAtLeast(0) else 0
            val autoplay = player.playWhenReady
            val item = index
            prepared = false
            loading = true
            android.os.Handler(player.applicationLooper).post {
                if (!closed && index == item && player.playerError === error) {
                    try {
                        prepare(player, resume, autoplay)
                    } catch (_: RuntimeException) {
                        fail()
                    }
                }
            }
            return
        }
        save()
        fail()
    }

    private fun fail() {
        pendingSeek.take()
        prepared = false
        loading = false
        failed = true
        playing = false
        engine?.pause()
    }

    override fun toggle() {
        if (closed || awaitingQueue) return
        if (failed || live && !playing) return start()
        val player = engine ?: return
        if (player.playWhenReady) player.pause() else player.play()
    }

    override fun skip(direction: Int) {
        if (closed || awaitingQueue) return
        if (live) {
            val next = channelIndex(index, count, direction)
            if (next != index && queue[next].isLiveChannel()) {
                try { open(next) } catch (_: RuntimeException) { fail() }
            }
        } else queueNeighbour(queue, index, direction, playAll)?.let { open(it) }
    }

    override fun seek(step: Long) = seek(step, held = false)

    override fun seekHeld(step: Long) = seek(step, held = true)

    private fun seek(step: Long, held: Boolean) {
        val player = engine ?: return
        if (live || closed || failed || !prepared || duration <= 0 || !player.isCurrentMediaItemSeekable) return
        // Repeated seekTo calls during a slow network read can starve video output.
        // Advance the visible clock now, but let the in-flight seek produce a frame.
        val defer = held && player.playbackState == Player.STATE_BUFFERING
        position = pendingSeek.move(player.currentPosition, step, duration, defer)
        if (!defer) player.seekTo(position)
    }

    override fun finishSeek() {
        val target = pendingSeek.take() ?: return
        val player = engine ?: return
        if (!live && prepared && !closed && !failed && player.isCurrentMediaItemSeekable) {
            player.seekTo(target)
        }
    }

    fun updateTime() {
        val player = engine ?: return
        if (closed || failed) return
        if (!live && player.duration > 0) {
            val ends = sources.length?.ends
            duration = if (ends == null) player.duration else selectedDuration(
                player.duration, ends, player.currentTracks.groups.any { it.type == C.TRACK_TYPE_AUDIO },
                player.audioFormat?.id,
            )
        }
        if (!live) {
            // An asynchronous track-length correction can shorten the playable range.
            pendingSeek.constrain(duration)
            position = pendingSeek.target ?: player.currentPosition.coerceAtLeast(0)
        }
        val request = pendingSound ?: return
        if (baseline >= 0 && player.isPlaying && renderedAudio() > baseline &&
            choices.any { it.active && it.selection == request.selection }
        ) {
            confirmedSound = request
            pendingSound = null
        }
    }

    // A subtitle or a different audio track can inflate the Matroska segment length.
    // End only after the video and the currently selected sound have both finished.
    fun tick() {
        updateTime()
        val player = engine ?: return
        if (!live && prepared && !failed && position >= duration && duration > 0 && duration < player.duration) {
            finishItem()
        } else checkVideoOutput(player)
    }

    private fun checkVideoOutput(player: ExoPlayer) {
        if (closed || live || !prepared || failed || videoSource == null || videoRetry?.active != false) return
        val format = player.videoFormat
        val counters = player.videoDecoderCounters
        if (format == null || counters == null || !format.frameRate.isFinite() || format.frameRate < 5f ||
            !player.isPlaying ||
            !player.isCurrentMediaItemSeekable || duration - position < 3_000 ||
            player.surfaceSize.width <= 0 || player.surfaceSize.height <= 0
        ) return stall.reset()
        counters.ensureUpdated()
        if (stall.sample(
                android.os.SystemClock.elapsedRealtime(), position, counters.queuedInputBufferCount,
                counters.renderedOutputBufferCount, counters.skippedOutputBufferCount, counters.droppedBufferCount,
                player.totalBufferedDuration, player.isPlaying, player.playbackState == Player.STATE_READY,
            )
        ) retryVideo(player, null)
    }

    private fun renderedAudio(): Int {
        val counts = engine?.audioDecoderCounters ?: return 0
        counts.ensureUpdated()
        return counts.renderedOutputBufferCount
    }

    fun clearConfirmation() {
        confirmedSound = null
    }

    private fun save() {
        if (live || !prepared || closed || !restart.canWrite) return
        updateTime()
        if (position >= duration) history?.clear(current)
        else history?.save(current, position, engine?.duration?.takeIf { it > 0 } ?: duration)
    }

    fun close() {
        if (closed) return
        save()
        closed = true
        sources.length?.cancel()
        engine?.removeListener(this)
        engine?.removeAnalyticsListener(analytics)
        engine?.release()
        engine = null
        videoSource = null
        vp6Retry = null
        videoRetry = null
    }

    override fun onTracksChanged(tracks: Tracks) {
        stall.reset()
        if (closed || awaitingQueue || unsupportedVideo) return
        val player = engine
        if (playAll && (failed || player == null || player.playerError != null || player.currentTracks != tracks)) return
        if (player != null && videoSource != null && player.playerError == null &&
            player.playbackState != Player.STATE_IDLE && player.currentTracks == tracks &&
            C.TRACK_TYPE_VIDEO !in player.trackSelectionParameters.disabledTrackTypes &&
            unsupportedFileVideo(current.kind, live, tracks.containsType(C.TRACK_TYPE_VIDEO) ||
                (sources.declaredVideo && tracks.containsType(C.TRACK_TYPE_AUDIO)),
                tracks.isTypeSelected(C.TRACK_TYPE_VIDEO), tracks.isTypeSupported(C.TRACK_TYPE_VIDEO))
        ) {
            // Some files otherwise play only their audio, with no error from the renderer.
            unsupportedVideo = true
            choices = emptyList()
            fail()
            player.stop()
            return
        }
        refreshChoices(tracks, engine?.audioFormat?.id)
        if (initialAudio && choices.any { it.type == C.TRACK_TYPE_AUDIO }) {
            initialAudio = false
            if (sources.sidecars.isNotEmpty()) {
                preferredSound(choices)?.takeUnless { it.active }?.let(::applyTrack)
            }
        }
    }

    private fun refreshChoices(tracks: Tracks, audioFormatId: String?) {
        choices = buildList {
            for (type in listOf(C.TRACK_TYPE_AUDIO, C.TRACK_TYPE_TEXT)) {
                if (muted && type == C.TRACK_TYPE_AUDIO) continue
                addAll(trackChoices(tracks, type, current.title, sources.sidecars, locale, audioFormatId))
            }
        }
    }

    val showTrackShortcut: Boolean
        get() = choices.size > 1 || choices.any { !it.selectable }

    fun select(choice: TrackChoice) {
        if (muted && choice.type == C.TRACK_TYPE_AUDIO) return
        if (closed || failed || !choice.selectable || choice.active || choice !in choices) return
        if (choice.type == C.TRACK_TYPE_AUDIO) {
            confirmedSound = null
            pendingSound = choice
            baseline = -1
        }
        applyTrack(choice)
    }

    private fun applyTrack(choice: TrackChoice) {
        val player = engine ?: return
        val builder = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(choice.type)
            .setTrackTypeDisabled(choice.type, choice.selection == null)
        choice.selection?.let { builder.setOverrideForType(it) }
        player.trackSelectionParameters = builder.build()
    }
}
