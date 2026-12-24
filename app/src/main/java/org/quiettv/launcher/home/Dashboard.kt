package org.quiettv.launcher.home

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.quiettv.launcher.R
import org.quiettv.launcher.data.VolumeStatus
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

@Composable
fun Header(active: String, onPick: (String) -> Unit) {
    val p = palette
    Row(Modifier.fillMaxWidth().height(146.dp), verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(58.dp)) {
            val center = Offset(26.dp.toPx(),26.dp.toPx())
            drawCircle(p.accent, 22.dp.toPx(), center, style = androidx.compose.ui.graphics.drawscope.Stroke(7.dp.toPx()))
            drawLine(p.accent, Offset(42.dp.toPx(),42.dp.toPx()), Offset(54.dp.toPx(),54.dp.toPx()), 7.dp.toPx(), StrokeCap.Round)
            drawPath(Path().apply {
                moveTo(20.dp.toPx(),15.dp.toPx())
                lineTo(36.dp.toPx(),26.dp.toPx())
                lineTo(20.dp.toPx(),37.dp.toPx())
                close()
            }, p.accent)
        }
        Spacer(Modifier.width(14.dp))
        Label(stringResource(R.string.app_name), 42, Modifier.weight(1f), strong = true)
        Tool(Icons.Outlined.GridView, stringResource(R.string.apps), active == ALL) { onPick(ALL) }
        Spacer(Modifier.width(18.dp))
        Tool(Icons.Outlined.NotificationsNone, stringResource(R.string.notifications), active == NOTIFY) { onPick(NOTIFY) }
        Spacer(Modifier.width(18.dp))
        Tool(Icons.Outlined.Settings, stringResource(R.string.settings), active == SETTINGS) { onPick(SETTINGS) }
        Spacer(Modifier.width(30.dp))
        Box(Modifier.width(2.dp).height(54.dp).background(p.line))
        Spacer(Modifier.width(26.dp))
        Clock()
    }
    if (p.light) Box(Modifier.fillMaxWidth().height(2.dp).background(p.line))
}

@Composable
private fun Clock() {
    val locale = LocalConfiguration.current.locales[0]
    val date by produceState(ZonedDateTime.now()) {
        while (true) {
            value = ZonedDateTime.now()
            delay(60_100L - (System.currentTimeMillis() % 60_000L))
        }
    }
    val day = date.format(DateTimeFormatter.ofPattern("EEE, d MMMM", locale))
        .replace(".,", ",").replaceFirstChar { it.titlecase(locale) }
    Label(day, 30, color = palette.secondary, strong = true)
    Spacer(Modifier.width(38.dp))
    Label(date.format(DateTimeFormatter.ofPattern("HH:mm", locale)), 56, strong = true)
}

