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
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind

/** Owns a foreground-only player. One item at a time lets each long track resume independently. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class Playback(
    context: Context,
    private val queue: List<Entry>,
    startIndex: Int,
    private val muted: Boolean,
    private val onEnd: () -> Unit,
) : Player.Listener, PlaybackTarget {
    // Test playback must never restore, overwrite or clear a viewer's saved position.
    private val history = if (muted) null else PlaybackHistory.local(context)
    private val locale = context.resources.configuration.locales[0]
    private val sources = MovieSources(context.applicationContext)
    private val excluded = mutableSetOf<String>()
    private var initialAudio = true
    private var restored = false
    private var pendingSound: TrackChoice? = null
    private var baseline = -1
    var confirmedSound by mutableStateOf<TrackChoice?>(null)
        private set
    private val analytics = object : AnalyticsListener {
        override fun onAudioInputFormatChanged(
            eventTime: AnalyticsListener.EventTime, format: Format, decoderReuseEvaluation: DecoderReuseEvaluation?,
        ) {
            val player = engine ?: return
            if (closed) return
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
    var failed by mutableStateOf(false)
        private set
    var choices by mutableStateOf(emptyList<TrackChoice>())
        private set
    val inspectingLength get() = sources.length?.inspecting == true
    private var prepared = false
    private var completed = false
    private var closed = false
    private val app = context.applicationContext

    fun start() {
        if (closed) return
        try {
            if (engine == null) {
                val renderers = DefaultRenderersFactory(app)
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

    private fun open(target: Int) {
        val player = engine ?: return
        if (closed || target !in queue.indices) return
        save()
        prepared = false
        completed = false
        player.stop()
        index = target
        position = 0L
        duration = current.durationMs.coerceAtLeast(0)
        loading = true
        failed = false
        restored = false
        excluded.clear()
        prepare(player, 0, true)
    }

    private fun prepare(player: ExoPlayer, startMs: Long, autoplay: Boolean) {
        initialAudio = true
        pendingSound = null
        confirmedSound = null
        choices = emptyList()
        prepared = false
        loading = true
        if (current.uri == null) return fail()
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverrides()
            // Disabling the track also covers receivers that bypass PCM volume controls.
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, muted)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .build()
        player.setMediaSource(sources.create(current, excluded), startMs)
        player.playWhenReady = autoplay
        playing = autoplay
        player.prepare()
    }

    override fun onPlaybackStateChanged(state: Int) {
        val player = engine ?: return
        if (closed) return
        loading = state == Player.STATE_BUFFERING
        when (state) {
            Player.STATE_BUFFERING, Player.STATE_IDLE -> Unit
            Player.STATE_READY -> {
                sources.length?.afterReady()
                updateTime()
                if (!prepared) {
                    prepared = true
                    if (!restored && duration > 0) {
                        restored = true
                        val resume = history?.restore(current, player.duration.takeIf { it > 0 } ?: duration) ?: 0L
                        if (resume > 0 && player.isCurrentMediaItemSeekable) {
                            player.seekTo(resume)
                            position = resume
                        }
                    }
                }
            }
            Player.STATE_ENDED -> finishItem()
        }
    }

    private fun finishItem() {
        if (completed || closed) return
        completed = true
        prepared = false
        history?.clear(current)
        val next = nextAfterEnd(current.kind, index, count)
        if (next != null) open(next) else onEnd()
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        playing = playWhenReady
        if (!playWhenReady) save()
    }

    override fun onPlayerError(error: PlaybackException) {
        val player = engine ?: return
        if (closed) return
        if (sources.sidecars.isNotEmpty()) {
            // A failed optional load must not strand the primary movie. Every attempt
            // removes at least one source, so a broken movie can never retry forever.
            val failedFile = sources.failedSidecar
                ?: pendingSound?.source?.let { sources.sidecars.getOrNull(it - 1) }
            if (failedFile != null) excluded.add(failedFile.id)
            else excluded.addAll(sources.sidecars.map { it.id })
            val resume = if (player.isCurrentMediaItemSeekable) player.currentPosition.coerceAtLeast(0) else 0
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
        prepared = false
        loading = false
        failed = true
        playing = false
        engine?.pause()
    }

    override fun toggle() {
        if (failed) return start()
        val player = engine ?: return
        if (player.playWhenReady) player.pause() else player.play()
    }

    override fun skip(direction: Int) {
        if (current.kind == Kind.AUDIO) open(index + direction)
    }

    override fun seek(step: Long) {
        val player = engine ?: return
        if (closed || failed || !prepared || duration <= 0 || !player.isCurrentMediaItemSeekable) return
        position = seekPosition(player.currentPosition, step, duration)
        player.seekTo(position)
    }

    fun updateTime() {
        val player = engine ?: return
        if (closed || failed) return
        position = player.currentPosition.coerceAtLeast(0)
        if (player.duration > 0) {
            val ends = sources.length?.ends
            duration = if (ends == null) player.duration else selectedDuration(
                player.duration, ends, player.currentTracks.groups.any { it.type == C.TRACK_TYPE_AUDIO },
                player.audioFormat?.id,
            )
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
        if (prepared && !failed && position >= duration && duration > 0 && duration < player.duration) {
            finishItem()
        }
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
        if (!prepared || closed) return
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
    }

    override fun onTracksChanged(tracks: Tracks) {
        if (closed) return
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
