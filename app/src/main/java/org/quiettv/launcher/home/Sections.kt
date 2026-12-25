package org.quiettv.launcher.home

import org.quiettv.launcher.channels.AppChannel
import org.quiettv.launcher.data.NowPlaying
import org.quiettv.launcher.data.TvApp
import org.quiettv.launcher.data.Volume
import org.quiettv.launcher.data.VolumeStatus
import org.quiettv.launcher.prefs.FAVORITES_SECTION
import org.quiettv.launcher.prefs.SectionSettings
import org.quiettv.launcher.prefs.SectionView

/** Keys belong to content, never to its current row or grid column. */
const val ALL = "apps"
const val NOTIFY = "notifications"
const val SETTINGS = "settings"
const val PIN = "add"
const val ACCESS = "access"

sealed class SectionRow(
    val keys: List<String>,
    val columns: Int = 1,
    val strip: String? = null,
) {
    // A heading participates in layout but never in D-pad focus.
    open val lazyKey: String get() = keys.first()

    data object Header : SectionRow(listOf(ALL, NOTIFY, SETTINGS))
    class Media(val session: NowPlaying) : SectionRow(buildList {
        if (session.previous != null) add("prev")
        if (session.toggle != null) add("play")
        if (session.next != null) add("next")
    }) {
        override val lazyKey = "media"
    }
    class Favorites(
        val apps: List<TvApp>, val first: Boolean, val view: SectionView = SectionView.TILES,
    ) : SectionRow(
        if (apps.isEmpty()) listOf(PIN) else apps.map { "app:${it.id}" },
        if (view == SectionView.STRIP) 3 else apps.size.coerceAtLeast(1),
        FAVORITES_SECTION.takeIf { view == SectionView.STRIP && apps.isNotEmpty() },
    ) {
        override val lazyKey get() = if (strip == null) super.lazyKey else "favorites-heading"
    }

    sealed class Heading(val id: String) : SectionRow(emptyList())
    class ChannelHeading(id: String, val title: String) : Heading(id) {
        override val lazyKey = "heading:$id"
    }

    class Drive(val volume: Volume) : Heading(volume.id) {
        override val lazyKey = "drive:${volume.id}"
    }

    class Message(val status: VolumeStatus, val id: String) :
        SectionRow(listOf(if (status == VolumeStatus.NO_ACCESS && id.isEmpty()) ACCESS else "status:$id"))

    sealed class Content(
        tiles: List<CatalogTile>, val first: Boolean, val last: Boolean, columns: Int, strip: String?,
    ) : SectionRow(if (tiles.size == 1) listOf(tiles[0].key) else tiles.map { it.key }, columns, strip) {
        abstract val items: List<CatalogTile>
    }

    class Files(
        override val items: List<Item>, first: Boolean, last: Boolean,
        columns: Int, strip: String? = null,
    ) : Content(items, first, last, columns, strip)

    class Cards(
        val id: String, override val items: List<Program>, val offset: Int, last: Boolean,
        columns: Int, strip: String?,
    ) : Content(items, offset == 0, last, columns, strip)
}

sealed interface BackTarget {
    data class Collapse(val folder: Item) : BackTarget
    data class DriveStart(val key: String) : BackTarget
    data object Top : BackTarget
    data object AtStart : BackTarget
}

