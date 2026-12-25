package org.quiettv.launcher.home

import org.junit.Assert.*
import org.junit.Test
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.Volume
import org.quiettv.launcher.data.VolumeStatus
import org.quiettv.launcher.prefs.FAVORITES_SECTION
import org.quiettv.launcher.prefs.SectionSettings
import org.quiettv.launcher.prefs.SectionView

class SectionSettingsTest {
    private val usb = "usb:aa-11"
    private val other = "usb:bb-22"
    private val smb = "smb:17e2"
    private val favorites = FAVORITES_SECTION

    @Test fun oldGridPreferencesStayInEffectUntilOverriddenIndividually() {
        val sections = SectionSettings()
        assertEquals(SectionView.TILES, sections.view(favorites, false))
        assertEquals(SectionView.LIST, sections.view(smb, false))
        assertEquals(SectionView.TILES, sections.view(usb, true))
        val next = sections.withView(smb, SectionView.STRIP)
            .withView(favorites, SectionView.LIST)
        assertEquals(SectionView.LIST, next.view(favorites, true))
        assertEquals(SectionView.STRIP, next.view(smb, false))
        assertEquals(SectionView.TILES, next.view(usb, true))
        assertEquals(next.views, SectionSettings.decodeViews(next.encodeViews() + setOf("bad", "UNKNOWN:id", "LIST:")))
        assertEquals(SectionView.LIST, next.without(smb).view(smb, false))
    }

    @Test fun disconnectedVolumesKeepTheirSlotsWhileTheVisibleOnesExchangePositions() {
        val settings = SectionSettings(listOf(favorites, usb, smb))
        val visible = settings.ordered(listOf(smb))
        assertEquals(listOf(favorites, smb), visible)
        val moved = settings.move(visible, smb, -1)
        assertEquals(listOf(smb, usb, favorites, other), moved.ordered(listOf(other, smb, usb)))
        assertSame(moved, moved.move(visible, favorites, -1))
        assertSame(moved, moved.move(visible, usb, 1))
        assertEquals(listOf(usb, favorites, other), moved.without(smb).ordered(listOf(usb, other)))
    }

    private fun movies(prefix: String, n: Int) = List(n) { Entry("$prefix:$it", "$prefix $it", Kind.VIDEO) }
    private fun volume(id: String, entries: List<Entry>) = Volume(id, "Same name", VolumeStatus.READY, entries)
    private fun key(disk: String, index: Int) = Item.keyOf(disk, "$disk:$index")
    private fun navigator(
        drives: List<Volume>, prefs: SectionSettings, cursor: HomeCursor = HomeCursor(),
        columns: Int = 3, changed: (Entry, Boolean) -> Unit = { _, _ -> },
    ) = CatalogNavigator(cursor, RowGeometry(1f, 1f, 1, false), changed) { paths, full ->
        Sections(emptyList(), null, drives, paths, columns, Access.FULL, prefs, grid = false, fullSection = full)
    }.apply { refresh() }

    @Test fun mixedStylesFollowUserOrderAndHeadingsStayInert() {
        val prefs = SectionSettings(listOf(smb, favorites, other, usb), mapOf(
            smb to SectionView.STRIP, other to SectionView.TILES, usb to SectionView.LIST,
            favorites to SectionView.LIST,
        ))
        val nav = navigator(listOf(usb, other, smb).map { volume(it, movies(it, 7)) }, prefs)
        assertEquals(key(smb, 0), nav.current.value)
        val sections = nav.structure
        val rows = sections.rows.filterIsInstance<SectionRow.Files>()
        assertEquals(listOf(7, 3, 3, 1, 1, 1, 1, 1, 1, 1, 1), rows.map { it.items.size })
        assertEquals(SectionView.LIST, (sections.row(PIN) as SectionRow.Favorites).view)
        assertEquals(188, nav.frame.layout.height(sections.nav.locate(key(smb, 1))!!.row))
        assertEquals(188, nav.frame.layout.height(sections.nav.locate(key(other, 6))!!.row))
        assertEquals(74, nav.frame.layout.height(sections.nav.locate(key(usb, 1))!!.row))
        nav.move(1, 0)
        nav.move(0, 1)
        assertEquals(PIN, nav.current.value)
        nav.move(0, 1)
        assertEquals(key(other, 0), nav.current.value)
        nav.move(0, 1)
        nav.move(0, 1)
        nav.move(1, 0)
        assertEquals(key(other, 6), nav.current.value)
        nav.move(0, 1)
        assertEquals(key(usb, 0), nav.current.value)
        nav.back { fail("Unexpected exit") }
        assertEquals(key(smb, 0), nav.current.value)
    }

