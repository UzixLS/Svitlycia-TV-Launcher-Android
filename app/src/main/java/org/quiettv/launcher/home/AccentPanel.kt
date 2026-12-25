package org.quiettv.launcher.home

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.quiettv.launcher.R
import org.quiettv.launcher.prefs.Accent

@StringRes
internal fun Accent.label(): Int = when (this) {
    Accent.DEFAULT -> R.string.accent_default
    Accent.BLUE -> R.string.accent_blue
    Accent.CYAN -> R.string.accent_cyan
    Accent.TEAL -> R.string.accent_teal
    Accent.GREEN -> R.string.accent_green
    Accent.LIME -> R.string.accent_lime
    Accent.AMBER -> R.string.accent_amber
    Accent.ORANGE -> R.string.accent_orange
    Accent.CORAL -> R.string.accent_coral
    Accent.RED -> R.string.accent_red
    Accent.PINK -> R.string.accent_pink
    Accent.PURPLE -> R.string.accent_purple
    Accent.INDIGO -> R.string.accent_indigo
}

@Composable
internal fun AccentPanel(saved: Accent, onChoose: (Accent) -> Unit) {
    var candidate by remember(saved) { mutableStateOf(saved) }
    val light = palette.light
    val shades = remember { listOf(true, false).associateWith { day ->
        Accent.entries.associateWith { Palette(day, it) }
    } }
    val active = shades.getValue(light)
    val choices = Accent.entries.map { tone ->
        Choice(tone.name, stringResource(tone.label()), tick = tone == saved,
            swatch = active.getValue(tone).accent.toArgb().toLong() and 0xFFFFFFFFL,
        ) { onChoose(tone) }
    }
    // A preview never reaches Preferences or the background editor. Reopening always
    // starts from the saved shade, including immediately after cancelling with Back.
    CompositionLocalProvider(LocalPalette provides active.getValue(candidate)) {
        Options(
            stringResource(R.string.accent_title), choices, stringResource(R.string.accent_help),
            saved.name, onFocus = { candidate = Accent.entries[it] }, positionKey = null,
        ) {
            Column(
                Modifier.fillMaxSize().background(palette.nested).padding(horizontal = 78.dp),
                verticalArrangement = Arrangement.spacedBy(30.dp, Alignment.CenterVertically),
            ) {
                for (day in listOf(true, false)) {
                    AccentSample(shades.getValue(day).getValue(candidate))
                }
            }
        }
    }
}

@Composable
private fun AccentSample(colors: Palette) {
    val frame = RoundedCornerShape(32.dp)
    Column(
        Modifier.fillMaxWidth().background(colors.panel, frame).border(2.dp, colors.line, frame).padding(42.dp),
        verticalArrangement = Arrangement.spacedBy(26.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically) {
            Glyph(if (colors.light) Icons.Rounded.LightMode else Icons.Rounded.DarkMode, 52, colors.accent)
            Label(stringResource(if (colors.light) R.string.accent_day else R.string.accent_night),
                36, color = colors.text, strong = true)
        }
        val highlight = RoundedCornerShape(20.dp)
        Box(
            Modifier.fillMaxWidth().height(132.dp)
                .background(colors.focus, highlight).border(4.dp, colors.focusLine, highlight),
            contentAlignment = Alignment.Center,
        ) {
            Label(stringResource(colors.selection.label()), 42, color = colors.focusText, strong = true)
        }
    }
}
