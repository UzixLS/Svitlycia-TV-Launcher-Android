package org.quiettv.launcher.home

import org.junit.Assert.*
import org.junit.Test
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.Volume
import org.quiettv.launcher.data.VolumeStatus
import org.quiettv.launcher.favorites.FavoriteItem
import org.quiettv.launcher.favorites.FavoriteKind
import org.quiettv.launcher.prefs.Preferences

class ShortcutDestinationTest {
    private val source = "smb:test"
    private val film = Entry("series/episode", "Episode", Kind.VIDEO)
    private fun resolved(entry: Entry, volume: String = source) = FavoriteItem(
        "shortcut", entry.title, FavoriteKind.valueOf(entry.kind.name),
        volume = volume, entry = entry, parents = listOf("series"),
    )

    @Test fun singleVideoNeverNeedsToScanTheQueueEvenWhenRestarting() {
        for (action in listOf(FavoriteAction.OPEN, FavoriteAction.RESTART)) {
            val request = FavoriteRequest("shortcut", action)
            val item = request.destination(resolved(film)) { error("Unnecessary directory filter") }
            assertEquals(listOf(film), (item as ShortcutPlayback).file.queue().items)
        }
    }

    @Test fun historyLocatesTheOriginalAndRevealsOnlyItsPathForTheVisit() {
        for (origin in listOf(ShortcutOrigin.RECENT, ShortcutOrigin.MENU)) {
            val request = FavoriteRequest("shortcut", FavoriteAction.OPEN, origin)
            val item = request.destination(resolved(film)) { error("History should not play files") }
            val jump = item as FavoriteJumpRequest
            assertFalse(jump.folder)
            assertEquals(origin, jump.origin)
            assertEquals(film.id, jump.entry)
            assertNull(jump.visiblePath(Preferences()))
            assertEquals(source to setOf("series", film.id), jump.visiblePath(Preferences(hiddenVolumes = setOf(source))))
        }
    }

    @Test fun locateLeavesFolderClosedWhileOpenEntersIt() {
        val folder = resolved(film.copy(kind = Kind.FOLDER))
        for (action in listOf(FavoriteAction.OPEN, FavoriteAction.LOCATE)) {
            val request = FavoriteRequest("shortcut", action)
            val jump = request.destination(folder) { error("Unexpected listing") } as FavoriteJumpRequest
            assertEquals(action == FavoriteAction.OPEN, jump.folder)
            val hidden = Preferences(hiddenVolumes = setOf(source))
            assertEquals(jump.folder, jump.visiblePath(hidden) != null)
        }
    }

    @Test fun queuesUseOnlyVisibleSiblingsAndAHiddenShortcutPlaysAlone() {
        for (kind in listOf(Kind.AUDIO, Kind.PHOTO, Kind.VIDEO)) {
            val channel = kind == Kind.VIDEO
            val volume = if (channel) "iptv:test" else source
            val origin = if (channel) ShortcutOrigin.RECENT else ShortcutOrigin.FAVORITES
            val file = film.copy(kind = kind)
            val other = file.copy(id = "series/next")
            val request = FavoriteRequest("shortcut", FavoriteAction.OPEN, origin)
            fun resolve(children: List<Entry>): Playback {
                val dir = Entry("series", "Folder", Kind.FOLDER, children = children)
                val result = request.destination(resolved(file, volume)) {
                    listOf(Volume(volume, "Library", VolumeStatus.READY, listOf(dir)))
                }
                return (result as ShortcutPlayback).file.queue()
            }
            assertEquals(listOf(other, file), resolve(listOf(other, file)).items)
            assertEquals(1, resolve(listOf(other, file)).startIndex)
            assertEquals(listOf(file), resolve(listOf(other)).items)
        }
    }
}