    @Test fun stripWindowsStayBoundedForHeldKeysAndRememberEachSelection() {
        val prefs = SectionSettings(views = mapOf(smb to SectionView.STRIP, usb to SectionView.STRIP))
        val nav = navigator(listOf(volume(usb, movies(usb, 12_000)), volume(smb, movies(smb, 32))), prefs)
        nav.move(0, 1)
        nav.arrow(1, 0, 0, 0L, 0L)
        repeat(166) { index ->
            nav.arrow(1, 0, index + 1, 500L + index * 100L, 0L)
            nav.frame.fraction = .23f
            assertTrue(nav.frame.files.size <= 2 * 2 * (3 + 2))
            val current = nav.frame.files.single { !it.leaving && it.cell.key == nav.current.value }
            assertTrue(current.x(1f) in 0f..2f)
        }
        val onUsb = nav.current.value
        val offset = nav.frame.offsets[usb]
        assertTrue(requireNotNull(offset) > 1000)
        nav.move(0, 1)
        assertEquals(key(smb, 0), nav.current.value)
        repeat(10) { nav.arrow(1, 0, 0, 18000L + it, 18000L + it) }
        nav.move(0, -1)
        assertEquals(onUsb, nav.current.value)
        assertEquals(offset, nav.frame.offsets[usb])
        nav.move(0, 1)
        assertEquals(key(smb, 10), nav.current.value)
        nav.back { fail() }
        assertEquals(key(smb, 0), nav.current.value)
        assertTrue(nav.frame.offsets.isEmpty())
        nav.back { fail() }
        assertEquals(PIN, nav.current.value)
    }

    @Test fun openingAndClosingInAStripCentersTheDestinationSmoothlyOnBothAxes() {
        for (columns in 2..5) {
            val root = Entry("folder", "Folder", Kind.FOLDER, children = movies("child", 100))
            val disk = volume(usb, movies(usb, 30) + root + movies("other", 50))
            val prefs = SectionSettings(views = mapOf(usb to SectionView.STRIP))
            val nav = navigator(listOf(disk), prefs, columns = columns)
            nav.move(0, 1)
            nav.move(30, 0)
            nav.frame.fraction = 1f
            val key = Item.keyOf(usb, root.id)
            assertEquals(key, nav.current.value)
            val old = nav.frame.files.single { it.cell.key == key }
            val x = old.x(1f)
            val y = old.y(1f)
            nav.expand(nav.structure.file(key)!!)
            val child = Item.keyOf(usb, "child:0")
            assertEquals(child, nav.current.value)
            assertEquals(x, nav.frame.files.single { it.cell.key == child }.x(1f), 0f)
            assertEquals(x - 1, nav.frame.files.single { it.cell.file?.close == true }.x(1f), 0f)
            val moving = nav.frame.files.single { it.cell.key == key }
            assertEquals(x, moving.x(0f), 0f)
            assertEquals(y, moving.y(0f), 0f)
            assertEquals(x - 2, moving.x(1f), 0f)
            nav.frame.fraction = .4f
            nav.back { fail() }
            val restored = nav.frame.files.single { it.cell.key == key }
            assertEquals(moving.x(.4f), restored.x(0f), .001f)
            assertEquals(x, restored.x(1f), 0f)
            assertEquals(key, nav.current.value)
        }
    }

    @Test fun pendingNetworkItemsSurviveFilteringAndReturnFocusOnlyWhenStillSelected() {
        val root = Entry("smb:folder", "Folder", Kind.FOLDER, status = VolumeStatus.SCANNING)
        val originals = listOf(VolumeStatus.SCANNING, VolumeStatus.ERROR, VolumeStatus.EMPTY)
        for (status in originals) {
            val share = volume(smb, listOf(root.copy(status = status)))
            val empty = volume("smb:empty", emptyList()).copy(status = VolumeStatus.EMPTY)
            val visible = Catalog.visible(listOf(share, empty), emptySet(), setOf(Kind.VIDEO))
            assertEquals(listOf(share, empty), visible)
            val sections = Sections(emptyList(), null, visible, mapOf(smb to listOf(root.id)), 3, Access.NONE)
            assertFalse(ACCESS in sections.nav)
            assertEquals(status, sections.file(Item.statusKey(smb, root.id))?.status)
        }
        val prefs = SectionSettings(views = mapOf(smb to SectionView.STRIP))
        val cursor = HomeCursor()
        val events = mutableListOf<Boolean>()
        val pending = navigator(listOf(volume(smb, listOf(root))), prefs, cursor) { _, open -> events.add(open) }
        pending.move(0, 1)
        pending.expand(pending.structure.file(pending.current.value)!!)
        assertEquals(Item.statusKey(smb, root.id), pending.current.value)
        val ready = root.copy(status = VolumeStatus.READY, children = movies("child", 30))
        val loaded = navigator(listOf(volume(smb, listOf(ready))), prefs, cursor) { _, open -> events.add(open) }
        assertEquals(Item.keyOf(smb, "child:0"), loaded.current.value)
        loaded.back { fail() }
        assertEquals(Item.keyOf(smb, root.id), loaded.current.value)
        assertEquals(listOf(true, false), events)
        val again = navigator(listOf(volume(smb, listOf(root))), prefs, cursor)
        again.expand(again.structure.file(again.current.value)!!)
        again.move(0, -1)
        val elsewhere = navigator(listOf(volume(smb, listOf(ready))), prefs, cursor)
        assertEquals(PIN, elsewhere.current.value)
    }

