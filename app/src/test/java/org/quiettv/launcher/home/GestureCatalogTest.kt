package org.quiettv.launcher.home

import org.junit.Assert.*
import org.junit.Test
import org.quiettv.launcher.channels.AppChannel
import org.quiettv.launcher.channels.ChannelCard
import org.quiettv.launcher.data.*
import org.quiettv.launcher.favorites.*
import org.quiettv.launcher.prefs.*
import org.quiettv.launcher.recent.resolveRecent

class GestureCatalogTest {
    private val source = "usb:abcd-ef01"
    private val files = List(12) { Entry("$it.mp4", "Episode", Kind.VIDEO, size = 5_000_000_000L) }
    private fun key(entry: Entry) = Item.keyOf(source, entry.id)
    private fun catalog(
        cursor: HomeCursor, view: SectionView, entries: List<Entry>, limit: Int,
        first: Boolean = false,
    ): CatalogNavigator {
        val sections = if (first) listOf(source, FAVORITES_SECTION) else listOf(FAVORITES_SECTION, source)
        val prefs = SectionSettings(sections, sections.associateWith { view }).withLimit(source, limit)
        val disk = Volume(source, "Library", VolumeStatus.READY, entries)
        return CatalogNavigator(cursor, RowGeometry(1f, 1f, 3, false)) { paths, full ->
            Sections(emptyList(), null, listOf(disk), paths, 3, Access.FULL, prefs, fullSection = full)
        }.apply { refresh() }
    }

    @Test fun insertionBeforeSelectedFileDoesNotRetargetLongOkAtThePreviewEdge() {
        for (view in SectionView.entries) {
            val cursor = HomeCursor()
            var nav = catalog(cursor, view, files, 3)
            val chosen = files[2]
            val down = key(chosen)
            nav.choose(down)
            var held: ItemActions? = null
            val updated = Volume(source, "Library", VolumeStatus.READY, listOf(files.last()) + files.dropLast(1))
            val pressed = requireNotNull(nav.pressIdentity(listOf(updated.copy(entries = files))))
            val gesture = OkGesture(500, { fail("Unexpected tap") }) {
                if (nav.pressIdentity(listOf(updated)) == pressed) {
                    held = nav.structure.actions(down, Preferences(), listOf(updated), emptyList())
                }
            }
            gesture.advance(490)
            nav = catalog(cursor, view, updated.entries, 3)
            gesture.advance(520)
            gesture.advance(700, released = true)
            assertEquals(view.name, down, nav.current.value)
            assertSame(chosen, held?.currentFile(listOf(updated)))
            assertEquals(source, cursor.fullSection)
            nav.choose(PIN)
            assertNull(cursor.fullSection)
            assertFalse(down in nav.structure.nav)
        }
    }

    @Test fun aReadyFirstFileSurvivesInsertionButAnEarlierStartupSectionStillWins() {
        val initial = Volume(source, "Library", VolumeStatus.READY, files)
        val earlier = initial.copy(id = "usb:another")
        val prefs = SectionSettings(order = listOf(earlier.id, source))
        val cursor = HomeCursor()
        fun build(vararg drives: Volume) =
            CatalogNavigator(cursor, RowGeometry(1f, 1f, 1, false)) { paths, full ->
                Sections(emptyList(), null, drives.toList(), paths, 1, Access.FULL, prefs, fullSection = full)
            }.apply { refresh() }
        assertEquals(PIN, build().current.value)
        assertEquals(key(files.first()), build(initial).current.value)
        assertEquals(Item.keyOf(earlier.id, files.first().id), build(initial, earlier).current.value)
        val reordered = earlier.copy(entries = files.reversed())
        assertEquals(Item.keyOf(earlier.id, files.first().id), build(initial, reordered).current.value)
    }

    @Test fun tapOrHoldCannotSwitchToAReplacementAtTheSamePathOrToItsNeighbour() {
        val selected = files[2]
        val disk = Volume(source, "Library", VolumeStatus.READY, files)
        val unchanged = selected.copy(durationMs = 45_000)
        val replacements = listOf(null, selected.copy(size = 7), selected.copy(modified = 42),
            selected.copy(kind = Kind.AUDIO), unchanged)
        for (next in replacements) for (held in listOf(false, true)) {
            val cursor = HomeCursor()
            var nav = catalog(cursor, SectionView.LIST, files, 0)
            nav.choose(key(selected))
            val before = requireNotNull(nav.pressIdentity(listOf(disk)))
            val context = requireNotNull(nav.structure.actions(nav.current.value, Preferences(), listOf(disk), emptyList()))
            val fresh = disk.copy(entries = (files - selected) + listOfNotNull(next))
            val queued = nav.pressIdentity(listOf(disk), pendingDrives = listOf(fresh))
            if (next === unchanged) assertEquals(before, queued) else assertNull(queued)
            var activated: ItemActions? = null
            fun choose() {
                if (before == nav.pressIdentity(listOf(fresh))) {
                    activated = nav.structure.actions(nav.current.value, Preferences(), listOf(fresh), emptyList())
                }
            }
            val gesture = OkGesture(500, { if (held) fail("Tap after hold") else choose() },
                { if (!held) fail("Unexpected hold") else choose() })
            gesture.advance(210)
            nav = catalog(cursor, SectionView.LIST, fresh.entries, 0)
            if (held) gesture.advance(501)
            gesture.advance(if (held) 700 else 400, released = true)
            val expected = next.takeIf { it === unchanged }
            assertSame(expected, context.currentFile(listOf(fresh)))
            assertSame(expected, activated?.item?.entry)
        }
    }

