package org.quiettv.launcher.home

import android.os.SystemClock
import android.view.KeyEvent
import android.view.ViewConfiguration
import android.view.ViewTreeObserver
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.*

/** Only catalogue items and app choices opt in. Player and system buttons keep their own rules. */
internal class HoldOk(private val scope: CoroutineScope) {
    private var task: Job? = null
    private var gesture: OkGesture? = null
    private var code = -1
    private var device = -1
    private var start = 0L
    var pressedId by mutableStateOf<String?>(null)
        private set

    fun begin(event: KeyEvent, tap: () -> Unit, hold: () -> Unit, feedbackId: String? = null) {
        if (event.isCanceled || event.repeatCount != 0 || event.action != KeyEvent.ACTION_DOWN) return
        cancel()
        val threshold = ViewConfiguration.getLongPressTimeout().toLong()
        code = event.keyCode
        device = event.deviceId
        start = event.eventTime
        val press = OkGesture(threshold, tap, hold)
        gesture = press
        pressedId = feedbackId
        task = scope.launch {
            delay((start + threshold - SystemClock.uptimeMillis()).coerceAtLeast(0))
            if (gesture === press) {
                pressedId = null
                press.advance(threshold)
            }
        }
    }

    /** At a common ancestor of the old and new focus owners, before either handles the event. */
    fun intercept(event: KeyEvent): Boolean {
        val active = gesture ?: return false
        if (event.keyCode != code || event.deviceId != device) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                pressedId = null
                active.cancel() // keep owning the original key until its release
            }
            return false
        }
        if (event.isCanceled) cancel()
        else when (event.action) {
            KeyEvent.ACTION_DOWN -> active.advance(event.eventTime - start)
            KeyEvent.ACTION_UP -> {
                task?.cancel()
                gesture = null
                pressedId = null
                active.advance(event.eventTime - start, released = true)
            }
        }
        return true
    }

    fun cancel() {
        task?.cancel()
        gesture?.cancel()
        pressedId = null
        gesture = null
    }
}

@Composable
internal fun rememberHoldOk(onFocusLost: () -> Unit = {}): HoldOk {
    val latest by rememberUpdatedState(onFocusLost)
    val scope = rememberCoroutineScope()
    val hold = remember(scope) { HoldOk(scope) }
    val view = LocalView.current
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, view) {
        fun cancelInput() {
            hold.cancel()
            latest()
        }
        val focus = ViewTreeObserver.OnWindowFocusChangeListener { if (!it) cancelInput() }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) cancelInput()
        }
        val tree = view.viewTreeObserver
        tree.addOnWindowFocusChangeListener(focus)
        owner.lifecycle.addObserver(observer)
        onDispose {
            hold.cancel()
            owner.lifecycle.removeObserver(observer)
            if (tree.isAlive) tree.removeOnWindowFocusChangeListener(focus)
        }
    }
    return hold
}
