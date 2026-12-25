package org.quiettv.launcher.home

import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import org.quiettv.launcher.R
import org.quiettv.launcher.prefs.FAVORITES_SECTION
import org.quiettv.launcher.prefs.MAX_SECTION_LIMIT
import org.quiettv.launcher.prefs.SectionView

@Composable
internal fun SectionsPanel(model: HomeModel) {
    val context = LocalContext.current
    val p = model.prefs
    val sources = model.volumes.filter { it.id !in p.hiddenVolumes || it.id.isNetworkSection() || it.id.startsWith("iptv:") }
        .associateBy { it.id }
    // A selected channel remains configurable while the publisher has no programs.
    val channels = model.selectedChannels.associateBy { it.key }
    val sections = sources.keys.toList() + channels.keys
    val ordered = p.sections.ordered(sections)
    var focused by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<String?>(null) }

    fun title(id: String): String {
        channels[id]?.let { return it.title }
        val volume = sources[id] ?: return context.getString(R.string.favorites)
        if (id.startsWith("iptv:")) return context.getString(R.string.iptv_section, volume.title)
        return context.getString(if (id.isNetworkSection()) R.string.network_section_title
            else R.string.drive_title, volume.title)
    }
    fun name(view: SectionView) = context.getString(when (view) {
        SectionView.LIST -> R.string.list
        SectionView.TILES -> R.string.tiles
        SectionView.STRIP -> R.string.section_strip
        SectionView.COMPACT -> R.string.section_compact
    })
    fun move(id: String, delta: Int) {
        val prefs = model.prefs
        val order = prefs.sections.ordered(sections)
        val changed = prefs.sections.move(order, id, delta)
        if (changed !== prefs.sections) model.update(prefs.copy(sections = changed))
        focused = id
    }

    val id = editing?.takeIf { it in ordered }
    var adjustLimit by remember(id) { mutableStateOf(false) }
    var returnToLimit by remember(id) { mutableStateOf(false) }
    LaunchedEffect(editing, ordered) { if (editing != null && id == null) editing = null }
    BackHandler(enabled = id != null) {
        if (adjustLimit) adjustLimit = false else editing = null
    }
    if (id == null) {
        val rows = ordered.mapIndexed { index, section ->
            val mode = p.sections.view(section, p.grid)
            Choice(
                section, "${index + 1}. ${title(section)}", name(mode), next = true,
                move = { delta -> move(section, delta) },
            ) {
                focused = section
                editing = section
            }
        }
        Options(context.getString(R.string.sections), rows, context.getString(R.string.sections_help), focused)
    } else if (adjustLimit) {
        val saved = p.sections.limits[id]
        var amount by remember(id) { mutableIntStateOf(saved ?: 6) }
        fun save(count: Int) {
            val prefs = model.prefs
            model.update(prefs.copy(sections = prefs.sections.withLimit(id, count)))
            adjustLimit = false
        }
        val choices = listOf(
            Choice("all", context.getString(R.string.section_unlimited), tick = saved == null) { save(0) },
            Choice("count", context.getString(R.string.section_count), "←   $amount   →",
                tick = saved == amount, adjust = { delta, repeat ->
                    val step = when {
                        repeat >= 40 -> 100
                        repeat >= 20 -> 10
                        else -> 1
                    }
                    amount = (amount + delta * step).coerceIn(1, MAX_SECTION_LIMIT)
                }) { save(amount) },
        )
        Options(context.getString(R.string.section_limit), choices,
            context.getString(R.string.section_limit_hint), if (saved == null) "all" else "count")
    } else {
        val mode = p.sections.view(id, p.grid)
        val rows = buildList {
            SectionView.entries.forEach { view ->
                val symbol = when (view) {
                    SectionView.LIST -> Icons.AutoMirrored.Rounded.ViewList
                    SectionView.TILES -> Icons.Rounded.GridView
                    SectionView.STRIP -> Icons.Rounded.ViewColumn
                    SectionView.COMPACT -> Icons.Rounded.ViewModule
                }
                add(Choice(view.name, name(view), tick = mode == view, symbol = symbol) {
                    val prefs = model.prefs
                    model.update(prefs.copy(sections = prefs.sections.withView(id, view)))
                    editing = null
                })
            }
            add(Choice("limit", context.getString(R.string.section_limit),
                p.sections.limits[id]?.toString() ?: context.getString(R.string.section_unlimited),
                next = true, symbol = Icons.Rounded.FormatListNumbered) {
                returnToLimit = true
                adjustLimit = true
            })
            if (id != FAVORITES_SECTION) {
                val on = id in p.sections.thumbnails
                add(Choice("thumbnails", context.getString(R.string.section_thumbnails),
                    context.getString(if (on) R.string.enabled else R.string.disabled),
                    symbol = Icons.Rounded.Photo) {
                    val prefs = model.prefs
                    model.update(prefs.copy(sections = prefs.sections.toggleThumbnails(id)))
                })
            }
            if (id != ordered.first()) add(Choice("up", context.getString(R.string.section_move_up),
                symbol = Icons.Rounded.KeyboardArrowUp) { move(id, -1); editing = null })
            if (id != ordered.last()) add(Choice("down", context.getString(R.string.section_move_down),
                symbol = Icons.Rounded.KeyboardArrowDown) { move(id, 1); editing = null })
        }
        val hint = when {
            id.startsWith("iptv:") -> context.getString(R.string.iptv_logo_hint)
            id in channels -> context.getString(R.string.channel_thumbnails_hint)
            else -> ""
        }
        Options(title(id), rows, hint, if (returnToLimit) "limit" else mode.name)
    }
}
