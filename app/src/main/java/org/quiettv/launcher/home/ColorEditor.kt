package org.quiettv.launcher.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.quiettv.launcher.R
import org.quiettv.launcher.prefs.opaqueRgb

internal enum class Channel(private val shift: Int) {
    RED(16), GREEN(8), BLUE(0);

    fun read(rgb: Int): Int = (rgb ushr shift) and 255

    fun adjust(rgb: Int, direction: Int, repeats: Int): Int {
        val speed = when {
            repeats >= 18 -> 12
            repeats >= 6 -> 4
            else -> 1
        }
        val value = (read(rgb) + direction.coerceIn(-1, 1) * speed).coerceIn(0, 255)
        val other = rgb and (0xFFFFFF xor (255 shl shift))
        return other or (value shl shift)
    }
}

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

internal fun colorCode(rgb: Int) = "#" + (rgb and 0xFFFFFF).toString(16).padStart(6, '0').uppercase()

@Composable
internal fun ColorEditor(start: Int, save: (Int) -> Unit, cancel: () -> Unit) {
    var rgb by rememberSaveable { mutableIntStateOf(start and 0xFFFFFF) }
    val raw = Color(opaqueRgb(rgb))
    val surface = backgroundTint(opaqueRgb(rgb))
    val options = buildList {
        for (channel in Channel.entries) {
            val label = when (channel) {
                Channel.RED -> R.string.background_red
                Channel.GREEN -> R.string.background_green
                Channel.BLUE -> R.string.background_blue
            }
            val level = channel.read(rgb)
            add(Choice(
                id = channel.name,
                title = stringResource(label),
                value = "‹   $level   ›",
                adjust = { direction, repeats -> rgb = channel.adjust(rgb, direction, repeats) },
                swatch = opaqueRgb(when (channel) {
                    Channel.RED -> 0xEF5850
                    Channel.GREEN -> 0x48C778
                    Channel.BLUE -> 0x508DFF
                }),
            ) { rgb = channel.adjust(rgb, 1, 0) })
        }
        add(Choice("done", stringResource(R.string.background_done), symbol = Icons.Rounded.Check) { save(rgb) })
        add(Choice("cancel", stringResource(R.string.background_cancel), symbol = Icons.Rounded.Close, apply = cancel))
    }
    Options(
        stringResource(R.string.background_custom), options,
        stringResource(R.string.background_rgb_help), Channel.RED.name,
    ) {
        Column(
            Modifier.fillMaxSize().background(surface).padding(58.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Label(stringResource(R.string.background_preview), 40, strong = true)
            Spacer(Modifier.height(38.dp))
            val shape = RoundedCornerShape(24.dp)
            Box(
                Modifier.fillMaxWidth().height(168.dp).background(raw, shape)
                    .border(3.dp, palette.text.copy(alpha = .7f), shape),
                contentAlignment = Alignment.Center,
            ) {
                val ink = if (raw.luminance() > .179f) Color.Black else Color.White
                Label(colorCode(rgb), 45, color = ink, strong = true)
            }
            if (surface != raw) {
                Spacer(Modifier.height(28.dp))
                Label(stringResource(R.string.background_contrast), 28, color = palette.secondary, lines = 5)
            }
        }
    }
}
