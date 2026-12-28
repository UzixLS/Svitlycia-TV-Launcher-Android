package org.quiettv.launcher.e2e

import android.app.Activity
import android.app.AlertDialog
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.KeyEvent.*
import android.view.ViewConfiguration
import android.widget.EditText
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.*
import org.quiettv.launcher.MainActivity
import org.quiettv.launcher.data.Volume
import org.quiettv.launcher.home.CatalogNavigator
import org.quiettv.launcher.home.Choice
import org.quiettv.launcher.home.HomeModel
import org.quiettv.launcher.prefs.Preferences

/** Test-only observations of committed compositions. No action callback is invoked here. */
internal object Scene {
    lateinit var activity: MainActivity
    lateinit var model: HomeModel
    var nav: CatalogNavigator? = null
    @Volatile var catalogFocus = false
    var browsing = false
    var catalogPresses = 0
    var nextHomeFrame: CompletableDeferred<Boolean>? = null

    /** Report input ownership on the first submitted Home frame, without waiting for focus. */
    fun observeHome(visible: Boolean) {
        browsing = visible
        if (!visible) return
        val signal = nextHomeFrame ?: return
        nextHomeFrame = null
        check(android.os.Build.VERSION.SDK_INT >= 29)
        val view = activity.window.decorView
        check(view.isHardwareAccelerated)
        view.viewTreeObserver.registerFrameCommitCallback { signal.complete(catalogFocus) }
    }

    var menu: String? = null
    var dialog: AlertDialog? = null
    var fields = emptyList<EditText>()
    var page: Any? = null
    var panel: String? = null
    var choices = emptyList<Choice>()
    var index = -1
    var help = ""
}

private const val TAP_MS = 45L

// All UI and model reads happen on the application's main thread.
internal class Driver {
    val activity get() = Scene.activity
    val model get() = Scene.model
    val nav get() = checkNotNull(Scene.nav)
    val key get() = nav.current.value
    val menu get() = Scene.menu
    val panel get() = Scene.panel
    val choices get() = Scene.choices
    val optionIndex get() = Scene.index
    val option get() = choices.getOrNull(optionIndex)
    var gestures = 0
        private set
    var waiting = "startup"
        private set

    val metrics = linkedMapOf<String, Long>()
    fun metric(name: String, value: Long) {
        require(name.matches(Regex("[a-z_]+")))
        metrics[name] = value
    }

    private var lastMs = -1L
    private var lastRepeats = 0
    private var downHandled = false
    private var upHandled = false
    private var maxTapMs = 0L

    // Sample the window before leaving Main. A missing last gesture means no UP completed.
    fun failureMetrics(owner: Activity) {
        fun flag(name: String, value: Boolean) = metric(name, if (value) 1L else 0L)
        if (lastMs >= 0) {
            metric("last_ms", lastMs)
            metric("last_repeats", lastRepeats.toLong())
            flag("down_handled", downHandled)
            flag("up_handled", upHandled)
        }
        metric("max_tap_ms", maxTapMs)
        flag("tap_long", maxTapMs >= ViewConfiguration.getLongPressTimeout())
        flag("window_focus", owner.hasWindowFocus())
        flag("catalog_focus", Scene.catalogFocus)
        flag("browsing", Scene.browsing)
        flag("touch_mode", owner.window.decorView.isInTouchMode)
        flag("resumed", (owner as? MainActivity)?.lifecycle?.currentState == Lifecycle.State.RESUMED)
    }

    suspend fun until(label: String, timeoutMs: Long = 8000, predicate: () -> Boolean) {
        waiting = label
        val limit = SystemClock.uptimeMillis() + timeoutMs
        while (!predicate()) {
            check(SystemClock.uptimeMillis() < limit) { "Timed out: $label" }
            delay(24)
        }
    }

    suspend fun load(volumes: List<Volume>, prefs: Preferences = Preferences(language = "en")) {
        model.update(prefs)
        model.fixtureVolumes(volumes)
        until("catalogue") { model.volumes.take(volumes.size) == volumes && model.prefs == prefs }
        home()
    }

    suspend fun home() {
        val prior = model.homeRequest
        activity.startActivity(homeIntent(activity))
        until("HOME intent") { model.homeRequest > prior && activity.hasWindowFocus() }
        until("HOME selection") { menu == null && model.player == null && key == nav.structure.start }
        delay(140)
    }

    suspend fun tap(code: Int) = hold(code, TAP_MS, false)

