package org.quiettv.launcher.home

import android.os.SystemClock
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.util.Log
import android.view.KeyEvent
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.Volume
import org.quiettv.launcher.data.VolumeStatus
import org.quiettv.launcher.prefs.Mode
import org.quiettv.launcher.prefs.Preferences
import kotlin.math.roundToInt

/** Built in an isolated checkout only. No inputs, paths or filenames from the real device. */
internal object Probe {
    private const val LOG = "QTVProbe"
    private const val MARKER = "item:bench:B"
    private fun folder(id: String, count: Int) = Entry(id, "Folder $id", Kind.FOLDER,
        children = List(count) { Entry("$id/$it", "Sample episode $it", Kind.VIDEO) })
    val volumes = fixture(500)
    private var marker: Int? = null
    private var target = MARKER
    private var extended = false
    private var drawing: Int? = null
    private lateinit var navigator: CatalogNavigator
    private var focus = ""
    private var sample: Sample? = null
    private var run = ""
    private lateinit var root: View
    private data class Sample(val name: String, val start: Long, val previous: String)
    private fun log(msg: String) = Log.i(LOG, "$run $msg")
    private fun now() = SystemClock.uptimeMillis()
    private fun markerY() = marker
    private val magenta = android.graphics.Paint().apply { color = android.graphics.Color.MAGENTA }

    fun startFrame() { drawing = null }
    fun cell(key: String, y: Float) {
        if (key == target) drawing = y.roundToInt()
    }
    fun finishFrame(canvas: android.graphics.Canvas, width: Float, geometry: RowGeometry) {
        val y = drawing
        marker = y?.plus(((if (geometry.light) 148 else 146) * geometry.density).roundToInt())
        if (y != null) canvas.drawRect(0f, y.toFloat(), width, y + 6f, magenta)
    }

    @Composable
    fun track(nav: CatalogNavigator) {
        val active = nav.current.value
        SideEffect {
            navigator = nav
            focus = active
            val pending = sample
            if (pending != null && pending.previous != active) {
                sample = null
                root.viewTreeObserver.registerFrameCommitCallback {
                    log("frame ${pending.name} eventToCommitMs=${now() - pending.start} focus=$active")
                }
            }
        }
    }

