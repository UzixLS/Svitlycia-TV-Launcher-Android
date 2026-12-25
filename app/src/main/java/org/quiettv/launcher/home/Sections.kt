package org.quiettv.launcher.home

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

    class Drive(val volume: Volume) : SectionRow(emptyList()) {
        override val lazyKey = "drive:${volume.id}"
    }

    class Message(val status: VolumeStatus, val id: String) :
        SectionRow(listOf(if (status == VolumeStatus.NO_ACCESS && id.isEmpty()) ACCESS else "status:$id"))

    class Files(
        val items: List<Item>, val first: Boolean, val last: Boolean,
        columns: Int, strip: String? = null,
    ) : SectionRow(if (items.size == 1) listOf(items[0].key) else items.map { it.key }, columns, strip)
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
) {
    val rows = buildList {
        add(SectionRow.Header)
        now?.let { SectionRow.Media(it) }?.takeIf { it.keys.isNotEmpty() }?.let { add(it) }
        val drives = volumes.associateBy { it.id }
        var needsPermission = access != Access.FULL
        for (id in settings.ordered(drives.keys.toList())) {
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

    fun file(key: String): Item? {
        val cell = nav.locate(key) ?: return null
        return (rows[cell.row] as? SectionRow.Files)?.items?.get(cell.col)
    }

    /** A root target is resolved from the drive's own siblings, never from an expanded child. */
    fun back(active: String): BackTarget {
        if (active == start) return BackTarget.AtStart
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
