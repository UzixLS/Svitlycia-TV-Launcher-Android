package org.quiettv.launcher.home

import android.graphics.BitmapFactory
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.quiettv.launcher.R
import org.quiettv.launcher.data.VolumeStatus
import org.quiettv.launcher.favorites.FavoriteItem
import org.quiettv.launcher.favorites.FavoriteKind
import org.quiettv.launcher.favorites.FavoriteState
import org.quiettv.launcher.prefs.SectionView
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

@Composable
fun Header(active: String, onPick: (String) -> Unit, loading: Boolean = false) {
    val p = palette
    Row(Modifier.fillMaxWidth().height(146.dp), verticalAlignment = Alignment.CenterVertically) {
        // Decode the original artwork at header size instead of keeping a full-resolution copy.
        val resources = LocalResources.current
        val logo = remember(resources) {
            val options = BitmapFactory.Options().apply { inSampleSize = 8 }
            BitmapFactory.decodeResource(resources, R.drawable.svitlycia_mark, options)?.asImageBitmap()
        }
        if (logo != null) {
            Image(logo, contentDescription = null, filterQuality = FilterQuality.Medium,
                modifier = Modifier.size(78.dp).clip(RoundedCornerShape(20.dp)))
            Spacer(Modifier.width(18.dp))
        }
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Label(stringResource(R.string.short_name), 44, strong = true)
            if (loading) {
                val fade = remember { androidx.compose.animation.core.Animatable(0f) }
                LaunchedEffect(Unit) { fade.animateTo(1f, androidx.compose.animation.core.tween(180)) }
                Label(stringResource(R.string.action_resolving), 27,
                    Modifier.weight(1f).padding(horizontal = 24.dp)
                        .graphicsLayer { alpha = fade.value }
                        .semantics { liveRegion = LiveRegionMode.Polite },
                    color = p.accent, lines = 2)
            }
        }
        Tool(Icons.Outlined.NotificationsNone, stringResource(R.string.notifications), active == NOTIFY) { onPick(NOTIFY) }
        Spacer(Modifier.width(18.dp))
        Tool(Icons.Rounded.MoreVert, stringResource(R.string.quick_menu), active == SETTINGS) { onPick(SETTINGS) }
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
    sections: Sections? = null, pressedId: String? = null,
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
                        Modifier.weight(1f).graphicsLayer { alpha = sections?.opacity(key, active) ?: 1f }, pressedId)
                }
            }
        }
        is SectionRow.Heading -> Row(
            Modifier.fillMaxWidth().height(115.dp).padding(top = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Label(
                when (row) {
                    SectionRow.RecentHeading -> stringResource(R.string.recent)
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

internal fun FavoriteKind.icon() = when (this) {
    FavoriteKind.APP -> Icons.Rounded.Apps
    FavoriteKind.FOLDER -> Icons.Rounded.Folder
    FavoriteKind.VIDEO -> Icons.Rounded.SmartDisplay
    FavoriteKind.AUDIO -> Icons.Rounded.MusicNote
    FavoriteKind.PHOTO -> Icons.Rounded.Photo
    FavoriteKind.OTHER -> Icons.Rounded.Description
    FavoriteKind.IPTV_CHANNEL -> Icons.Rounded.LiveTv
    FavoriteKind.IPTV_GROUP -> Icons.Rounded.VideoLibrary
    FavoriteKind.CARD -> Icons.Rounded.Subscriptions
}

@Composable
private fun FavoriteSymbol(item: FavoriteItem, size: Int, focused: Boolean) {
    val p = palette
    val accent = when {
        focused -> p.focusText
        !item.available -> p.secondary
        item.kind == FavoriteKind.FOLDER || item.kind == FavoriteKind.IPTV_GROUP -> p.folder
        item.kind == FavoriteKind.AUDIO -> p.sound
        item.kind == FavoriteKind.PHOTO -> p.photo
        else -> p.accent
    }
    val image = item.app?.icon?.takeUnless { it.isRecycled }
    Box(Modifier.size(size.dp), contentAlignment = Alignment.Center) {
        if (image != null) {
            Image(remember(image) { image.asImageBitmap() }, null,
                Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        } else {
            val symbol = item.kind.icon()
            Glyph(symbol, (size * .87f).toInt(), accent)
        }
        val badge = when {
            !item.available -> Icons.Rounded.LinkOff
            item.state == FavoriteState.UNLOADED -> Icons.Rounded.Cloud
            else -> null
        }
        if (badge != null) {
            Box(Modifier.align(Alignment.BottomEnd).size((size * .48f).dp)
                .background(p.panel, androidx.compose.foundation.shape.CircleShape),
                contentAlignment = Alignment.Center) {
                Glyph(badge, (size * .36f).toInt(), p.text)
            }
        }
    }
}

@Composable
internal fun FavoriteCard(
    row: SectionRow.Favorites, index: Int, selected: Boolean,
    onPick: (String) -> Unit, modifier: Modifier, pressedId: String? = null,
) {
    val p = palette
    val item = row.items.getOrNull(index)
    // A transform inside the original hit area leaves the grid and adjacent labels in place.
    val face = if (pressedId != null && item?.id == pressedId) modifier.graphicsLayer {
        scaleX = .975f
        scaleY = .975f
    } else modifier
    val list = row.view == SectionView.LIST
    val compact = row.view == SectionView.COMPACT && row.items.isNotEmpty()
    val scale = LocalDensity.current.fontScale
    val size = when {
        list -> 98f * scale
        compact -> compactAppHeight(scale)
        p.light -> 157f
        else -> 204f
    }
    val key = row.keys[index]
    if (item == null && key != PIN) {
        ExpandCard(key, selected, list, onPick, modifier.height(size.dp))
        return
    }
    val title = item?.title ?: stringResource(R.string.add_favorites)
    val offline = if (item?.available == false) stringResource(R.string.favorite_unavailable) else null
    val accessible = if (offline == null) title else "$title, $offline"
    val tint = if (selected) p.focusText else p.text
    val secondary = if (selected) p.focusText else p.secondary
    if (compact && item != null) {
        Column(
            face.height(size.dp).target(selected, { onPick(key) }, 24, p.card, p.line, accessible)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            FavoriteSymbol(item, 92, selected)
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center) {
                Label(title, 31, color = tint, strong = true, lines = if (offline == null) 2 else 1,
                    textAlign = TextAlign.Center)
                if (offline != null) Label(offline, 24, color = secondary)
            }
        }
        return
    }
    val fill = when {
        list -> p.panel
        !p.light -> p.card
        else -> Color(0xFFE7EDE4)
    }
    Row(
        face.height(size.dp)
            .target(selected, { onPick(key) }, if (list) 20 else 32, fill, p.line, accessible)
            .drawBehind {
                if (!list) for (i in 0..4) {
                    val r = this.size.height * (.97f + i * .15f)
                    drawCircle(tint.copy(alpha = .085f), r, Offset(this.size.width + this.size.height * .61f, this.size.height * .85f),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(2.5.dp.toPx()))
                }
            }.padding(horizontal = if (list) 28.dp else 34.dp),
        horizontalArrangement = if (list) Arrangement.Start else Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (item == null) Glyph(Icons.Rounded.Add, if (list) 56 else 73, tint)
        else FavoriteSymbol(item, if (list) 70 else if (p.light) 100 else 116, selected)
        Spacer(Modifier.width(26.dp))
        val label = when {
            list -> 38
            offline != null -> 34
            row.keys.size < 3 && row.strip == null && title.length < 20 -> 52
            else -> 40
        }
        Column(Modifier.weight(1f, fill = false)) {
            Label(title, label, color = tint, strong = true, lines = if (list || label > 45) 1 else 2)
            if (offline != null) Label(offline, 25, color = secondary)
        }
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
