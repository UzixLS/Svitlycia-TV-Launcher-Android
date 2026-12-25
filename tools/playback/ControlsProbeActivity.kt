package org.quiettv.launcher.player

import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.util.Log as MediaLog
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.UsbSource

// These observers exist only inside the disposable diagnostic build. No pointer injection,
// screenshots, external player, exported metadata, direct selection or seek calls.
private val LocalControlsProbe = staticCompositionLocalOf<ControlsProbeActivity?> { null }

@Composable
internal fun BindControlProbe(session: Playback, input: PlaybackInput, show: Boolean) {
    val probe = LocalControlsProbe.current
    SideEffect { probe?.observe(session, input, show) }
}

@Composable
internal fun ProbeTrackMenu(choices: List<TrackChoice>, selected: Int, onChoice: (Int) -> Unit) {
    val probe = LocalControlsProbe.current
    Box(Modifier.fillMaxSize().drawWithContent {
        drawContent()
        probe?.drawnMenu = selected
    }) {
        TrackMenu(choices, selected, onChoice)
    }
}

@Composable
internal fun ProbeSoundConfirmed(choice: TrackChoice, modifier: Modifier) {
    val probe = LocalControlsProbe.current
    SoundConfirmed(choice, modifier.drawWithContent {
        drawContent()
        probe?.drawnSound = choice
    })
}

@androidx.annotation.OptIn(UnstableApi::class)
class ControlsProbeActivity : ComponentActivity() {
    private lateinit var screen: ComposeView
    private lateinit var session: Playback
    private lateinit var input: PlaybackInput
    private var test: Job? = null
    private var controlsVisible = true
    private var codec = "-"
    private var verified = true
    private var backRequested = false
    internal var drawnMenu = -1
    internal var drawnSound: TrackChoice? = null
    private val now get() = SystemClock.elapsedRealtime()
    private class Stop(val reason: String) : RuntimeException()

    private val analytics = object : AnalyticsListener {
        override fun onAudioDecoderInitialized(e: EventTime, name: String, n: Long, ms: Long) {
            codec = name.takeIf { it.matches(Regex("[a-zA-Z0-9._-]{1,96}")) } ?: "-"
        }
    }

    internal fun observe(playback: Playback, controller: PlaybackInput, show: Boolean) {
        if (!::session.isInitialized) playback.engine?.addAnalyticsListener(analytics)
        session = playback
        input = controller
        controlsVisible = show
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MediaLog.setLogLevel(MediaLog.LOG_LEVEL_OFF)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val uri = intent?.data
        if (intent?.component?.className != javaClass.name || uri == null || !valid(uri)) {
            report("stop=rejected")
            return finishAndRemoveTask()
        }
        screen = ComposeView(this)
        setContentView(FrameLayout(this).apply {
            addView(screen, -1, -1)
            addView(View(context).apply {
                setBackgroundColor(Color.BLACK)
                isFocusable = false
            }, -1, -1)
        })
        test = lifecycleScope.launch {
            try {
                withTimeout(180_000L) {
                    val entry = withTimeout(50_000L) {
                        UsbSource(applicationContext).volumes(false).mapNotNull { volumes ->
                            volumes.firstNotNullOfOrNull { find(it.entries, uri) }
                        }.first()
                    }
                    val queue = listOf(entry)
                    screen.setContent {
                        CompositionLocalProvider(LocalControlsProbe provides this@ControlsProbeActivity) {
                            PlayerScreen(queue, 0, muted = true) {
                                if (backRequested) report("viewerExit=back")
                                finishAndRemoveTask()
                            }
                        }
                    }
                    runControls()
                    report("done=${if (verified) 1 else 0}")
                }
            } catch (_: TimeoutCancellationException) {
                report("stop=timeout")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Stop) {
                report("stop=${e.reason}")
            } catch (_: Exception) {
                report("stop=exception")
            } finally {
                finishAndRemoveTask()
            }
        }
    }

    private fun valid(uri: Uri): Boolean {
        if (uri.scheme != "content" || uri.authority != "media" || uri.fragment != null || uri.query != null) return false
        val s = uri.pathSegments
        return s.size == 4 && s[0].isNotBlank() && s[1] == "video" && s[2] == "media" &&
            s[3].toLongOrNull()?.let { it > 0 } == true
    }

    private fun find(entries: List<Entry>, uri: Uri): Entry? {
        for (entry in entries) {
            if (entry.kind == Kind.VIDEO && entry.uri == uri) return entry
            if (entry.kind == Kind.FOLDER) find(entry.children, uri)?.let { return it }
        }
        return null
    }

    private fun report(line: String) {
        android.util.Log.i("QControls", line)
    }

    private suspend fun until(timeout: Long, condition: () -> Boolean): Boolean {
        val deadline = now + timeout
        do {
            if (::session.isInitialized && session.failed) throw Stop("playback")
            if (condition()) return true
            delay(40)
        } while (now < deadline)
        return false
    }

    private fun frames(): Int {
        val counts = session.engine?.videoDecoderCounters ?: return 0
        counts.ensureUpdated()
        return counts.renderedOutputBufferCount
    }

    private fun blocks() = session.probeRenderers.pcmBlocks.get()

    private suspend fun tap(code: Int) {
        if (!hasWindowFocus() || !screen.hasFocus()) throw Stop("focus")
        val down = SystemClock.uptimeMillis()
        val accepted = dispatchKeyEvent(KeyEvent(down, down, KeyEvent.ACTION_DOWN, code, 0))
        delay(55)
        dispatchKeyEvent(KeyEvent(down, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, code, 0))
        if (!accepted) throw Stop("key")
        delay(25)
    }