    @Test fun closingAnEmptyShareFolderOffersARealSiblingAndPreservesCurrentWindow() {
        for (view in SectionView.entries) {
            val prefs = SectionSettings(views = mapOf(smb to view))
            val empty = Entry("$smb/empty", "Empty", Kind.FOLDER, status = VolumeStatus.EMPTY)
            val before = movies("before", 70)
            val next = movies("after", 2)
            val cursor = HomeCursor()
            val active = Item.keyOf(smb, empty.id)
            val nav = navigator(listOf(volume(smb, before + empty + next)), prefs, cursor)
            nav.choose(active)
            nav.refresh()
            nav.expand(nav.structure.file(active)!!)
            assertEquals(VolumeStatus.EMPTY, nav.structure.file(nav.current.value)?.status)
            nav.back { fail() }
            assertEquals(active, nav.current.value)
            val after = navigator(listOf(volume(smb, before + next)), prefs, cursor)
            assertEquals(Item.keyOf(smb, next.first().id), after.current.value)
            assertNotNull(after.frame.shownY(after.current.value))
        }
    }

    @Test fun switchingToAnotherFolderAndHomeBothCancelThePreviousNetworkLoad() {
        val folders = listOf("a", "b").map { Entry("$smb/$it", it, Kind.FOLDER, status = VolumeStatus.SCANNING) }
        val events = mutableListOf<Pair<String, Boolean>>()
        val nav = navigator(listOf(volume(smb, folders)), SectionSettings()) { entry, open ->
            events.add(entry.title to open)
        }
        for (folder in folders) nav.expand(nav.structure.file(Item.keyOf(smb, folder.id))!!)
        nav.top()
        assertEquals(listOf("a" to true, "a" to false, "b" to true, "b" to false), events)
    }

    @Test fun anOrderedFirstVolumeCanAppearAfterColdStartAndStillAcceptArrowKeys() {
        val prefs = SectionSettings(listOf(usb, favorites), mapOf(usb to SectionView.STRIP))
        val cursor = HomeCursor()
        assertEquals(PIN, navigator(emptyList(), prefs, cursor).current.value)
        val nav = navigator(listOf(volume(usb, movies(usb, 4))), prefs, cursor)
        assertEquals(key(usb, 0), nav.current.value)
        nav.move(1, 0)
        assertEquals(key(usb, 1), nav.current.value)
        nav.move(0, 1)
        assertEquals(PIN, nav.current.value)
    }

    @Test fun anOnlineNetworkFolderDoesNotHideTheOnlyEmptyLocalDrive() {
        val drive = volume(usb, emptyList()).copy(status = VolumeStatus.EMPTY)
        val share = volume(smb, movies("shared", 2))
        val media = setOf(Kind.VIDEO)
        assertEquals(listOf(drive, share), Catalog.visible(listOf(drive, share), emptySet(), media))
        assertEquals(listOf(share), Catalog.visible(listOf(drive, share), setOf(usb), media))
    }

    @Test fun refreshingTheRootDropsAnInterruptedNetworkPathWithoutReopeningIt() {
        val folder = Entry("$smb/f", "F", Kind.FOLDER, status = VolumeStatus.SCANNING)
        val prefs = SectionSettings()
        val cursor = HomeCursor()
        val share = volume(smb, listOf(folder))
        val first = navigator(listOf(share), prefs, cursor)
        first.move(0, 1)
        first.expand(first.structure.file(first.current.value)!!)
        assertEquals(Item.statusKey(smb, folder.id), first.current.value)
        val reloading = navigator(listOf(Volume(smb, "Share", VolumeStatus.SCANNING)), prefs, cursor)
        assertEquals("status:$smb", reloading.current.value)
        val restored = navigator(listOf(share), prefs, cursor)
        assertEquals(Item.keyOf(smb, folder.id), restored.current.value)
        assertFalse(restored.structure.file(restored.current.value)!!.expanded)
        assertTrue(cursor.paths.isEmpty())
    }
}
