package org.quiettv.launcher.home

import android.view.KeyEvent
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.quiettv.launcher.R
import org.quiettv.launcher.prefs.Backdrop
import org.quiettv.launcher.prefs.Preferences

private fun contrast(a: Float, b: Float) = (maxOf(a, b) + .05f) / (minOf(a, b) + .05f)

/** Preserve the selected RGB whenever possible. Tune only its rendered background for readability. */
internal fun contrastTint(raw: Color, p: Palette): Color {
    val main = p.text.luminance()
    val secondary = p.secondary.luminance()
    val accent = p.accent.luminance()
    fun readable(candidate: Color): Boolean {
        val luminance = candidate.luminance()
        return contrast(main, luminance) >= 4.5f &&
            contrast(secondary, luminance) >= 3f && contrast(accent, luminance) >= 3f
    }
    if (readable(raw)) return raw
    var low = 0f
    var high = 1f
    repeat(8) {
        val alpha = (low + high) / 2f
        if (readable(p.canvas.copy(alpha = alpha).compositeOver(raw))) high = alpha else low = alpha
    }
    return p.canvas.copy(alpha = high).compositeOver(raw)
}

@Composable
fun backgroundTint(argb: Long): Color {
    val p = palette
    return remember(argb, p) { contrastTint(Color(argb), p) }
}

internal data class Swatch(
    @param:StringRes val title: Int,
    val argb: Long,
    val mode: Backdrop = Backdrop.CUSTOM,
) {
    // The four original named presets keep their storage keys. All other shades use
    // the existing color field so an update never needs to rewrite user settings.
    fun rgbForStorage(prefs: Preferences): Int =
        if (mode == Backdrop.CUSTOM) argb.toInt() and 0xFFFFFF else prefs.customRgb
}

private fun preset(@StringRes name: Int, mode: Backdrop) = Swatch(name, requireNotNull(mode.rgb), mode)

internal val backgroundSwatches = listOf(
    preset(R.string.bg_blue, Backdrop.BLUE),
    preset(R.string.bg_green, Backdrop.GREEN),
    Swatch(R.string.background_plum, 0xFF482646),
    Swatch(R.string.background_coffee, 0xFF543225),
    Swatch(R.string.background_black, 0xFF000000),

    Swatch(R.string.background_ocean, 0xFF175A91),
    Swatch(R.string.background_fern, 0xFF38834B),
    Swatch(R.string.background_violet, 0xFF6944AA),
    Swatch(R.string.background_brick, 0xFFA74132),
    preset(R.string.bg_gray, Backdrop.GRAPHITE),

    Swatch(R.string.background_sky, 0xFF68B5F1),
    Swatch(R.string.background_teal, 0xFF00A8A3),
    Swatch(R.string.background_berry, 0xFFBF427C),
    Swatch(R.string.background_amber, 0xFFF59F21),
    Swatch(R.string.background_olive, 0xFF8F9739),

    preset(R.string.bg_warm, Backdrop.SAND),
    Swatch(R.string.background_mint, 0xFFABEDCE),
    Swatch(R.string.background_lavender, 0xFFD4C3F7),
    Swatch(R.string.background_peach, 0xFFFFC7A2),
    Swatch(R.string.background_white, 0xFFFFFFFF),
)

private const val COLUMNS = 5
private const val SAVED = -1

/** A color picked in an older version can occupy its own space beside the title. */
internal class SwatchGrid(val original: Long?) {
    val saved = original?.takeUnless { value -> backgroundSwatches.any { it.argb == value } }
        ?.let { Swatch(R.string.background_saved, it) }
    val start = if (original == null) 0 else backgroundSwatches.indexOfFirst { it.argb == original }

    operator fun get(index: Int): Swatch =
        if (index == SAVED) requireNotNull(saved) else backgroundSwatches[index]