    @Test fun pressRejectsReusedChannelRowOrDifferentSmbEndpointButNotArtworkRefresh() {
        val id = "channel:org.example:row:81"
        val card = ChannelCard("$id:card:2", "Show", "org.example", "demo://clip/42")
        fun feed(entry: ChannelCard, pending: ChannelCard? = null) =
            CatalogNavigator(HomeCursor(), RowGeometry(1f, 1f, 1, false)) { paths, full ->
            Sections(emptyList(), null, emptyList(), paths, 1, Access.NONE,
                channels = listOf(AppChannel(id, "TV", listOf(entry))), fullSection = full)
        }.apply { refresh(); move(0, 1) }.pressIdentity(emptyList(),
            pendingFeeds = pending?.let { listOf(AppChannel(id, "TV", listOf(it))) })
        assertNotNull(feed(card))
        assertEquals(feed(card), feed(card, card.copy(title = "Other title")))
        assertNull(feed(card, card.copy(activityName = "org.example.New")))
        assertEquals(feed(card), feed(card.copy(posterArtUri = "https://example.org/new")))
        assertNotEquals(feed(card), feed(card.copy(dataUri = "demo://clip/other")))
        val smb = "smb:ac13a0e9-bac2-4516-b6a8-919e87fa2405"
        val entry = files.first().copy(id = "$smb/scene.mp4")
        val folder = Volume(smb, "Library", VolumeStatus.READY, listOf(entry), fingerprint("first"))
        val nav = CatalogNavigator(HomeCursor(), RowGeometry(1f, 1f, 1, false)) { paths, full ->
            Sections(emptyList(), null, listOf(folder), paths, 1, Access.FULL, fullSection = full)
        }.apply { refresh(); move(0, 1) }
        val changed = folder.copy(sourceToken = fingerprint("second"))
        assertNotEquals(nav.pressIdentity(listOf(folder)), nav.pressIdentity(listOf(changed)))
    }

    @Test fun changingAThousandRowsBeforeTheSelectionKeepsTheSameTargetAndVisibleWindowBounded() {
        val entries = List(12_000) { files.first().copy(id = "$it.mp4") }
        val disk = Volume(source, "Library", VolumeStatus.READY, entries)
        val fresh = disk.copy(entries = entries.drop(1000) + entries.take(1000))
        for (view in SectionView.entries) {
            val cursor = HomeCursor()
            val nav = catalog(cursor, view, entries, 0)
            nav.choose(key(entries[512]))
            val pressed = requireNotNull(nav.pressIdentity(listOf(disk)))
            val changed = catalog(cursor, view, fresh.entries, 2)
            assertEquals(pressed, changed.pressIdentity(listOf(fresh)))
            assertSame(entries[512], changed.structure.file(changed.current.value)?.entry)
            assertTrue(changed.frame.files.size <= 32)
            val tile = changed.frame.files.single { !it.leaving && it.cell.key == changed.current.value }
            assertTrue(tile.x(1f) in 0f..(tile.cell.row.columns - 1f))
            assertTrue(tile.y(1f) in 0f..(changed.frame.viewport - tile.cell.height).toFloat())
        }
    }

    @Test fun newlySelectedLimitRevealsOnlyTheFocusedSectionWhileTheFileExists() {
        for (view in SectionView.entries) {
            val cursor = HomeCursor()
            val old = catalog(cursor, view, files, 0)
            val selection = key(files[10])
            old.choose(selection)
            val reduced = catalog(cursor, view, files.reversed(), 1, first = true)
            assertEquals(view.name, selection, reduced.current.value)
            assertTrue(moreKey(source) !in reduced.structure.nav)
            val removed = catalog(cursor, view, files.filterNot { it === files[10] }, 1)
            assertNotEquals(selection, removed.current.value)
            assertTrue(removed.current.value in removed.structure.nav)
        }
    }

