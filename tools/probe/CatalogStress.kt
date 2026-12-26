package org.quiettv.launcher.home

import android.os.Debug
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import kotlinx.coroutines.delay
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.Volume
import org.quiettv.launcher.data.VolumeStatus

/** Synthetic sources and injected Activity events only. Never opens a real media item. */
internal suspend fun stressCatalog(
    activity: ComponentActivity, model: HomeModel, count: Int, cycles: Int,
    select: (String) -> Unit, focus: () -> String,
) {
    fun log(value: String) = Log.i("QTVProbe", "stress $value")
    val other = Volume("usb:probe", "Sample drive", VolumeStatus.READY,
        List(count) { Entry("item$it", "Sample $it", Kind.VIDEO) })
    val left = Probe.fixture(count).single()
    val key = "item:bench:A"
    val memory = Runtime.getRuntime()
    fun sample(i: Int) {
        log("cycle=$i pssKiB=${Debug.getPss()} heapKiB=${(memory.totalMemory() - memory.freeMemory()) / 1024}")
    }
    fun keyEvent(code: Int, press: Long = SystemClock.uptimeMillis(), repeat: Int = 0, release: Boolean = true) {
        activity.dispatchKeyEvent(KeyEvent(press, SystemClock.uptimeMillis(), KeyEvent.ACTION_DOWN, code, repeat))
        if (release) activity.dispatchKeyEvent(KeyEvent(press, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, code, 0))
    }
    val right = if (model.prefs.grid) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_DOWN
    var iteration = 0
    try {
        model.fixtureVolumes(listOf(left, other))
        delay(700)
        select(key)
        delay(300)
        sample(0)
        repeat(cycles) { cycle ->
            iteration = cycle + 1
            check(activity.hasWindowFocus()) { "focus-lost" }
            check(focus() == key && model.player == null) { "initial" }
            keyEvent(KeyEvent.KEYCODE_DPAD_CENTER)
            delay(390)
            val first = focus()
            check(first.startsWith("$key/")) { "open" }
            val pressed = SystemClock.uptimeMillis()
            keyEvent(right, pressed, release = false)
            delay(305)
            repeat(12) {
                keyEvent(right, pressed, it + 1, release = false)
                delay(40)
            }
            activity.dispatchKeyEvent(KeyEvent(pressed, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, right, 0))
            delay(110)
            val selected = focus()
            check(selected.startsWith("$key/") && selected != first) { "hold" }
            model.fixtureVolumes(listOf(left))
            delay(200)
            check(focus() == selected) { "detach" }
            model.fixtureVolumes(listOf(left, other.copy(title = "Sample drive $cycle")))
            delay(240)
            check(focus() == selected) { "reattach" }
            keyEvent(KeyEvent.KEYCODE_BACK)
            delay(350)
            check(focus() == key && model.player == null) { "back" }
            if ((cycle + 1) % 10 == 0 || cycle + 1 == cycles) sample(cycle + 1)
        }
        log("done cycles=$cycles")
    } catch (e: IllegalStateException) {
        log("fail cycle=$iteration at=${e.message}")
    }
}
