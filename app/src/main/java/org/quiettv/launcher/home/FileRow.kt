package org.quiettv.launcher.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import org.quiettv.launcher.R
import org.quiettv.launcher.data.Kind

@Composable
private fun duration(ms: Long): String {
    if (ms < 1_000L) return ""
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    return remember(ms, context, locale) {
        val seconds = ms / 1_000
        when {
            seconds >= 3600 -> context.getString(R.string.hours_minutes, seconds / 3600, seconds / 60 % 60)
            seconds >= 60 -> context.getString(R.string.minutes, seconds / 60)
            else -> context.getString(R.string.seconds, seconds)
        }
    }
}

@Composable
private fun FileIcon(file: Item, tint: Color, selected: Boolean, size: Int) {
    val p = palette
    val (icon, shade) = when {
        file.close -> Icons.Rounded.SubdirectoryArrowLeft to p.accent
        file.isFolder -> (if (file.expanded) Icons.Rounded.FolderOpen else Icons.Rounded.Folder) to p.folder
        file.entry.kind == Kind.PHOTO -> Icons.Rounded.Photo to p.photo
        file.entry.kind == Kind.VIDEO -> Icons.Rounded.SmartDisplay to p.accent
        file.entry.kind == Kind.AUDIO -> Icons.Rounded.MusicNote to p.sound
        else -> Icons.Rounded.Description to p.secondary
    }
    Glyph(icon, size, if (selected) tint else shade)
}

@Composable
fun FileRow(row: SectionRow.Files, columns: Int, active: String, onPick: (String) -> Unit) {
    if (columns == 1) {
        val file = row.items[0]
        ListEntry(file, row.first, row.last, file.key == active, onPick)
    } else Row(Modifier.fillMaxWidth()) {
        repeat(columns) { col ->
            val file = row.items.getOrNull(col)
            if (file == null) Spacer(Modifier.weight(1f))
            else Box(Modifier.weight(1f)) {
                Tile(file, file.key == active, onPick)
            }
        }
    }
}

@Composable
private fun ListEntry(file: Item, first: Boolean, last: Boolean, selected: Boolean, onPick: (String) -> Unit) {
    val p = palette
    val fg = if (selected) p.focusText else p.text
    val height = 74f * LocalDensity.current.fontScale
    val nested = file.depth != 0
    val inset = (file.depth.coerceAtMost(6) * 38).dp
    val top = if (first) 24.dp else 0.dp
    val bottom = if (last) 24.dp else 0.dp
    Box(
        Modifier.fillMaxWidth().height(height.dp)
            .background(p.panel, RoundedCornerShape(top, top, bottom, bottom))
            .padding(start = inset + 8.dp, end = 8.dp)
            .background(if (nested) p.nested else Color.Transparent)
            .drawBehind {
                if (nested) drawLine(p.accent, Offset(8.dp.toPx(), 0f), Offset(8.dp.toPx(), size.height), 4.dp.toPx())
                if (!last) {
                    val y = size.height - 1.dp.toPx()
                    drawLine(p.line, Offset(90.dp.toPx(), y), Offset(size.width - 22.dp.toPx(), y), 1.6.dp.toPx())
                }
            }
            .padding(start = if (nested) 22.dp else 2.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
    ) {
        Row(
            Modifier.fillMaxSize().target(selected, { onPick(file.key) }, 16).padding(horizontal = 24.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FileIcon(file, fg, selected, 50)
            Spacer(Modifier.width(26.dp))
            MediaTitle(file, 35, fg, Modifier.weight(1f))
            Spacer(Modifier.width(24.dp))
            if (file.isFolder && !file.close) {
                Glyph(if (file.expanded) Icons.Rounded.KeyboardArrowDown else Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    40, if (selected) fg else p.secondary)
            } else if (file.entry.durationMs > 0) {
                Label(duration(file.entry.durationMs), 30, color = if (selected) fg else p.secondary)
            }
        }
    }
}

@Composable
private fun Tile(file: Item, selected: Boolean, onPick: (String) -> Unit) {
    val p = palette
    val fg = if (selected) p.focusText else p.text
    val secondary = if (selected) fg else p.secondary
    val span = LocalDensity.current.fontScale
    val children = file.depth != 0
    val band = when {
        !children -> Color.Transparent
        file.depth % 2 == 1 -> p.nesting
        else -> if (p.light) Color(0xFFD8B98D) else Color(0xFF6D69A6)
    }
    val bg = when {
        file.close || file.expanded -> p.nested
        children && !p.light -> p.nested
        else -> p.card
    }
    val size = if (p.light) 246 else 188
    val body = Modifier.fillMaxWidth().height((size * span).dp).background(band)
        .padding(9.dp).target(selected, { onPick(file.key) }, 24, bg, if (file.expanded) p.accent else p.line)
    val time = duration(file.entry.durationMs)
    if (p.light) {
        Column(body.padding(horizontal = 12.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center) {
            FileIcon(file, fg, selected, 75)
            Spacer(Modifier.height(9.dp))
            MediaTitle(file, 32, fg, tile = true)
            if (time.isNotEmpty()) Label(time, 26, color = secondary)
        }
    } else {
        Row(body.padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
            FileIcon(file, fg, selected, 60)
            Spacer(Modifier.width(19.dp))
            Column(Modifier.weight(1f)) {
                MediaTitle(file, 34, fg, tile = true)
                if (time.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Label(time, 27, color = secondary)
                }
            }
        }
    }
}
