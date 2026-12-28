package org.quiettv.launcher.e2e

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.app.AlertDialog
import android.app.Instrumentation
import android.app.KeyguardManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.view.KeyEvent
import android.view.KeyEvent.*
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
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
    // The test copy binds each new activity in onCreate, before setContent. Never pair
    // a replacement window with the previous composition's navigator.
    var current: MainActivity? = null
        private set
    var activity: MainActivity
        get() = checkNotNull(current)
        set(value) {
            current = value
            nav = null
            browsing = false
            catalogFocus = false
            page?.let(::disposePage)
            focusedPage = null
            dialog = null
            fields = emptyList()
            value.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    lateinit var model: HomeModel
    val english get() = ::model.isInitialized && model.prefs.language == "en"
    val resumed get() = current?.let {
        !it.isFinishing && !it.isDestroyed && it.lifecycle.currentState == Lifecycle.State.RESUMED
    } == true
    val focused get() = current?.hasWindowFocus() == true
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
    private var focusedPage: Any? = null
    val optionFocus get() = page != null && focusedPage === page
    var onOptionDown: ((Any, String) -> Unit)? = null

    // Focus can arrive before SideEffect. Late disposal must not clear its successor.
    fun optionFocusChanged(marker: Any, focused: Boolean) {
        if (focused) focusedPage = marker
        else if (focusedPage === marker) focusedPage = null
    }

    fun disposePage(marker: Any) {
        optionFocusChanged(marker, false)
        if (page !== marker) return
        page = null
        panel = null
        choices = emptyList()
        index = -1
        help = ""
    }
}

private const val TAP_MS = 45L

// Only these public commands have diagnostic codes. Never export arbitrary choice IDs.
private val safeChoiceIds = listOf(
    "other", "BACKUP", "export", "import", "pick", "protect", "plain", "savePlain", "retry",
    "cancel", "consent", "replace", "ok", "downloads", "IPTV", "add", "name", "link",
    "interval", "0", "hide", "save", "refresh", "edit", "remove", "confirm", "presets", "enable",
)

