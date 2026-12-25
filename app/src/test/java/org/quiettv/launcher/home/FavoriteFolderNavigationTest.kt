package org.quiettv.launcher.home

import org.junit.Assert.*
import org.junit.Test
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.Volume
import org.quiettv.launcher.data.VolumeStatus
import org.quiettv.launcher.favorites.FavoriteState
import org.quiettv.launcher.favorites.FavoriteItem
import org.quiettv.launcher.favorites.Favorites
import org.quiettv.launcher.prefs.FAVORITES_SECTION
import org.quiettv.launcher.prefs.Preferences
import org.quiettv.launcher.prefs.SectionSettings
import org.quiettv.launcher.prefs.SectionView

/** Real shortcut identities, filtered trees and navigator, with synthetic in-memory snapshots. */
class FavoriteFolderNavigationTest {
    private val share = "smb:00000000-0000-4000-8000-000000000001"
    private val disk = "usb:test"

    private class Fixture(val volume: String, view: SectionView, limited: Boolean) {
        private fun film(id: String) = Entry(id, "Film", Kind.VIDEO)
        private fun directory(id: String, children: List<Entry>) =
            Entry(id, id.substringAfterLast('/'), Kind.FOLDER, children = children)

        private val base = "$volume/Library"
        private val series = "$base/Series"
        val folder = directory("$series/Season", List(7) { film("$series/Season/Episode$it") })
        val first = folder.children.first()
        val path = listOf(base, series, folder.id)
        val root = directory(base, listOf(directory(series, List(8) {
            directory("$series/Other$it", listOf(film("$series/Other$it/Item")))
        } + folder)))
        val data = Volume(volume, "Library", VolumeStatus.READY,
            List(9) { film("$volume/Item$it") } + root, sourceToken = "a".repeat(43))
        val link = requireNotNull(Favorites.entry(data, folder))
        private val ids = listOf(FAVORITES_SECTION, volume)
        private val settings = SectionSettings(
            order = ids,
            views = ids.associateWith { view },
            limits = if (limited) ids.associateWith { 2 } else emptyMap(),
        )
        val prefs = Preferences(favorites = List(7) { "app$it" }, sections = settings).toggleFavorite(link)
        val cursor = HomeCursor()

        fun catalog(
            snapshot: Volume = data,
            preferences: Preferences = prefs,
            keep: Pair<String, Set<String>>? = null,
        ): CatalogNavigator {
            val originals = Catalog.visible(listOf(snapshot), preferences.hiddenVolumes, preferences.types)
            val favorites = Favorites.resolve(preferences, emptyList(), originals, emptyList())
            val drives = Favorites.visible(originals, preferences, keep)
            return CatalogNavigator(cursor, RowGeometry(1f, 1f, 3, false)) { paths, full ->
                Sections(favorites, null, drives, paths, 3, Access.FULL, preferences.sections, fullSection = full)
            }.apply { refresh() }
        }

        fun open(nav: CatalogNavigator) {
            val target = requireNotNull(nav.structure.favorite(nav.current.value))
            assertEquals(link.id, target.id)
            assertEquals(FavoriteState.READY, target.state)
            val entry = requireNotNull(target.entry)
            assertEquals(path, target.parents + entry.id)
            assertTrue(nav.jumpToFolder(requireNotNull(target.volume), target.parents + entry.id, target.id))
            assertInside(nav)
        }

        fun assertInside(nav: CatalogNavigator) {
            assertEquals(path, cursor.paths[volume])
            for (id in path) assertTrue(nav.structure.file(Item.keyOf(volume, id))?.expanded == true)
            val key = Item.keyOf(volume, first.id)
            assertEquals(key, nav.current.value)
            val active = nav.frame.files.single { !it.leaving && it.cell.key == key }
            assertTrue(active.x(1f) in 0f..(active.cell.row.columns - 1f))
            assertTrue(active.y(1f) in 0f..(nav.frame.viewport - active.cell.height).toFloat())
            assertFalse(active.clip(1f).empty)
        }

        fun back(nav: CatalogNavigator) {
            nav.back { fail("Unexpected launcher exit") }
            assertEquals(favoriteKey(link.id), nav.current.value)
            assertTrue(cursor.paths.isEmpty())
        }
    }

    @Test fun deepShortcutOpensFirstChildAndReturnsEvenWhenBothSectionsAreLimited() {
        for (volume in listOf(share, disk)) for (view in SectionView.entries) {
            for (limited in listOf(false, true)) with(Fixture(volume, view, limited)) {
                val nav = catalog()
                assertTrue(nav.focusFavorite(link.id))
                open(nav)
                val refreshed = catalog()
                assertInside(refreshed)
                back(refreshed)
            }
        }
    }

