package org.quiettv.launcher.data

import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn

/** Subscribes only while the UI requests this optional feature. */
class RemoteSessions(context: Context) {
    private val app = context.applicationContext

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observe(): Flow<NowPlaying?> = SessionListener.connected.flatMapLatest {
        val manager = app.getSystemService(MediaSessionManager::class.java)
        if (manager == null || !notificationAccess(app)) {
            flowOf(null)
        } else {
            controllers(manager).flatMapLatest { list ->
                val streams = list.filterNot { it.packageName == app.packageName }.map { changes(it) }
                if (streams.isEmpty()) flowOf(null)
                else combine(streams) { states ->
                    // Keep the system's priority order within each playback state.
                    states.firstOrNull { it?.playing == true } ?: states.firstOrNull { it != null }
                }
            }
        }
    }.distinctUntilChanged { a, b ->
        // Position updates in the same session do not change the controls on screen.
        a != null && b != null && a.source == b.source && a.title == b.title && a.artist == b.artist &&
            a.playing == b.playing && (a.previous == null) == (b.previous == null) &&
            (a.toggle == null) == (b.toggle == null) && (a.next == null) == (b.next == null)
    }.flowOn(Dispatchers.Main.immediate)

    private fun controllers(manager: MediaSessionManager): Flow<List<MediaController>> = callbackFlow {
        val component = listenerId(app)
        val listener = MediaSessionManager.OnActiveSessionsChangedListener { trySend(it.orEmpty()) }
        try {
            manager.addOnActiveSessionsChangedListener(listener, component, Handler(Looper.getMainLooper()))
            trySend(manager.getActiveSessions(component))
        } catch (_: SecurityException) {
            // Access may have been revoked between checking and binding.
            trySend(emptyList())
        }
        awaitClose {
            try {
                manager.removeOnActiveSessionsChangedListener(listener)
            } catch (_: SecurityException) {
                // Already revoked.
            }
        }
    }.conflate()

    private fun changes(controller: MediaController): Flow<NowPlaying?> = callbackFlow {
        val callback = object : MediaController.Callback() {
            override fun onMetadataChanged(metadata: MediaMetadata?) {
                trySend(controller.snapshot())
            }

            override fun onPlaybackStateChanged(state: PlaybackState?) {
                trySend(controller.snapshot())
            }

            override fun onSessionDestroyed() {
                trySend(null)
                close()
            }
        }
        controller.registerCallback(callback, Handler(Looper.getMainLooper()))
        trySend(controller.snapshot())
        awaitClose { controller.unregisterCallback(callback) }
    }.conflate()

    private fun MediaController.snapshot(): NowPlaying? {
        val state = playbackState ?: return null
        val playing = when (state.state) {
            PlaybackState.STATE_PLAYING, PlaybackState.STATE_BUFFERING,
            PlaybackState.STATE_FAST_FORWARDING, PlaybackState.STATE_REWINDING -> true
            PlaybackState.STATE_PAUSED -> false
            else -> return null
        }
        val description = metadata?.description
        val title = description?.title?.toString()?.takeIf(String::isNotBlank)
            ?: queueTitle?.toString()?.takeIf(String::isNotBlank)
            ?: packageName
        val toggle = if (playing) PlaybackState.ACTION_PAUSE else PlaybackState.ACTION_PLAY
        fun command(flags: Long, send: MediaController.TransportControls.() -> Unit): (() -> Unit)? {
            if (state.actions and flags == 0L) return null
            return {
                try {
                    transportControls.send()
                } catch (_: SecurityException) {
                    // A stale button cannot re-enable notification access.
                }
            }
        }
        return NowPlaying(
            source = sessionToken,
            title = title,
            artist = description?.subtitle?.toString().orEmpty(),
            playing = playing,
            previous = command(PlaybackState.ACTION_SKIP_TO_PREVIOUS) { skipToPrevious() },
            toggle = command(toggle or PlaybackState.ACTION_PLAY_PAUSE) { if (playing) pause() else play() },
            next = command(PlaybackState.ACTION_SKIP_TO_NEXT) { skipToNext() },
        )
    }
}