    private suspend fun open() {
        drawnMenu = -1
        tap(KeyEvent.KEYCODE_DPAD_UP)
        if (!until(2000) { input.menuIndex != null && drawnMenu == input.menuIndex }) throw Stop("menu")
    }

    private fun active(row: TrackChoice): Boolean = session.choices.any {
        it.type == row.type && it.selection == row.selection && it.active
    }

    private suspend fun choose(row: TrackChoice) {
        if (input.menuIndex == null) open()
        val target = session.choices.indexOfFirst { it.type == row.type && it.selection == row.selection }
        if (target < 0 || !row.selectable) throw Stop("changed")
        var remaining = session.choices.size + 1
        while (input.menuIndex != target && remaining-- > 0) {
            val current = input.menuIndex ?: throw Stop("closed")
            tap(if (current < target) KeyEvent.KEYCODE_DPAD_DOWN else KeyEvent.KEYCODE_DPAD_UP)
        }
        if (!until(1500) { input.menuIndex == target && drawnMenu == target }) throw Stop("navigation")
        drawnSound = null
        tap(KeyEvent.KEYCODE_DPAD_CENTER)
        if (!until(6000) { input.menuIndex == null && active(row) }) throw Stop("selection")
    }

    private suspend fun progress(phase: String, index: Int, row: TrackChoice) {
        val video = frames()
        val audio = blocks()
        val ok = until(6000) { frames() - video >= 4 && blocks() - audio >= 3 && active(row) }
        report("phase=$phase row=$index source=${row.source} v=${frames() - video} pcm=${blocks() - audio} codec=$codec")
        if (!ok) verified = false
    }

    private suspend fun verifySound(row: TrackChoice, index: Int) {
        val changed = !active(row)
        choose(row)
        val confirmed = changed && until(6000) {
            session.confirmedSound?.selection == row.selection && drawnSound?.selection == row.selection
        }
        if (changed && !confirmed) verified = false
        report("row=$index changed=$changed confirmed=$confirmed")
        progress("audio", index, row)
        val player = session.engine ?: throw Stop("released")
        if (row.source > 0 && player.isCurrentMediaItemSeekable && player.duration - player.currentPosition > 12_000) {
            val before = player.currentPosition
            tap(KeyEvent.KEYCODE_DPAD_RIGHT)
            if (!until(4000) { player.currentPosition - before >= 7500 && player.isPlaying }) throw Stop("seek")
            report("seekMs=${player.currentPosition - before}")
            progress("seek", index, row)
        } else if (row.source > 0) {
            report("seek=unavailable")
        }
    }

    private suspend fun runControls() {
        if (!until(20_000) {
                ::session.isInitialized && hasWindowFocus() && screen.hasFocus() &&
                    session.engine?.isPlaying == true && frames() >= 3
            }) throw Stop("not_ready")
        if (session.engine?.volume != 0f) throw Stop("volume")
        val audio = session.choices.filter { it.type == C.TRACK_TYPE_AUDIO && it.selectable }
        val text = session.choices.filter { it.type == C.TRACK_TYPE_TEXT }
        report("audio=${audio.size} external=${audio.count { it.source > 0 }} text=${text.size}")
        if (audio.isEmpty()) throw Stop("no_audio")
        if (intent.getBooleanExtra("transport", false)) return verifyTransport(audio)
        if (!until(6500) { !controlsVisible }) throw Stop("controls")
        open()
        val original = audio.indexOfFirst { it.active }
        if (original < 0) throw Stop("no_active")
        if (audio.any { it.source == 0 } && audio[original].source != 0) verified = false
        // Visit all alternatives and then the original track, wrapping once.
        for (step in 1..audio.size) {
            val index = (original + step) % audio.size
            verifySound(audio[index], index)
        }
        if (text.isNotEmpty()) {
            val caption = text.firstOrNull { it.selectable && it.selection != null }
            if (caption != null) choose(caption)
            choose(text.first { it.selection == null })
            report("captions=${if (caption != null) 1 else 0} off=1")
        }
    }

    private suspend fun verifyTransport(audio: List<TrackChoice>) {
        val player = session.engine ?: throw Stop("released")
        if (!until(9000) { !session.inspectingLength }) throw Stop("inspection")
        delay(300)
        val before = player.currentPosition
        val initialFrames = frames()
        val blockCount = blocks()
        tap(KeyEvent.KEYCODE_DPAD_RIGHT)
        if (!until(5000) {
                player.currentPosition - before >= 7800 && player.isPlaying &&
                    frames() > initialFrames + 2 && blocks() > blockCount + 3
            }) throw Stop("seek")
        report("forwardMs=${player.currentPosition - before} video=${frames()-initialFrames} pcm=${blocks()-blockCount} length=${session.duration}")
        val original = audio.first { it.active }
        val alternative = audio.firstOrNull { !it.active }
        if (alternative != null) {
            choose(alternative)
            delay(550)
            report("changedLength=${session.duration}")
            choose(original)
            delay(550)
            report("restoredLength=${session.duration}")
        }
        backRequested = true
        onBackPressedDispatcher.onBackPressed()
        report("finishing=$isFinishing")
    }

    override fun onStop() {
        test?.cancel()
        if (::session.isInitialized) {
            session.engine?.removeAnalyticsListener(analytics)
            session.close()
        }
        super.onStop()
    }
}