    @Test fun selectionSurvivesLoadingAncestorsBeforeTheJump() {
        val scene = Fixture(share, SectionView.COMPACT, limited = true)
        with(scene) {
            val pending = root.copy(status = VolumeStatus.SCANNING, children = emptyList())
            val loading = catalog(data.copy(entries = data.entries.dropLast(1) + pending))
            assertTrue(loading.focusFavorite(link.id))
            assertEquals(FavoriteState.UNLOADED, loading.structure.favorite(loading.current.value)?.state)
            assertFalse(loading.jumpToFolder(share, path, link.id))
            assertEquals(favoriteKey(link.id), loading.current.value)
            assertTrue(cursor.paths.isEmpty())
            val ready = catalog()
            open(ready)
            back(ready)
        }
    }

    @Test fun hiddenAncestorCanBeRetainedJustForTheShortcutVisit() {
        with(Fixture(share, SectionView.TILES, limited = true)) {
            val hidden = prefs.hide(requireNotNull(Favorites.entry(data, root)))
            val normal = catalog(preferences = hidden)
            assertTrue(normal.focusFavorite(link.id))
            assertFalse(normal.jumpToFolder(share, path, link.id))
            val temporary = catalog(preferences = hidden, keep = share to path.toSet())
            open(temporary)
            back(temporary)
            val after = catalog(preferences = hidden)
            assertEquals(favoriteKey(link.id), after.current.value)
            assertFalse(after.jumpToFolder(share, path, link.id))
        }
    }

    @Test fun lastFavoriteInSecondRowJumpsPastLargeSectionToFifthNestedSeason() {
        fun folder(id: String, children: List<Entry>) =
            Entry(id, id.substringAfterLast('/'), Kind.FOLDER, children = children)
        val library = "$share/Library"
        val series = "$library/Series"
        val seasons = List(8) { i ->
            val label = "Season " + (i + 1)
            val id = "$series/$label"
            folder(id, List(35) { Entry("$id/Episode$it", "Episode $it", Kind.VIDEO) })
        }
        val season = seasons[4]
        val data = Volume(share, "Library", VolumeStatus.READY,
            listOf(folder(library, listOf(folder(series, seasons)))), sourceToken = "a".repeat(43))
        val large = Volume(disk, "Other", VolumeStatus.READY,
            List(3000) { Entry("entry$it", "Item $it", Kind.VIDEO) })
        val apps = List(4) { FavoriteItem("app$it", "App $it") }
        val link = requireNotNull(Favorites.entry(data, season))
        val prefs = Preferences(favorites = apps.map { it.id }).toggleFavorite(link)
        val drives = Catalog.visible(listOf(large, data), prefs.hiddenVolumes, prefs.types)
        val resolved = Favorites.resolve(prefs, emptyList(), drives, emptyList()).last()
        assertEquals("Season 5", resolved.title)
        assertEquals(35, resolved.entry?.children?.size)
        assertEquals(listOf(library, series), resolved.parents)

        for (view in SectionView.entries) for (limited in listOf(false, true)) {
            val settings = SectionSettings(
                order = listOf(FAVORITES_SECTION, disk, share),
                views = mapOf(FAVORITES_SECTION to SectionView.TILES, disk to SectionView.LIST, share to view),
                limits = if (limited) mapOf(share to 2) else emptyMap(),
            )
            val cursor = HomeCursor()
            fun navigator() = CatalogNavigator(cursor, RowGeometry(1f, 1f, 1, false)) { paths, full ->
                Sections(apps + resolved, null, drives, paths, 3, Access.FULL, settings, grid = false,
                    fullSection = full)
            }.apply { refresh() }
            val nav = navigator()
            nav.move(1, 0)
            nav.move(0, 1)
            val target = requireNotNull(nav.structure.favorite(nav.current.value))
            assertEquals(link.id, target.id)
            assertEquals(1, nav.structure.nav.locate(nav.current.value)?.col)
            assertTrue(nav.jumpToFolder(share, target.parents + requireNotNull(target.entry).id, target.id))
            val key = Item.keyOf(share, season.children.first().id)
            assertEquals(key, nav.current.value)
            assertEquals(35, nav.structure.file(key)?.siblings?.size)
            val selected = nav.frame.files.single { !it.leaving && it.cell.key == key }
            assertTrue(selected.y(1f) in 0f..(nav.frame.viewport - selected.cell.height).toFloat())
            assertFalse(selected.clip(1f).empty)
            nav.frame.fraction = .4f
            val rebuilt = navigator()
            assertEquals(key, rebuilt.current.value)
            rebuilt.back { fail("Unexpected launcher exit") }
            assertEquals(favoriteKey(link.id), rebuilt.current.value)
        }
    }
}