    fun start(activity: ComponentActivity, model: HomeModel) {
        val grid = activity.intent.getBooleanExtra("grid", false)
        val light = activity.intent.getBooleanExtra("light", false)
        val count = activity.intent.getIntExtra("count", 500).coerceIn(2, 10000)
        root = activity.window.decorView
        run = (if (grid) "grid" else "list") + (if (light) "-light" else "-dark") + "-$count"
        extended = activity.intent.getBooleanExtra("extended", false)
        model.fixtureCount(count)
        // A previous run may have saved a per-section view overriding the global grid flag.
        model.update(Preferences(grid = grid, mode = if (light) Mode.LIGHT else Mode.DARK))
        activity.lifecycleScope.launch {
            delay(3400)
            val cycles = activity.intent.getIntExtra("cycles", 0).coerceIn(0, 10_000)
            if (cycles > 0) {
                stressCatalog(activity, model, count, cycles, { navigator.choose(it) }, { focus })
                return@launch
            }
            fun event(code: Int, name: String = "", holdStart: Long? = null, repeat: Int = 0) {
                val t = now()
                if (name.isNotEmpty()) {
                    sample?.let { log("coalesced ${it.name}") }
                    sample = Sample(name, t, focus)
                }
                activity.dispatchKeyEvent(KeyEvent(holdStart ?: t, t, KeyEvent.ACTION_DOWN, code, repeat))
                if (holdStart == null) {
                    activity.dispatchKeyEvent(KeyEvent(t, now(), KeyEvent.ACTION_UP, code, 0))
                } else if (navigator.current.value == focus) {
                    // A fractional step is not waiting for a new frame.
                    sample = null
                    log("noMove $name")
                }
            }
            val down = KeyEvent.KEYCODE_DPAD_DOWN
            val right = KeyEvent.KEYCODE_DPAD_RIGHT
            val ok = KeyEvent.KEYCODE_DPAD_CENTER
            log("start")
            if (!extended) {
                for (i in 0..3) {
                    if (focus == "item:bench:A") break
                    event(down)
                    delay(500)
                }
                if (focus != "item:bench:A") { log("fail initial focus=$focus"); return@launch }
                event(ok, name = "expand")
                delay(820)
                if (!focus.startsWith("item:bench:A/")) { log("fail opening A focus=$focus"); return@launch }
                if (count >= 500) {
                    repeat(12) {
                        event(down, name = "tap$it")
                        delay(380)
                    }
                    val holdStart = now()
                    event(down, "hold0", holdStart)
                    delay(305)
                    repeat(49) {
                        event(down, "hold${it + 1}", holdStart, repeat = it + 1)
                        delay(40)
                    }
                    activity.dispatchKeyEvent(KeyEvent(holdStart, now(), KeyEvent.ACTION_UP, down, 0))
                    delay(600)
                }
                // Advance in batches. Measure geometry only after the final row has been drawn.
                repeat(count / 40 + 2) {
                    if (focus != MARKER) {
                        repeat(21) { event(KeyEvent.KEYCODE_PAGE_DOWN) }
                        delay(75)
                        repeat(5) { event(right) }
                        delay(75)
                    }
                }
                delay(720)
                if (focus != MARKER || markerY() == null) {
                    log("fail reaching B focus=$focus y=${markerY()}")
                    return@launch
                }
            }
            suspend fun change(label: String, key: Int = ok) {
                val before = markerY()
                val observed = mutableListOf<Int?>()
                val pixels = mutableListOf<Int?>()
                val listener = android.view.ViewTreeObserver.OnPreDrawListener {
                    root.viewTreeObserver.registerFrameCommitCallback {
                        observed.add(markerY())
                        val x = root.width / 2
                        val strip = Bitmap.createBitmap(1, root.height, Bitmap.Config.ARGB_8888)
                        PixelCopy.request(activity.window, Rect(x, 0, x + 1, root.height), strip, { status ->
                            val markerRow = if (status != PixelCopy.SUCCESS) null else
                                (0 until strip.height).firstOrNull {
                                    val pixel = strip.getPixel(0, it)
                                    android.graphics.Color.red(pixel) > 240 &&
                                        android.graphics.Color.green(pixel) < 20 &&
                                        android.graphics.Color.blue(pixel) > 240
                                }
                            pixels.add(markerRow)
                            strip.recycle()
                        }, Handler(Looper.getMainLooper()))
                    }
                    true
                }
                root.viewTreeObserver.addOnPreDrawListener(listener)
                event(key, name = label)
                delay(900)
                root.viewTreeObserver.removeOnPreDrawListener(listener)
                delay(120)
                sample = null
                val after = markerY()
                val stable = before != null && after == before && observed.isNotEmpty() && pixels.size == observed.size && pixels.all { it == before }
                log("$label before=$before after=$after commits=$observed pixels=$pixels stable=$stable focus=$focus")
            }
            if (extended) {
                suspend fun at(id: String, y: Int, label: String, back: Boolean = false) {
                    target = "item:bench:$id"
                    navigator.fixturePosition(target, (y * navigator.frame.layout.geometry.density).roundToInt())
                    delay(450)
                    if (back) {
                        val item = navigator.structure.file(target) ?: error("No fixture")
                        navigator.choose(Item.keyOf(item.volume, item.entry.children.first().id))
                        delay(140)
                    }
                    change(label, if (back) KeyEvent.KEYCODE_BACK else ok)
                }
                at("A", 320, "early")
                at("B", 12, "nearTop")
                at("A", 390, "reverse")
                at("B", 460, "forward")
                at("C", 228, "nestedParent")
                at("D", 120, "nestedFirst")
                at("E", 12, "nestedSecond")
                at("D", 440, "nestedReverse")
                at("D", 440, "closeInner", back = true)
                at("C", 12, "closeParent", back = true)
                log("done")
                return@launch
            }
            change("switch")
            if (focus.startsWith("item:bench:B/")) {
                event(KeyEvent.KEYCODE_BACK)
                delay(550)
                log("back focus=$focus y=${markerY()}")
                change("reopen")
            }
            log("done")
        }
    }

    fun fixture(count: Int) = listOf(Volume("bench", "Sample", VolumeStatus.READY,
        if (extended) listOf(folder("before", 5), folder("A", count), folder("B", count + 1),
            Entry("C", "Parent", Kind.FOLDER, children = listOf(folder("D", count), folder("E", count))),
            folder("after", 2))
        else listOf(folder("A", count), folder("B", 3))))
}