private fun choiceCode(id: String?) = safeChoiceIds.indexOf(id.orEmpty()).coerceAtLeast(0).toLong()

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

    private fun flag(name: String, value: Boolean) = metric(name, if (value) 1L else 0L)

    private var lastMs = -1L
    private var lastRepeats = 0
    private var downHandled = false
    private var upHandled = false
    private var maxTapMs = 0L
    private var expectedOption: String? = null
    private var receivedOption = 0L
    private var receivedExpected = false

    // Sample the window before leaving Main. A missing last gesture means no UP completed.
    fun failureMetrics(owner: Activity) {
        if (lastMs >= 0) {
            metric("last_ms", lastMs)
            metric("last_repeats", lastRepeats.toLong())
            flag("down_handled", downHandled)
            flag("up_handled", upHandled)
        }
        metric("max_tap_ms", maxTapMs)
        flag("tap_long", maxTapMs >= ViewConfiguration.getLongPressTimeout())
        val decor = Scene.current?.window?.peekDecorView()
        flag("interactive", owner.getSystemService(PowerManager::class.java)?.isInteractive == true)
        flag("keyguard", owner.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true)
        flag("same_activity", owner === Scene.current)
        flag("launch_destroyed", owner.isDestroyed)
        flag("window_focus", owner.hasWindowFocus())
        flag("resumed", (owner as? MainActivity)?.lifecycle?.currentState == Lifecycle.State.RESUMED)
        flag("current_focus", Scene.focused)
        flag("current_resumed", Scene.resumed)
        flag("attached", decor?.isAttachedToWindow == true)
        flag("visible", decor?.isShown == true && decor.windowVisibility == View.VISIBLE)
        flag("catalog_focus", Scene.catalogFocus)
        flag("browsing", Scene.browsing)
        flag("touch_mode", decor?.isInTouchMode == true)
        flag("option_focus", Scene.optionFocus)
        flag("option_page", Scene.page != null)
        flag("option_dialog", Scene.dialog?.isShowing == true)
        expectedOption?.let { expected ->
            flag("option_expected_present", choices.any { it.id == expected })
            flag("option_expected_selected", option?.id == expected)
            flag("option_receiver", receivedExpected)
            metric("option_expected_id", choiceCode(expected))
            metric("option_received_id", receivedOption)
            metric("option_current_id", choiceCode(option?.id))
        }
    }

    suspend fun firstHome() {
        var sawWindow = false
        var sawNav = false
        var sawEnglish = false
        until("first Home composition", 15_000, onTimeout = {
            metric("startup_timeout", 1)
            metric("launch_gestures", gestures.toLong())
            flag("home_window", Scene.focused)
            flag("home_nav", Scene.nav != null)
            flag("home_en", Scene.english)
            flag("home_window_seen", sawWindow)
            flag("home_nav_seen", sawNav)
            flag("home_en_seen", sawEnglish)
        }) {
            val focused = Scene.focused
            val composed = Scene.nav != null
            val english = Scene.english
            sawWindow = sawWindow || focused
            sawNav = sawNav || composed
            sawEnglish = sawEnglish || english
            focused && composed && english && Scene.resumed
        }
    }

    suspend fun until(
        label: String, timeoutMs: Long = 8000, onTimeout: (() -> Unit)? = null, predicate: () -> Boolean,
    ) {
        waiting = label
        val limit = SystemClock.uptimeMillis() + timeoutMs
        while (!predicate()) {
            check(SystemClock.uptimeMillis() < limit) {
                onTimeout?.invoke()
                "Timed out: $label"
            }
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

    private val optionsReady get() =
        Scene.resumed && Scene.focused && Scene.dialog?.isShowing != true && Scene.optionFocus && option != null

    suspend fun choose(id: String) {
        expectedOption = id
        receivedOption = 0L
        receivedExpected = false
        until("option ready") { optionsReady && choices.any { it.id == id } }
        val marker = checkNotNull(Scene.page)
        var remaining = choices.size + 1
        while (option?.id != id) {
            check(remaining-- > 0) { "option_unreachable" }
            val i = choices.indexOfFirst { it.id == id }
            check(i >= 0)
            val previous = optionIndex
            tap(if (previous < i) KEYCODE_DPAD_DOWN else KEYCODE_DPAD_UP)
            until("selection moving") {
                check(Scene.page === marker) { "option_page_changed" }
                optionsReady && optionIndex != previous
            }
        }
        // The real handler can replace the whole page on DOWN, before UP is sent.
        var deliveries = 0
        Scene.onOptionDown = { page, actual ->
            receivedOption = choiceCode(actual)
            receivedExpected = ++deliveries == 1 && page === marker && Scene.page === marker && actual == id
        }
        try {
            tap(KEYCODE_DPAD_CENTER)
        } finally {
            Scene.onOptionDown = null
        }
        waiting = "option confirmation"
        check(downHandled && receivedExpected) { "option_receiver_mismatch" }
    }

    suspend fun type(vararg values: String) {
        until("native text input") {
            val dialog = Scene.dialog ?: return@until false
            val decor = dialog.window?.peekDecorView() ?: return@until false
            fun ready(view: View) = view.rootView === decor && view.isShown && view.isLaidOut && view.isEnabled
            val button = dialog.getButton(AlertDialog.BUTTON_POSITIVE) ?: return@until false
            Scene.resumed && dialog.isShowing && decor.isAttachedToWindow && decor.hasWindowFocus() &&
                decor.windowVisibility == View.VISIBLE && ready(button) && button.isClickable &&
                Scene.fields.size == values.size && Scene.fields.all(::ready)
        }
        val dialog = checkNotNull(Scene.dialog)
        Scene.fields.zip(values).forEach { (field, value) -> field.setText(value) }
        check(dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick())
        until("dialog dismissed") {
            !dialog.isShowing && Scene.dialog?.isShowing != true && Scene.focused && Scene.resumed
        }
        if (Scene.dialog === dialog) {
            Scene.dialog = null
            Scene.fields = emptyList()
        }
    }
}

private fun homeIntent(context: android.content.Context) = Intent(Intent.ACTION_MAIN)
    .addCategory(Intent.CATEGORY_HOME).setClass(context, MainActivity::class.java)
    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

// Only the disposable API 34 emulator runs this separate preparation pass. Do not
// route a key or click by coordinates: another system window might take focus.
private fun AccessibilityWindowInfo.tutorialButton(): AccessibilityNodeInfo? {
    if (!isFocused || type != AccessibilityWindowInfo.TYPE_SYSTEM) return null
    val tree = root ?: return null
    if (tree.packageName?.toString() != "android") return null
    fun node(id: String) = tree.findAccessibilityNodeInfosByViewId("android:id/$id").singleOrNull()
        ?.takeIf { it.windowId == tree.windowId && it.packageName?.toString() == "android" && it.isVisibleToUser }
    if (node("immersive_cling_title") == null || node("immersive_cling_description") == null) return null
    return node("ok")?.takeIf { it.className?.toString() == "android.widget.Button" && it.isEnabled && it.isClickable }
}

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

    private fun prepareAvd(): String {
        if (Build.VERSION.SDK_INT != 34 || Build.SUPPORTED_ABIS.firstOrNull() != "x86_64" ||
            Build.HARDWARE !in setOf("ranchu", "goldfish")) return "wrong_device"
        val automation = uiAutomation
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        val original = startActivitySync(homeIntent(targetContext))
        val until = SystemClock.uptimeMillis() + 15_000
        var confirmed = false
        var focusedAt = 0L
        var status = "no_window"
        while (SystemClock.uptimeMillis() < until) {
            var focused = false
            runOnMainSync { focused = Scene.focused && Scene.resumed }
            status = when {
                original.getSystemService(PowerManager::class.java)?.isInteractive != true -> "asleep"
                original.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true -> "locked"
                focused -> "home"
                else -> {
                    val window = automation.windows.singleOrNull { it.isFocused }
                    val button = window?.tutorialButton()
                    if (button != null && !confirmed) {
                        if (!button.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return "tutorial_click_failed"
                        confirmed = true
                    }
                    when {
                        button != null -> "tutorial_open"
                        window == null -> "no_window"
                        window.type == AccessibilityWindowInfo.TYPE_SYSTEM -> "system_window"
                        else -> "other_window"
                    }
                }
            }
            // Android posts the immersive tutorial after the navigation bar animation.
            if (status != "home") focusedAt = 0L
            else if (focusedAt == 0L) focusedAt = SystemClock.uptimeMillis()
            else if (SystemClock.uptimeMillis() - focusedAt >= 2_000) {
                return if (confirmed) "confirmed" else "ready"
            }
            SystemClock.sleep(120)
        }
        return if (status == "home") "unstable_focus" else status
    }

    override fun onStart() {
        if (scenario == "prepare_avd") {
            val state = runCatching { prepareAvd() }.getOrDefault("setup_error")
            val ok = state == "ready" || state == "confirmed"
            finish(if (ok) Activity.RESULT_OK else Activity.RESULT_CANCELED, Bundle().apply {
                putString("fullscreen", state)
            })
            return
        }
        val driver = Driver()
        var success = false
        try {
            val cases = listOf(homeCases, playerCases, sourceCases)
            val test = cases.single { scenario in it }.getValue(scenario)
            val launched = startActivitySync(homeIntent(targetContext))
            runBlocking(Dispatchers.Main) {
                try {
                    withTimeout(90_000) {
                        driver.firstHome()
                        delay(250)
                        test(driver)
                        check(driver.gestures > 0)
                        driver.until("return to launcher") {
                            Scene.focused && Scene.resumed && Scene.nav != null && driver.model.player == null
                        }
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
