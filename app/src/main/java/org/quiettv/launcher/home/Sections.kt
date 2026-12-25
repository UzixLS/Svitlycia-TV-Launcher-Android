package org.quiettv.launcher.home

import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.NowPlaying
import org.quiettv.launcher.data.TvApp
import org.quiettv.launcher.data.Volume
import org.quiettv.launcher.data.VolumeStatus

/** Keys belong to content, never to its current row or grid column. */
const val ALL = "apps"
const val NOTIFY = "notifications"
const val SETTINGS = "settings"
const val PIN = "add"
const val ACCESS = "access"

sealed class SectionRow(val keys: List<String>) {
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
    class Favorites(val apps: List<TvApp>, val first: Boolean) :
        SectionRow(if (apps.isEmpty()) listOf(PIN) else apps.map { "app:${it.id}" })

    class Drive(val volume: Volume) : SectionRow(emptyList()) {
        override val lazyKey = "drive:${volume.id}"
    }

    class Message(val status: VolumeStatus, id: String) :
        SectionRow(listOf(if (status == VolumeStatus.NO_ACCESS && id.isEmpty()) ACCESS else "status:$id"))

    class Files(val items: List<Item>, val first: Boolean, val last: Boolean) :
        SectionRow(if (items.size == 1) listOf(items[0].key) else items.map { it.key })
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
) {
    val rows = buildList {
        add(SectionRow.Header)
        now?.let { SectionRow.Media(it) }?.takeIf { it.keys.isNotEmpty() }?.let { add(it) }
        if (apps.isEmpty()) add(SectionRow.Favorites(emptyList(), true))
        apps.chunked(if (apps.size < 3) 2 else 3).forEachIndexed { index, group ->
            add(SectionRow.Favorites(group, index == 0))
        }
        if (volumes.isNotEmpty() && access != Access.FULL) {
            add(SectionRow.Message(VolumeStatus.NO_ACCESS, ""))
        }
        for (drive in volumes) {
            // Access is requested once above. Do not leave an orphan heading with nothing to select.
            if (drive.status == VolumeStatus.NO_ACCESS && access != Access.FULL) continue
            add(SectionRow.Drive(drive))
            if (drive.status != VolumeStatus.READY || drive.entries.isEmpty()) {
                val status = if (drive.status == VolumeStatus.READY) VolumeStatus.EMPTY else drive.status
                add(SectionRow.Message(status, drive.id))
                continue
            }
            val items = Catalog.items(drive, expanded[drive.id].orEmpty())
            for (offset in items.indices step columns) {
                val end = minOf(offset + columns, items.size)
                val group = if (columns == 1) listOf(items[offset]) else items.subList(offset, end)
                add(SectionRow.Files(group, first = offset == 0, last = end == items.size))
            }
        }
    }
    val start = rows.first { it is SectionRow.Favorites }.keys.first()
    val nav = Navigation(rows.map { it.keys })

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
        val siblings = selected.siblings
        val first = siblings.firstOrNull { it.kind != Kind.FOLDER } ?: siblings.first()
        val key = Item.keyOf(selected.volume, first.id)
        return if (active == key) BackTarget.Top else BackTarget.DriveStart(key)
    }
}