    @Test fun firstBackWorksAsSoonAsTheActiveLimitNoLongerClipsTheSource() {
        for (view in SectionView.entries) for (limit in listOf(0, 3, 12)) {
            val cursor = HomeCursor()
            val old = catalog(cursor, view, files, 3)
            assertTrue(old.expandSection(moreKey(source)))
            val chosen = files.last()
            old.choose(key(chosen))
            val available = if (limit == 3) files.takeLast(3) else files
            val changed = catalog(cursor, view, available, limit)
            assertEquals(key(chosen), changed.current.value)
            changed.back { fail("Unexpected exit") }
            assertEquals("$view limit $limit", key(available.first()), changed.current.value)
            assertNull(cursor.fullSection)
        }
    }

    @Test fun enteringANestedFolderBeforeTheOuterOpeningEndsKeepsLaterRowsInTheirOwnSlots() {
        val nested = Entry("series/mini", "Subfolder", Kind.FOLDER, children = files.take(2))
        val later = Entry("series/next", "Next folder", Kind.FOLDER, children = files.takeLast(1))
        val root = Entry("series", "Series", Kind.FOLDER, children = listOf(nested, later))
        for (split in listOf(.05f, .43f, .76f, 1f)) {
            val nav = catalog(HomeCursor(), SectionView.LIST, listOf(root), 0)
            nav.choose(key(root))
            nav.expand(requireNotNull(nav.structure.file(key(root))))
            nav.frame.fraction = split
            assertEquals(key(nested), nav.current.value)
            nav.expand(requireNotNull(nav.structure.file(nav.current.value)))
            for (row in nav.frame.files.filterNot { it.leaving }) {
                assertEquals("t=$split ${row.cell.key}", row.cell.y, row.y(1f), .001f)
                assertEquals(CellClip.FULL, row.clip(1f))
            }
        }
    }

    @Test fun sameNamedFilesStayDistinctAcrossHistoryFavoritesAndARefresh() {
        val remote = "smb:ac13a0e9-bac2-4516-b6a8-919e87fa2405"
        val disks = listOf(source, remote).map { id ->
            val folders = listOf("A", "B").map { label ->
                val path = if (id == remote) "$remote/$label" else label
                val movie = files.first().copy(id = "$path/Scene.mp4")
                Entry(path, "Season", Kind.FOLDER, children = listOf(movie))
            }
            Volume(id, "Library", VolumeStatus.READY, folders, sourceToken = fingerprint("lab"))
        }
        val links = disks.flatMap { disk ->
            disk.entries.map { requireNotNull(Favorites.entry(disk, it.children.single())) }
        }
        val prefs = Preferences(favorites = links.map { it.id }, favoriteLinks = links.associateBy { it.id })
        val favorites = Favorites.resolve(prefs, emptyList(), disks, emptyList())
        val recent = resolveRecent(links.reversed(), disks, emptyList())
        assertEquals(4, recent.map { it.title }.distinct().size)
        val latest = disks.reversed().map { it.copy(entries = it.entries.reversed()) }
        for (view in SectionView.entries) {
            val sections = listOf(FAVORITES_SECTION, RECENT_SECTION, source, remote)
            val settings = SectionSettings(sections, sections.associateWith { view }, limits = sections.associateWith { 1 })
            val nav = CatalogNavigator(HomeCursor(), RowGeometry(1f, 1f, 3, false)) { paths, full ->
                Sections(favorites, null, disks, paths, 3, Access.FULL, settings, fullSection = full, recent = recent)
            }.apply { refresh() }
            for (history in listOf(false, true)) {
                val section = if (history) RECENT_SECTION else FAVORITES_SECTION
                assertTrue(nav.expandSection(moreKey(section)))
                for (link in links) {
                    val id = if (history) recentKey(link.id) else favoriteKey(link.id)
                    nav.choose(id)
                    val target = if (history) ItemActions(requireNotNull(nav.structure.recent(id)), link, inHistory = true)
                        else requireNotNull(nav.structure.actions(id, prefs, disks, emptyList()))
                    val exact = requireNotNull(target.currentFile(latest))
                    assertSame(favorites.single { it.id == link.id }.entry, exact)
                    assertTrue(nav.jumpToEntry(requireNotNull(target.item.volume), target.item.parents, exact.id, link.id,
                        if (history) ShortcutOrigin.RECENT else ShortcutOrigin.FAVORITES))
                    assertSame(exact, nav.structure.file(nav.current.value)?.entry)
                    nav.back { fail("Unexpected exit") }
                    assertEquals(id, nav.current.value)
                }
            }
        }
    }
}