@Composable
fun DashboardRow(
    row: SectionRow, active: String, grid: Boolean, access: Access,
    columns: Int, onPick: (String) -> Unit,
) {
    val p = palette
    when (row) {
        SectionRow.Header -> Unit
        is SectionRow.Media -> Row(
            Modifier.fillMaxWidth().padding(top = 20.dp)
                .background(p.nested, RoundedCornerShape(24.dp)).height(98.dp).padding(horizontal = 24.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Glyph(Icons.Rounded.GraphicEq, 50, p.accent)
            Spacer(Modifier.width(24.dp))
            Label(stringResource(R.string.now_playing), 30, color = p.secondary)
            Label("   •   ", 30, color = p.secondary)
            val summary = listOf(row.session.title, row.session.artist).filter { it.isNotBlank() }.distinct().joinToString(" — ")
            Label(summary, 35, Modifier.weight(1f), p.text, strong = true)
            row.keys.forEach { key ->
                val (symbol, text) = when (key) {
                    "prev" -> Icons.Rounded.SkipPrevious to R.string.action_previous
                    "next" -> Icons.Rounded.SkipNext to R.string.action_next
                    else -> if (row.session.playing) Icons.Rounded.Pause to R.string.action_pause
                        else Icons.Rounded.PlayArrow to R.string.action_resume
                }
                Tool(symbol, stringResource(text), active == key, selected = true) { onPick(key) }
                Spacer(Modifier.width(10.dp))
            }
        }
        is SectionRow.Favorites -> Column(Modifier.fillMaxWidth().padding(top = if (row.first) 22.dp else 12.dp)) {
            if (row.first) Label(
                stringResource(R.string.favorites), 43,
                Modifier.padding(bottom = 20.dp), strong = true,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                val n = row.keys.size
                row.keys.forEachIndexed { index, key ->
                    val app = row.apps.getOrNull(index)
                    val selected = key == active
                    val fill = when {
                        !p.light -> p.card
                        index % 2 == 0 -> Color(0xFFE7EDE4)
                        else -> Color(0xFFF3E7CE)
                    }
                    val tint = if (selected) p.focusText else p.text
                    Row(
                        Modifier.weight(1f).height(if (p.light) 157.dp else 204.dp)
                            .target(selected, { onPick(key) }, 32, fill, p.line)
                            .drawBehind {
                                for (i in 0..4) {
                                    val r = size.height * (.97f + i * .15f)
                                    drawCircle(tint.copy(alpha = .085f), r, Offset(size.width + size.height * .61f, size.height * .85f),
                                        style = androidx.compose.ui.graphics.drawscope.Stroke(2.5.dp.toPx()))
                                }
                            }.padding(horizontal = 38.dp),
                        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (app == null) Glyph(Icons.Rounded.Add, 73, tint)
                        else Image(app.icon.asImageBitmap(), null,
                            Modifier.size(if (p.light) 100.dp else 116.dp), contentScale = ContentScale.Fit)
                        Spacer(Modifier.width(30.dp))
                        Label(app?.title ?: stringResource(R.string.add_favorites),
                            if (n < 3) 56 else 43, Modifier.weight(1f, fill = false), tint, strong = true)
                    }
                }
            }
        }
        is SectionRow.Drive -> Row(
            Modifier.fillMaxWidth().height(115.dp).padding(top = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Glyph(Icons.Outlined.Usb, 52, p.accent)
            Spacer(Modifier.width(16.dp))
            Label(row.volume.title, 42, Modifier.weight(1f), strong = true)
            Row(Modifier.background(p.line, RoundedCornerShape(22.dp)).padding(4.dp)) {
                val left = row.keys[0]
                val right = row.keys[1]
                Tool(Icons.AutoMirrored.Rounded.FormatListBulleted, stringResource(R.string.list), active == left, selected = !grid, size = 58) { onPick(left) }
                Tool(Icons.Rounded.GridView, stringResource(R.string.tiles), active == right, selected = grid, size = 58) { onPick(right) }
            }
        }
        is SectionRow.Message -> {
            val key = row.keys.first()
            val id = when (row.status) {
                VolumeStatus.NO_ACCESS -> when (access) {
                    Access.PARTIAL -> R.string.media_partial
                    Access.NONE -> R.string.grant_access
                    Access.FULL -> R.string.no_access
                }
                VolumeStatus.EMPTY -> R.string.drive_empty
                VolumeStatus.ERROR -> R.string.drive_unavailable
                else -> R.string.drive_loading
            }
            Row(Modifier.fillMaxWidth().padding(top = 12.dp).target(key == active, { onPick(key) }, 24, p.panel)
                .padding(horizontal = 36.dp, vertical = 23.dp), verticalAlignment = Alignment.CenterVertically) {
                val tint = if (key == active) p.focusText else p.secondary
                Label(stringResource(id), 36, Modifier.weight(1f), tint, strong = true)
                Glyph(if (key == ACCESS) Icons.AutoMirrored.Rounded.KeyboardArrowRight else Icons.Rounded.Refresh, 42, tint)
            }
        }
        is SectionRow.Files -> FileRow(row, columns, active, onPick)
    }
}
