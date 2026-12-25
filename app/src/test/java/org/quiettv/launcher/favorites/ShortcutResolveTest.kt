package org.quiettv.launcher.favorites

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.quiettv.launcher.data.CatalogTree
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.Volume
import org.quiettv.launcher.data.VolumeStatus
import org.quiettv.launcher.home.Catalog
import org.quiettv.launcher.network.favoriteTree
import org.quiettv.launcher.network.replaceFolder
import org.quiettv.launcher.prefs.Preferences
import org.quiettv.launcher.smb.SmbCatalog
import org.quiettv.launcher.smb.SmbLocation

class ShortcutResolveTest {
    private val uuid = "00000000-0000-4000-8000-0123456789ab"
    private val id = "smb:$uuid"
    private val parent = "Каталог/Сериал"
    private val path = "$parent/Сезон 5"
    private val volume = Volume(
        id, "Network", VolumeStatus.READY, listing(""),
        networkToken(SmbLocation("test.invalid", "share")),
    )
    private val folder = listing(parent).single { it.id == "$id/$path" }
    private val link = requireNotNull(Favorites.entry(volume, folder))
    private val prefs = Preferences(favorites = List(4) { "app$it/.Main" }).toggleFavorite(link)

    private fun listing(directory: String): List<Entry> {
        val catalog = SmbCatalog(uuid, directory, false) { null }
        when (directory) {
            "" -> catalog.add("Каталог", true, 0, 0)
            "Каталог" -> catalog.add("Сериал", true, 0, 0)
            parent -> for (n in 1..8) catalog.add("Сезон $n", true, 0, 0)
            path -> for (n in 1..35) catalog.add("Эпизод $n.mkv", false, 100, 1)
            else -> error("Unrelated directory")
        }
        return catalog.entries()
    }

    private fun resolve(current: Volume): FavoriteItem {
        val visible = Catalog.visible(listOf(current), prefs.hiddenVolumes, prefs.types)
        return Favorites.resolve(prefs, emptyList(), visible, emptyList())[4]
    }

    private fun checkOpened(current: Volume) {
        val resolved = resolve(current)
        assertEquals(link.id, resolved.id)
        assertEquals(FavoriteState.READY, resolved.state)
        assertEquals(listOf("$id/Каталог", "$id/$parent"), resolved.parents)
        val target = requireNotNull(resolved.entry)
        assertEquals(folder.id, target.id)
        assertEquals(35, target.children.size)
        val open = resolved.parents + target.id
        val rows = Catalog.items(current, open)
        assertEquals(target.children, rows.filter { !it.close && it.parents == open }.map { it.entry })
    }

    @Test fun repeatedOpenResolvesTheFifthShortcutEvenWithoutANewTreeEmission() = runBlocking {
        assertEquals(FavoriteState.UNLOADED, resolve(volume).state)
        val first = favoriteTree(volume, link) { listing(it) }
        checkOpened(first)
        val flow = MutableStateFlow(first)
        val second = favoriteTree(first, link) { listing(it) }
        assertNotSame(first, second)
        assertEquals(first, second)
        flow.value = second
        assertSame(first, flow.value)
        checkOpened(flow.value)
    }

    @Test fun shortcutCanRestoreTheBranchAfterItsParentWasRefreshed() = runBlocking {
        val loaded = favoriteTree(volume, link) { listing(it) }
        val refreshed = loaded.copy(entries = replaceFolder(
            loaded.entries, "$id/$parent", listing(parent), VolumeStatus.READY,
        ))
        assertTrue(resolve(refreshed).available)
        checkOpened(favoriteTree(refreshed, link) { listing(it) })
    }

    @Test fun cancelledRefreshCannotOverwriteThePreviousBranchOrPreventAnotherOpen() = runBlocking {
        val loaded = favoriteTree(volume, link) { listing(it) }
        try {
            favoriteTree(loaded, link) {
                if (it == path) throw CancellationException()
                listing(it)
            }
            fail("Expected cancellation")
        } catch (_: CancellationException) {
            checkOpened(loaded)
        }
        checkOpened(favoriteTree(loaded, link) { listing(it) })
    }

    @Test fun identicalUsbFolderNamesNeverResolveAnSmbShortcut() {
        val tree = CatalogTree().apply { add(path, "Эпизод 1.mkv", Kind.VIDEO) }
        val usb = Volume("usb:0123-4567", "USB", VolumeStatus.READY, tree.entries())
        val target = usb.entries.single().children.single().children.single()
        val usbLink = requireNotNull(Favorites.entry(usb, target))
        val items = Favorites.resolve(prefs.toggleFavorite(usbLink), emptyList(), listOf(usb), emptyList())
        assertEquals(FavoriteState.OFFLINE, items[4].state)
        assertSame(target, items[5].entry)
        assertEquals(listOf("Каталог", parent), items[5].parents)
    }
}
