package org.quiettv.launcher.player

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.DefaultTrackNameProvider
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind

internal data class TrackChoice(
    val type: Int,
    val name: String,
    val selection: TrackSelectionOverride?,
    val active: Boolean,
)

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
    private val names = DefaultTrackNameProvider(context.resources)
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
    private var prepared = false
    private var closed = false
    private val app = context.applicationContext

    fun start() {
        if (closed) return
        try {
            if (engine == null) {
                val mediaSources = DefaultMediaSourceFactory(app, AviExtractorsFactory())
                engine = ExoPlayer.Builder(app).setMediaSourceFactory(mediaSources).build().apply {
                    volume = if (muted) 0f else 1f
                    // Route focus acquisition, transient suppression and permanent loss through Media3.
                    setAudioAttributes(AudioAttributes.DEFAULT, !muted)
                    setHandleAudioBecomingNoisy(!muted)
                    addListener(this@Playback)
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
        player.stop()
        index = target
        position = 0L
        duration = current.durationMs.coerceAtLeast(0)
        loading = true
        failed = false
        choices = emptyList()
        val uri = current.uri ?: return fail()
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverrides()
            // Disabling the track also covers receivers that bypass PCM volume controls.
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, muted)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .build()
        player.setMediaItem(MediaItem.fromUri(uri))
        player.playWhenReady = true
        playing = true
        player.prepare()
    }

    override fun onPlaybackStateChanged(state: Int) {
        val player = engine ?: return
        if (closed) return
        loading = state == Player.STATE_BUFFERING
        when (state) {
            Player.STATE_BUFFERING, Player.STATE_IDLE -> Unit
            Player.STATE_READY -> {
                updateTime()
                if (!prepared) {
                    prepared = true
                    if (duration > 0) {
                        val resume = history?.restore(current, duration) ?: 0L
                        if (resume > 0 && player.isCurrentMediaItemSeekable) {
                            player.seekTo(resume)
                            position = resume
                        }
                    }
                }
            }
            Player.STATE_ENDED -> {
                prepared = false
                history?.clear(current)
                val next = nextAfterEnd(current.kind, index, count)
                if (next != null) open(next) else onEnd()
            }
        }
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        playing = playWhenReady
        if (!playWhenReady) save()
    }

    override fun onPlayerError(error: PlaybackException) {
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
        if (player.duration > 0) duration = player.duration
    }

    private fun save() {
        if (!prepared || closed) return
        updateTime()
        history?.save(current, position, duration)
    }

    fun close() {
        if (closed) return
        save()
        closed = true
        engine?.removeListener(this)
        engine?.release()
        engine = null
    }

    override fun onTracksChanged(tracks: Tracks) {
        choices = buildList {
            for (type in listOf(C.TRACK_TYPE_AUDIO, C.TRACK_TYPE_TEXT)) {
                if (muted && type == C.TRACK_TYPE_AUDIO) continue
                val options = tracks.groups.filter { it.type == type }.flatMap { group ->
                    (0 until group.length).filter(group::isTrackSupported).map { track ->
                        TrackChoice(
                            type,
                            names.getTrackName(group.getTrackFormat(track)),
                            TrackSelectionOverride(group.mediaTrackGroup, track),
                            group.isTrackSelected(track),
                        )
                    }
                }
                if (type == C.TRACK_TYPE_TEXT && options.isNotEmpty()) {
                    add(TrackChoice(type, "", null, options.none { it.active }))
                }
                if (type == C.TRACK_TYPE_TEXT || options.size > 1) addAll(options)
            }
        }
    }

    fun select(choice: TrackChoice) {
        if (muted && choice.type == C.TRACK_TYPE_AUDIO) return
        val player = engine ?: return
        val builder = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(choice.type)
            .setTrackTypeDisabled(choice.type, choice.selection == null)
        choice.selection?.let { builder.setOverrideForType(it) }
        player.trackSelectionParameters = builder.build()
    }
}
