package org.quiettv.launcher.home

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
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
import org.quiettv.launcher.prefs.SectionView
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
    row: SectionRow, active: String, access: Access,
    onPick: (String) -> Unit, indicator: String = "", detail: String = "",
    sections: Sections? = null,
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
            val summary = remember(row.session.title, row.session.artist) {
                listOf(row.session.title, row.session.artist).filter { it.isNotBlank() }.distinct().joinToString(" — ")
            }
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
            if (row.first) Row(Modifier.fillMaxWidth().padding(bottom = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                Label(stringResource(R.string.favorites), 43, Modifier.weight(1f), strong = true)
                if (detail.isNotEmpty()) Label(detail, 31, Modifier.weight(2.2f).padding(horizontal = 24.dp))
                if (indicator.isNotEmpty()) Label(indicator, 29, color = p.secondary)
            }
            if (row.strip == null) Row(
                Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                row.keys.forEachIndexed { index, key ->
                    FavoriteCard(row, index, active == key, onPick,
                        Modifier.weight(1f).graphicsLayer { alpha = sections?.opacity(key, active) ?: 1f })
                }
            }
        }
        is SectionRow.Heading -> Row(
            Modifier.fillMaxWidth().height(115.dp).padding(top = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Label(
                when (row) {
                    is SectionRow.ChannelHeading -> row.title
                    is SectionRow.Drive -> stringResource(if (row.id.isPlaylist()) R.string.iptv_section
                        else if (row.id.isNetworkSection()) R.string.network_section_title
                        else R.string.drive_title, row.volume.title)
                },
                42,
                Modifier.weight(1f),
                strong = true,
            )
            if (detail.isNotEmpty()) {
                Label(detail, 30, Modifier.weight(2.2f).padding(horizontal = 24.dp), lines = 2)
            }
            if (indicator.isNotEmpty()) Label(indicator, 29, color = p.secondary)
        }
        is SectionRow.Message -> {
            val key = row.keys.first()
            val id = if (row.id.isPlaylist()) when (row.status) {
                VolumeStatus.SCANNING -> R.string.iptv_refreshing
                VolumeStatus.EMPTY -> R.string.iptv_no_channels
                else -> R.string.iptv_unavailable
            } else if (row.id.isNetworkSection()) networkStatus(row.status) else when (row.status) {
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
                val glyph = when {
                    key == ACCESS -> Icons.AutoMirrored.Rounded.KeyboardArrowRight
                    row.status == VolumeStatus.SCANNING -> Icons.Rounded.HourglassEmpty
                    else -> Icons.Rounded.Refresh
                }
                Glyph(glyph, 42, tint)
            }
        }
        is SectionRow.Content -> Unit // Rendered by CatalogViewport.
    }
}

@Composable
internal fun ExpandCard(
    key: String, selected: Boolean, list: Boolean, onPick: (String) -> Unit, modifier: Modifier,
) {
    val p = palette
    val label = stringResource(R.string.section_expand)
    val ink = if (selected) p.focusText else p.accent
    val target = modifier.target(selected, { onPick(key) }, 22, p.nested, p.line, label)
    if (list) {
        Row(target, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
            Glyph(Icons.Rounded.UnfoldMore, 46, ink)
            Spacer(Modifier.width(14.dp))
            Label(label, 34, color = ink, strong = true)
        }
    } else {
        Column(target, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Glyph(Icons.Rounded.MoreHoriz, 68, ink)
            Label(label, 31, color = ink, strong = true)
        }
    }
}

@Composable
internal fun FavoriteCard(
    row: SectionRow.Favorites, index: Int, selected: Boolean,
    onPick: (String) -> Unit, modifier: Modifier,
) {
    val p = palette
    val app = row.apps.getOrNull(index)
    if (app == null && row.keys[index] != PIN) {
        val height = when {
            row.view == SectionView.LIST -> 98f * LocalDensity.current.fontScale
            row.view == SectionView.COMPACT -> compactAppHeight(LocalDensity.current.fontScale)
            p.light -> 157f
            else -> 204f
        }
        ExpandCard(row.keys[index], selected, row.view == SectionView.LIST, onPick, modifier.height(height.dp))
        return
    }
    if (app != null && row.view == SectionView.COMPACT) {
        val tint = if (selected) p.focusText else p.text
        Column(
            modifier.height(compactAppHeight(LocalDensity.current.fontScale).dp)
                .target(selected, { onPick(row.keys[index]) }, 24, p.card, p.line, app.title)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val icon = remember(app.icon) { app.icon.asImageBitmap() }
            Image(icon, null, Modifier.size(92.dp), contentScale = ContentScale.Fit)
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                Label(app.title, 31, color = tint, strong = true, lines = 2)
            }
        }
        return
    }
    val list = row.view == SectionView.LIST
    val size = when {
        list -> 98.dp * LocalDensity.current.fontScale
        p.light -> 157.dp
        else -> 204.dp
    }
    val fill = when {
        list -> p.panel
        !p.light -> p.card
        index % 2 == 0 -> Color(0xFFE7EDE4)
        else -> Color(0xFFF3E7CE)
    }
    val tint = if (selected) p.focusText else p.text
    Row(
        modifier.height(size)
            .target(selected, { onPick(row.keys[index]) }, if (list) 20 else 32, fill, p.line)
            .drawBehind {
                if (!list) for (i in 0..4) {
                    val r = this.size.height * (.97f + i * .15f)
                    drawCircle(tint.copy(alpha = .085f), r, Offset(this.size.width + this.size.height * .61f, this.size.height * .85f),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(2.5.dp.toPx()))
                }
            }.padding(horizontal = if (list) 28.dp else 38.dp),
        horizontalArrangement = if (list) Arrangement.Start else Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (app == null) {
            Glyph(Icons.Rounded.Add, if (list) 56 else 73, tint)
        } else {
            val icon = remember(app.icon) { app.icon.asImageBitmap() }
            val iconSize = if (list) 70.dp else if (p.light) 100.dp else 116.dp
            Image(icon, null, Modifier.size(iconSize), contentScale = ContentScale.Fit)
        }
        Spacer(Modifier.width(30.dp))
        val label = when {
            list -> 38
            row.keys.size < 3 && row.strip == null -> 56
            else -> 43
        }
        Label(app?.title ?: stringResource(R.string.add_favorites),
            label, Modifier.weight(1f, fill = false), tint, strong = true)
    }
}

internal fun networkStatus(status: VolumeStatus, compact: Boolean = false): Int = when (status) {
    VolumeStatus.SCANNING -> R.string.network_connecting
    VolumeStatus.EMPTY -> R.string.drive_empty
    else -> if (compact) R.string.network_retry else R.string.network_unavailable
}

internal fun folderStatus(item: Item, compact: Boolean = false): Int =
    if (item.status == VolumeStatus.EMPTY && item.entry.status == VolumeStatus.EMPTY) R.string.network_empty_folder
    else networkStatus(requireNotNull(item.status), compact)
