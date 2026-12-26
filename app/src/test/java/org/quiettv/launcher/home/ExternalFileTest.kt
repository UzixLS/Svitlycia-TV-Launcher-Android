package org.quiettv.launcher.home

import org.junit.Assert.*
import org.junit.Test
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.Volume
import org.quiettv.launcher.data.VolumeStatus
import org.quiettv.launcher.favorites.*
import org.quiettv.launcher.openwith.viewerActivity

class ExternalFileTest {
    private val video = Entry("Films/one.mp4", "One", Kind.VIDEO, size = 5_000_000_000, modified = 123)
    private val folder = Entry("Films", "Films", Kind.FOLDER, children = listOf(video))
    private val drive = Volume("usb:abc", "Films", VolumeStatus.READY, listOf(folder))
    private val link = requireNotNull(Favorites.entry(drive, video))
    private val item = requireNotNull(Favorites.resolveEntry(drive, link))
    private val actions = ItemActions(item, link, inHistory = true)

    @Test fun systemPlaceholderIsNotAPlayer() {
        assertFalse(viewerActivity("org.example.Stubs\$MediaStub"))
        assertTrue(viewerActivity("org.example.VideoPlayer"))
    }

    @Test fun resolvesTheSelectedLeafEvenWithDuplicateTitles() {
        val other = video.copy(id = "Films/two.mp4")
        val fresh = drive.copy(entries = listOf(folder.copy(children = listOf(other, video))))
        assertSame(video, actions.currentFile(listOf(fresh)))
        assertSame(video, ItemActions(item, link, inFavorites = true).currentFile(listOf(fresh)))
        assertSame(video, ItemActions(item, link).currentFile(listOf(fresh)))
    }

    @Test fun disconnectedReplacedOrAmbiguousFileCannotReuseTheSelection() {
        assertNull(actions.currentFile(emptyList()))
        assertNull(actions.currentFile(listOf(drive, drive)))
        assertNull(actions.currentFile(listOf(drive.copy(id = "usb:new"))))
        assertNull(actions.currentFile(listOf(drive.copy(status = VolumeStatus.NO_ACCESS))))
        for (files in listOf(
            emptyList(), listOf(video, video), listOf(video.copy(size = 1)),
            listOf(video.copy(modified = 111)), listOf(video.copy(kind = Kind.AUDIO)),
        )) assertNull(actions.currentFile(listOf(drive.copy(entries = listOf(folder.copy(children = files))))))
    }

    @Test fun lazyShortcutRequiresTheSameNetworkAndExactTarget() {
        val id = "smb:8bc4e23a-ae85-4da0-8b2f-e00b6f31240f"
        val file = video.copy(id = "$id/Films/one.mp4")
        val nested = folder.copy(id = "$id/Films", children = listOf(file))
        val share = drive.copy(id = id, entries = listOf(nested), sourceToken = fingerprint("test"))
        val saved = requireNotNull(Favorites.entry(share, file))
        val pending = FavoriteItem(saved.id, saved.title, saved.kind, FavoriteState.UNLOADED, volume = id)
        val menu = ItemActions(pending, saved, inFavorites = true)
        assertSame(file, menu.currentFile(listOf(share)))
        assertNull(menu.currentFile(listOf(share.copy(sourceToken = fingerprint("other")))))
        assertNull(menu.currentFile(listOf(share.copy(entries = emptyList()))))
    }
}
