package org.quiettv.launcher.home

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
    data object Header : SectionRow(listOf(ALL, NOTIFY, SETTINGS))
    class Media(val session: NowPlaying) : SectionRow(buildList {
        if (session.previous != null) add("prev")
        if (session.toggle != null) add("play")
        if (session.next != null) add("next")
    })
    class Favorites(val apps: List<TvApp>, val first: Boolean) :
        SectionRow(if (apps.isEmpty()) listOf(PIN) else apps.map { "app:${it.id}" })
    class Drive(val volume: Volume) :
        SectionRow(listOf("list:${volume.id}", "grid:${volume.id}"))
    class Message(val status: VolumeStatus, id: String) :
        SectionRow(listOf(if (status == VolumeStatus.NO_ACCESS && id.isEmpty()) ACCESS else "status:$id"))
    class Files(val items: List<Item>, val first: Boolean, val last: Boolean) :
        SectionRow(items.map { it.key })
}

class Sections(
    apps: List<TvApp>,
    now: NowPlaying?,
    volumes: List<Volume>,
    expanded: Map<String,List<String>>,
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
            if (drive.status == VolumeStatus.NO_ACCESS && access == Access.NONE) continue
            add(SectionRow.Drive(drive))
            if (drive.status != VolumeStatus.READY) {
                if (drive.status != VolumeStatus.NO_ACCESS || access == Access.FULL) {
                    add(SectionRow.Message(drive.status, drive.id))
                }
                continue
            }
            val groups = Catalog.items(drive, expanded[drive.id].orEmpty()).chunked(columns)
            groups.forEachIndexed { i, group -> add(SectionRow.Files(group, i == 0, i == groups.lastIndex)) }
        }
    }
    val start = rows.first { it is SectionRow.Favorites }.keys.first()
    val nav = Navigation(rows.map { it.keys })
    fun row(key: String) = nav.locate(key)?.let { rows[it.row] }
    fun file(key: String) = (row(key) as? SectionRow.Files)?.items?.find { it.key == key }
}
