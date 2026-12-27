package org.quiettv.launcher.player

import android.view.ViewTreeObserver
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Density
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import org.quiettv.launcher.R
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind

@Composable
fun PlayerScreen(
    queue: List<Entry>, startIndex: Int, muted: Boolean,
    fromBeginning: Boolean = false, playAll: Boolean = false, onLiveChannel: (String) -> Unit = {},
    onOpened: (Entry) -> Unit = {}, onQueueEnd: (() -> Unit)? = null, onExit: () -> Unit,
) {
    val initial = queue.getOrNull(startIndex)
    if (initial == null) {
        LaunchedEffect(Unit) { onExit() }
        return
    }

    val latestExit by rememberUpdatedState(onExit)
    val latestEnd by rememberUpdatedState(if (playAll) onQueueEnd ?: onExit else onExit)
    val latestChannel by rememberUpdatedState(onLiveChannel)
    val latestOpened by rememberUpdatedState(onOpened)
    val context = LocalContext.current
    val playback = remember(queue, startIndex, muted, fromBeginning, playAll) {
        if (initial.kind == Kind.PHOTO) null
        else Playback(context, queue, startIndex, muted, fromBeginning, playAll) { latestEnd() }.also { session ->
            session.onLiveChannel = { id -> latestChannel(id) }
            session.onOpened = { entry -> latestOpened(entry) }
        }
    }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, playback) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                playback?.close()
                latestExit()
            }
        }
        owner.lifecycle.addObserver(observer)
        playback?.start()
        onDispose {
            owner.lifecycle.removeObserver(observer)
            playback?.close()
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
        // Use the physical canvas as the reference so TV boxes with different reported densities match.
        val scale = minOf(constraints.maxWidth / 960f, constraints.maxHeight / 540f)
        val density = Density(scale.coerceAtLeast(0.5f), LocalDensity.current.fontScale.coerceIn(0.95f, 1.25f))
        CompositionLocalProvider(LocalDensity provides density) {
            if (playback == null) PhotoViewer(queue, startIndex, onExit) { if (!muted) latestOpened(it) }
            else key(playback) {
                PlaybackViewer(playback) {
                    // A late ENDED event must not start another batch after Back or Stop.
                    if (playback.playAll) playback.close()
                    latestExit()
                }
            }
        }
    }
}

@Composable
private fun PlaybackViewer(session: Playback, onExit: () -> Unit) {
    val latestExit by rememberUpdatedState(onExit)
    val input = remember(session, session.index.takeIf { session.playAll }) {
        PlaybackInput(session) { latestExit() }
    }
    val focus = remember { FocusRequester() }
    val view = LocalView.current
    var showControls by remember { mutableStateOf(true) }
    var showSpinner by remember { mutableStateOf(false) }
    val video = session.current.kind == Kind.VIDEO
    val waiting = session.awaitingQueue

    DisposableEffect(view, session.playing) {
        val previous = view.keepScreenOn
        if (session.playing) view.keepScreenOn = true
        onDispose { view.keepScreenOn = previous }
    }
    // A settings overlay can swallow ACTION_UP without changing the Compose focus tree.
    DisposableEffect(view, input) {
        val observer = view.viewTreeObserver
        val listener = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
            if (!focused) input.cancelPress()
        }
        observer.addOnWindowFocusChangeListener(listener)
        onDispose {
            input.cancelPress()
            if (observer.isAlive) observer.removeOnWindowFocusChangeListener(listener)
        }
    }
    BackHandler { if (session.awaitingQueue) latestExit() else input.back() }
    LaunchedEffect(focus) { focus.requestFocus() }
    LaunchedEffect(input.press) { input.press?.let { input.repeatWhileHeld(it) } }
    LaunchedEffect(session, waiting) {
        if (waiting) {
            input.cancelPress()
            session.close()
            return@LaunchedEffect
        }
        while (true) {
            session.tick()
            delay(250)
        }
    }
    LaunchedEffect(session.loading, waiting) {
        showSpinner = false
        if (session.loading || waiting) {
            delay(600)
            showSpinner = true
        }
    }
    LaunchedEffect(input.lastInteraction, session.index, session.playing, session.loading, input.menuIndex, session.showTrackShortcut) {
        showControls = true
        if (session.playing && !session.loading && input.menuIndex == null) {
            delay(3_500)
            showControls = false
        }
    }
    LaunchedEffect(session.choices.size) { input.syncChoices() }
    LaunchedEffect(session.confirmedSound) {
        if (session.confirmedSound != null) {
            delay(2_500)
            session.clearConfirmation()
        }
    }

    Box(
        Modifier.fillMaxSize()
            .focusRequester(focus)
            .onFocusChanged { if (!it.hasFocus) input.cancelPress() }
            .onPreviewKeyEvent { input.handle(it.nativeKeyEvent) }
            .focusable(),
        contentAlignment = Alignment.Center,
    ) {
        if (waiting) {
            if (showSpinner) CircularProgressIndicator(color = Color.White)
            return@Box
        }
        when {
            session.failed && session.live -> LiveFailure(session, input)
            session.failed && session.unsupportedVideo -> PlaybackError(stringResource(R.string.player_unsupported_video))
            session.failed -> PlaybackError(session.current.title)
            video -> VideoViewer(session, input, showControls)
            else -> AudioViewer(session, input)
        }
        if (showSpinner && !session.failed) CircularProgressIndicator(color = Color.White)
        if (!session.failed && input.menuIndex == null) {
            session.confirmedSound?.let { SoundConfirmed(it, Modifier.align(Alignment.TopStart)) }
        }
        if (input.menuIndex != null && session.choices.isNotEmpty()) {
            TrackMenu(session.choices, input.menuIndex ?: 0, input::choose)
        }
    }
}
