package org.quiettv.launcher.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import org.quiettv.launcher.prefs.Accent
import org.quiettv.launcher.prefs.Mode
import org.quiettv.launcher.prefs.Preferences

private data class FocusColors(val accent: Color, val start: Color, val end: Color, val line: Color)

/** Shift a hue towards white or black until it reaches the required relative luminance. */
private fun Color.tone(target: Float): Color {
    val brighten = luminance() < target
    val overlay = if (brighten) Color.White else Color.Black
    var low = 0f
    var high = 1f
    repeat(9) {
        val amount = (low + high) / 2f
        val value = overlay.copy(alpha = amount).compositeOver(this).luminance()
        if ((value < target) == brighten) low = amount else high = amount
    }
    return overlay.copy(alpha = high).compositeOver(this)
}

private fun Accent.colors(light: Boolean): FocusColors {
    val hue = when (this) {
        // The embroidery red in drawable-nodpi/svitlycia_mark.png is darkened for white text.
        // The night accent and highlight use the two yellows of the illuminated window.
        Accent.DEFAULT -> return if (light) {
            FocusColors(Color(0xFF9A0017), Color(0xFFB4001A), Color(0xFF8B0017), Color(0xFF680012))
        } else {
            FocusColors(Color(0xFFFED04C), Color(0xFFFEE16E), Color(0xFFFEC92F), Color(0xFFFFF3BC))
        }
        Accent.BLUE -> Color(0xFF1370FF)
        Accent.CYAN -> Color(0xFF00B3E5)
        Accent.TEAL -> Color(0xFF00B7A2)
        Accent.GREEN -> Color(0xFF16BD50)
        Accent.LIME -> Color(0xFF90D20B)
        Accent.AMBER -> Color(0xFFFFBF00)
        Accent.ORANGE -> Color(0xFFFF8305)
        Accent.CORAL -> Color(0xFFFE512D)
        Accent.RED -> Color(0xFFEB102E)
        Accent.PINK -> Color(0xFFE8179C)
        Accent.PURPLE -> Color(0xFFA23FE9)
        Accent.INDIGO -> Color(0xFF5245EC)
    }
    // Both ends retain at least 7:1 contrast with the selected label. Keeping accent ink
    // stronger than secondary text also leaves the background contrast adjustment unchanged.
    return if (light) FocusColors(hue.tone(.079f), hue.tone(.094f), hue.tone(.047f), hue.tone(.030f))
    else FocusColors(hue.tone(.665f), hue.tone(.804f), hue.tone(.470f), hue.tone(.915f))
}

@Immutable
data class Palette(val light: Boolean, val selection: Accent = Accent.DEFAULT) {
    private val colors = selection.colors(light)
    val canvas = if (light) Color(0xFFF9F7EF) else Color(0xFF0B1422)
    val panel = if (light) Color(0xFFF8F6EF) else Color(0xFF152438)
    val card = if (light) Color(0xFFFFFEFA) else Color(0xFF1B2E46)
    val text = if (light) Color(0xFF192A28) else Color(0xFFF5FAFF)
    val secondary = if (light) Color(0xFF445D57) else Color(0xFFBCD2E5)
    val accent = colors.accent
    val focusText = if (light) Color.White else Color(0xFF062239)
    val focusStart = colors.start
    val focusEnd = colors.end
    val focus = Brush.linearGradient(listOf(focusStart, focusEnd))
    val focusLine = colors.line
    val line = if (light) Color(0xFFDEDCD0) else Color(0xFF2C4159)
    val nested = if (light) Color(0xFFDCEAE1) else Color(0xFF213E59)
    val nesting = if (light) Color(0xFFAACDBF) else Color(0xFF427A9B)
    val folder = if (light) Color(0xFFCB792A) else Color(0xFFFFD482)
    val photo = if (light) Color(0xFF426A8B) else Color(0xFF85E3CA)
    val sound = if (light) Color(0xFFA45233) else Color(0xFFD3BAFF)
}

val LocalPalette = staticCompositionLocalOf { Palette(false) }
val palette: Palette @Composable get() = LocalPalette.current

/** The two design grids are expressed in full-HD units and scale as a unit on 720p and 4K. */
@Composable
fun TvSurface(p: Preferences, content: @Composable () -> Unit) {
    val dark = p.mode == Mode.DARK || (p.mode == Mode.SYSTEM && isSystemInDarkTheme())
    val colors = remember(dark, p.accent) { Palette(!dark, p.accent) }
    BoxWithConstraints(Modifier.fillMaxSize().background(colors.canvas)) {
        val scale = minOf(constraints.maxWidth / 1920f, constraints.maxHeight / 1080f)
        CompositionLocalProvider(
            LocalDensity provides Density(scale.coerceAtLeast(.3f), p.fontScale),
            LocalPalette provides colors,
            content = content,
        )
    }
}

@Composable
fun Label(
    value: String, size: Int, modifier: Modifier = Modifier,
    color: Color = palette.text, strong: Boolean = false, lines: Int = 1,
    textAlign: TextAlign? = null,
) = Text(
    value,
    modifier,
    color = color,
    fontSize = size.sp,
    fontWeight = if (strong) FontWeight.SemiBold else FontWeight.Normal,
    textAlign = textAlign,
    maxLines = lines,
    lineHeight = (size * 1.16f).sp,
    overflow = TextOverflow.Ellipsis,
)

@Composable
fun Glyph(icon: ImageVector, dp: Int, color: Color = palette.text, description: String? = null) =
    Icon(icon, description, Modifier.size(dp.dp), tint = color)

@Composable
fun Modifier.target(
    active: Boolean, click: () -> Unit, radius: Int = 18, fill: Color = Color.Transparent,
    outline: Color = Color.Transparent, name: String? = null,
): Modifier {
    val shape = RoundedCornerShape(radius.dp)
    val bg = if (active) Modifier.background(palette.focus, shape) else Modifier.background(fill, shape)
    return this.then(bg)
        .border(if (active) 4.dp else 2.dp, if (active) palette.focusLine else outline, shape)
        .clip(shape)
        .focusProperties { canFocus = false }
        .clickable(onClick = click)
        .semantics(mergeDescendants = true) {
            selected = active
            if (name != null) contentDescription = name
        }
}

@Composable
fun Tool(
    icon: ImageVector, label: String, active: Boolean, selected: Boolean = false,
    size: Int = 74, onClick: () -> Unit,
) {
    val normal = if (selected) {
        if (palette.light) Color.White else Color(0xFF304F6D)
    } else Color.Transparent
    Box(
        Modifier.size(size.dp).target(active, onClick, size / 4, normal, name = label),
        contentAlignment = Alignment.Center,
    ) {
        Glyph(icon, (size * .66).toInt(), if (active) palette.focusText else palette.text)
    }
}