    fun move(index: Int, dx: Int, dy: Int): Int {
        if (index == SAVED) return if (dy > 0) 0 else SAVED
        val row = index / COLUMNS
        val column = index % COLUMNS
        if (row == 0 && dy < 0 && saved != null) return SAVED
        val lastRow = backgroundSwatches.lastIndex / COLUMNS
        return (row + dy).coerceIn(0, lastRow) * COLUMNS + (column + dx).coerceIn(0, COLUMNS - 1)
    }
}

@StringRes
internal fun Preferences.backgroundLabel(): Int = when (backdrop) {
    Backdrop.DEFAULT -> R.string.default_bg
    Backdrop.PHOTO -> R.string.bg_photo
    else -> backgroundSwatches.firstOrNull { it.argb == backgroundColor }?.title ?: R.string.background_saved
}

@Composable
internal fun ColorPalette(original: Long?, apply: (Swatch) -> Unit) {
    val grid = remember(original) { SwatchGrid(original) }
    var cursor by rememberSaveable(original) { mutableIntStateOf(grid.start) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }

    fun handle(key: KeyEvent): Boolean {
        if (key.action != KeyEvent.ACTION_DOWN) return false
        when (key.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> cursor = grid.move(cursor, 0, -1)
            KeyEvent.KEYCODE_DPAD_DOWN -> cursor = grid.move(cursor, 0, 1)
            KeyEvent.KEYCODE_DPAD_LEFT -> cursor = grid.move(cursor, -1, 0)
            KeyEvent.KEYCODE_DPAD_RIGHT -> cursor = grid.move(cursor, 1, 0)
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_BUTTON_A -> if (key.repeatCount == 0) apply(grid[cursor])
            else -> return false
        }
        return true
    }

    // Only the preview follows the cursor. Back is handled by the surrounding BackgroundPanel.
    Box(Modifier.fillMaxSize().background(backgroundTint(grid[cursor].argb))) {
        Box(Modifier.matchParentSize().pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) awaitPointerEvent().changes.forEach { it.consume() }
            }
        })
        Column(
            Modifier.fillMaxSize().focusRequester(focus).onPreviewKeyEvent { handle(it.nativeKeyEvent) }
                .focusable().padding(horizontal = 96.dp, vertical = 58.dp),
        ) {
            Row(Modifier.fillMaxWidth().height(132.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Label(stringResource(R.string.background_colors), 49, strong = true)
                    Spacer(Modifier.height(9.dp))
                    Label(stringResource(R.string.background_hint), 29, color = palette.secondary)
                }
                grid.saved?.let { prior ->
                    val active = cursor == SAVED
                    Row(
                        Modifier.height(100.dp)
                            .target(active, { apply(prior) }, 22, palette.card, palette.line)
                            .padding(horizontal = 28.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(20.dp),
                    ) {
                        ColorSample(prior, true, Modifier.size(110.dp, 72.dp))
                        Label(stringResource(prior.title), 31, color = if (active) palette.focusText else palette.text)
                    }
                }
            }
            Spacer(Modifier.height(36.dp))
            for (row in 0..backgroundSwatches.lastIndex / COLUMNS) {
                if (row > 0) Spacer(Modifier.height(20.dp))
                Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    repeat(COLUMNS) { column ->
                        val index = row * COLUMNS + column
                        val swatch = grid[index]
                        val active = index == cursor
                        Column(
                            Modifier.weight(1f).fillMaxHeight()
                                .target(active, { apply(swatch) }, 22, palette.card, palette.line)
                                .padding(12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            ColorSample(swatch, original == swatch.argb, Modifier.fillMaxWidth().weight(1f))
                            Spacer(Modifier.height(10.dp))
                            Label(
                                stringResource(swatch.title), 30, strong = true,
                                color = if (active) palette.focusText else palette.text,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ColorSample(swatch: Swatch, applied: Boolean, modifier: Modifier) {
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier.background(Color(swatch.argb), shape)
            .border(2.dp, palette.text.copy(alpha = .24f), shape),
        contentAlignment = Alignment.TopEnd,
    ) {
        if (applied) {
            Box(
                Modifier.padding(10.dp).size(48.dp).background(palette.card, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Glyph(Icons.Rounded.Check, 35, palette.accent)
            }
        }
    }
}