class Sections(
    apps: List<TvApp>,
    now: NowPlaying?,
    volumes: List<Volume>,
    expanded: Map<String, List<String>>,
    columns: Int,
    access: Access,
    settings: SectionSettings = SectionSettings(),
    grid: Boolean = columns > 1,
    channels: List<AppChannel> = emptyList(),
    sources: Map<String, TvApp> = emptyMap(),
) {
    private val programs = mutableMapOf<String, List<Program>>()
    val rows = buildList {
        add(SectionRow.Header)
        now?.let { SectionRow.Media(it) }?.takeIf { it.keys.isNotEmpty() }?.let { add(it) }
        val drives = volumes.associateBy { it.id }
        val feeds = channels.filter { it.key.startsWith("channel:") && it.cards.isNotEmpty() }.associateBy { it.key }
        var needsPermission = access != Access.FULL
        for (id in settings.ordered(drives.keys.toList() + feeds.keys)) {
            val view = settings.view(id, grid)
            if (id == FAVORITES_SECTION) {
                val count = when (view) {
                    SectionView.LIST -> 1
                    SectionView.TILES -> 3
                    SectionView.STRIP -> apps.size.coerceAtLeast(1)
                }
                if (apps.isEmpty()) add(SectionRow.Favorites(emptyList(), true, view))
                apps.chunked(count).forEachIndexed { index, group ->
                    add(SectionRow.Favorites(group, index == 0, view))
                }
                continue
            }
            val channel = feeds[id]
            if (channel != null) {
                val items = channel.cards.distinctBy { it.key }.map { Program(id, it, sources[it.sourcePackage]) }
                programs[id] = items
                add(SectionRow.ChannelHeading(id, channel.title))
                val count = when (view) {
                    SectionView.LIST -> 1
                    SectionView.TILES -> columns.coerceIn(2, 4)
                    SectionView.STRIP -> 3
                }
                val strip = view == SectionView.STRIP
                val size = if (strip) items.size else count
                for (offset in items.indices step size) {
                    val end = minOf(items.size, offset + size)
                    add(SectionRow.Cards(id, items.subList(offset, end), offset, end == items.size,
                        count, id.takeIf { strip }))
                }
                continue
            }
            val drive = drives.getValue(id)
            if (!id.isNetworkSection()) {
                if (needsPermission) {
                    add(SectionRow.Message(VolumeStatus.NO_ACCESS, ""))
                    needsPermission = false
                }
                if (drive.status == VolumeStatus.NO_ACCESS && access != Access.FULL) continue
            }
            add(SectionRow.Drive(drive))
            if (drive.status != VolumeStatus.READY || drive.entries.isEmpty()) {
                val status = if (drive.status == VolumeStatus.READY) VolumeStatus.EMPTY else drive.status
                add(SectionRow.Message(status, drive.id))
                continue
            }
            val items = Catalog.items(drive, expanded[drive.id].orEmpty())
            if (view == SectionView.STRIP) {
                // Three slots let the selected folder, Close and the first child coexist.
                add(SectionRow.Files(items, true, true, columns.coerceAtLeast(3), id))
                continue
            }
            val count = if (view == SectionView.LIST) 1 else columns.coerceAtLeast(2)
            for (offset in items.indices step count) {
                val end = minOf(offset + count, items.size)
                val group = if (count == 1) listOf(items[offset]) else items.subList(offset, end)
                add(SectionRow.Files(group, offset == 0, end == items.size, count))
            }
        }
    }
    val start = rows.first { it !is SectionRow.Media && it !== SectionRow.Header && it.keys.isNotEmpty() }.keys.first()
    val nav = Navigation(rows.map { it.keys })
    val strips = rows.filter { it.strip != null }.associateBy { it.strip!! }

    fun row(key: String) = nav.locate(key)?.let { rows[it.row] }

    fun program(key: String): Program? {
        val cell = nav.locate(key) ?: return null
        return (rows[cell.row] as? SectionRow.Cards)?.items?.get(cell.col)
    }

    fun programKey(id: String, index: Int): String? =
        programs[id]?.let { it[index.coerceIn(it.indices)].key }

    fun file(key: String): Item? {
        val cell = nav.locate(key) ?: return null
        return (rows[cell.row] as? SectionRow.Files)?.items?.get(cell.col)
    }

    /** A root target is resolved from the drive's own siblings, never from an expanded child. */
    fun back(active: String): BackTarget {
        if (active == start) return BackTarget.AtStart
        val card = program(active)
        if (card != null) {
            val first = programKey(card.channel, 0) ?: return BackTarget.Top
            return if (active == first) BackTarget.Top else BackTarget.DriveStart(first)
        }
        val selected = file(active) ?: return BackTarget.Top
        val parentId = selected.parents.lastOrNull()
        if (parentId != null) {
            val parent = file(Item.keyOf(selected.volume, parentId)) ?: return BackTarget.Top
            return BackTarget.Collapse(parent)
        }
        val key = Item.keyOf(selected.volume, selected.siblings.first().id)
        return if (active == key) BackTarget.Top else BackTarget.DriveStart(key)
    }
}