    suspend fun hold(code: Int, ms: Long, repeats: Boolean = true, beforeUp: () -> Unit = {}) {
        until("focus before key $code") { activity.hasWindowFocus() }
        val start = SystemClock.uptimeMillis()
        fun event(action: Int, repeat: Int = 0) =
            KeyEvent(start, SystemClock.uptimeMillis(), action, code, repeat)
        gestures++
        val down = event(ACTION_DOWN)
        val handled = activity.dispatchKeyEvent(down)
        var repeat = 0
        if (repeats && ms > 400) {
            delay(400)
            while (SystemClock.uptimeMillis() < start + ms - 45) {
                activity.dispatchKeyEvent(event(ACTION_DOWN, ++repeat))
                delay(48)
            }
        }
        delay((start + ms - SystemClock.uptimeMillis()).coerceAtLeast(0))
        beforeUp()
        val up = event(ACTION_UP)
        upHandled = activity.dispatchKeyEvent(up)
        downHandled = handled
        lastRepeats = repeat
        lastMs = up.eventTime - down.eventTime
        if (!repeats && ms == TAP_MS) maxTapMs = maxOf(maxTapMs, lastMs)
        delay(110)
    }

    suspend fun choose(id: String) {
        until("option $id") { choices.any { it.id == id } }
        var remaining = choices.size + 1
        while (option?.id != id) {
            check(remaining-- > 0) { "Could not reach $id" }
            val i = choices.indexOfFirst { it.id == id }
            check(i >= 0)
            val previous = optionIndex
            tap(if (previous < i) KEYCODE_DPAD_DOWN else KEYCODE_DPAD_UP)
            until("selection moving to $id") { optionIndex != previous }
        }
        tap(KEYCODE_DPAD_CENTER)
    }

    suspend fun type(vararg values: String) {
        until("native text input") { Scene.dialog?.isShowing == true && Scene.fields.size == values.size }
        Scene.fields.zip(values).forEach { (field, value) -> field.setText(value) }
        checkNotNull(Scene.dialog).getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        until("dialog dismissed") { Scene.dialog?.isShowing != true }
    }
}

private fun homeIntent(context: android.content.Context) = Intent(Intent.ACTION_MAIN)
    .addCategory(Intent.CATEGORY_HOME).setClass(context, MainActivity::class.java)
    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

/** One instrumentation process per scenario. The host checks both the name and the final result. */
class Runner : Instrumentation() {
    private lateinit var scenario: String

    override fun onCreate(arguments: Bundle?) {
        scenario = arguments?.getString("case").orEmpty()
        if (scenario == "smb_wire") {
            val port = requireNotNull(arguments?.getString("port")).toInt()
            require(port in 1024..65535)
            Share.wirePort = port
        }
        start()
    }

    override fun onStart() {
        val driver = Driver()
        var success = false
        try {
            val cases = listOf(homeCases, playerCases, sourceCases)
            val test = cases.single { scenario in it }.getValue(scenario)
            val launched = startActivitySync(homeIntent(targetContext))
            runBlocking(Dispatchers.Main) {
                try {
                    launched.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    withTimeout(90_000) {
                        driver.until("first Home composition", 15_000) {
                            launched.hasWindowFocus() && Scene.nav != null && driver.model.prefs.language == "en"
                        }
                        delay(250)
                        test(driver)
                        check(driver.gestures > 0)
                        driver.until("return to launcher") { launched.hasWindowFocus() && driver.model.player == null }
                        success = true
                    }
                } finally {
                    if (!success) driver.failureMetrics(launched)
                }
            }
        } catch (failure: Throwable) {
            val trace = failure.stackTrace.filter { it.className.startsWith("org.quiettv.launcher") }
                .take(5).joinToString(" ") { "${it.fileName}:${it.lineNumber}" }
            sendStatus(1, Bundle().apply {
                val reason = failure.message?.takeIf { it.matches(Regex("[a-z_]+")) }.orEmpty()
                putString("diagnostic", "${failure.javaClass.simpleName} $reason during ${driver.waiting} at $trace")
            })
        }
        finish(if (success) Activity.RESULT_OK else Activity.RESULT_CANCELED, Bundle().apply {
            for ((name, value) in driver.metrics) putLong("measure_$name", value)
            putString("result", (if (success) "PASS" else "FAIL") + " $scenario ${driver.gestures}")
        })
    }
}
