package org.quiettv.launcher.home

import org.junit.Assert.*
import org.junit.Test
import org.quiettv.launcher.channels.AppChannel
import org.quiettv.launcher.channels.ChannelCard
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.Volume
import org.quiettv.launcher.data.VolumeStatus
import org.quiettv.launcher.prefs.FAVORITES_SECTION
import org.quiettv.launcher.prefs.SectionSettings
import org.quiettv.launcher.prefs.SectionView

class CompactLayoutTest {
    private val usb = "usb:demo"
    private val share = "smb:demo"
    private val feed = "channel:demo:catalog"
    private val media = List(48) { Entry("m$it", "Film $it", Kind.VIDEO) }
    private val channel = AppChannel(feed, "Channel", List(100) { ChannelCard("c$it", "Program $it") })
    private fun volume(id: String, items: List<Entry>) = Volume(id, "Library", VolumeStatus.READY, items)

    private fun local(
        settings: SectionSettings, entries: List<Entry> = media, cursor: HomeCursor = HomeCursor(),
    ) = CatalogNavigator(cursor, RowGeometry(2f / 3, 1.3f, 1, false)) { paths, full ->
        Sections(emptyList(), null, listOf(volume(usb, entries)), paths, 2, Access.FULL, settings, fullSection = full)
    }.apply { refresh() }

    @Test fun thumbnailsAreOptInAndIndependentOfPresentationOrOrder() {
        val defaults = SectionSettings()
        assertTrue(defaults.thumbnails.isEmpty())
        assertSame(defaults, defaults.toggleThumbnails(FAVORITES_SECTION))
        val enabled = defaults.toggleThumbnails(share).toggleThumbnails(feed)
        val moved = enabled.move(enabled.ordered(listOf(share, usb, feed)), share, 1)
            .withView(share, SectionView.COMPACT)
        assertEquals(setOf(share, feed), moved.thumbnails)
        assertEquals(moved.views, SectionSettings.decodeViews(moved.encodeViews()))
        assertEquals(setOf(feed), moved.without(share).thumbnails)
        assertEquals(setOf(share), moved.toggleThumbnails(feed).thumbnails)
        assertEquals(SectionView.COMPACT, moved.toggleThumbnails(share).view(share, false))
    }

    @Test fun allViewsLimitRequestsToVisibleEnabledMediaAndPrioritizeSelection() {
        val entries = listOf(
            Entry("f", "Folder", Kind.FOLDER, children = media),
            Entry("o", "Other", Kind.OTHER),
            Entry("p", "Photo", Kind.PHOTO),
            Entry("a", "Audio", Kind.AUDIO),
        ) + media.take(1)
        for (view in SectionView.entries) {
            val prefs = SectionSettings(listOf(usb, share), mapOf(usb to view, share to view))
            for (enabled in listOf(false, true)) {
                val settings = if (enabled) prefs.toggleThumbnails(usb) else prefs
                val sections = Sections(emptyList(), null, listOf(volume(usb, entries), volume(share, media)),
                    emptyMap(), 3, Access.FULL, settings)
                val layout = CatalogLayout(sections, RowGeometry(1f, 1f, 1, true))
                val offsets = if (view == SectionView.STRIP) {
                    // The initial three-slot row contains a folder, a document and the photo.
                    val initial = CatalogFrame(layout, 0, 5000).visibleThumbnails(Item.keyOf(usb, "p"))
                    val expected = if (enabled) listOf(Item.keyOf(usb, "p")) else emptyList()
                    assertEquals(expected, initial.first.map { it.key })
                    mapOf(usb to 2)
                } else emptyMap()
                val frame = CatalogFrame(layout, 0, 5000, offsets = offsets)
                val active = Item.keyOf(usb, "a")
                val (tiles, posters) = frame.visibleThumbnails(active)
                assertTrue(posters.isEmpty())
                if (enabled) {
                    assertEquals(active, tiles.first().key)
                    assertEquals(setOf("p", "a", "m0"), tiles.map { (it as Item).entry.id }.toSet())
                    assertTrue(tiles.all { (it as Item).volume == usb })
                } else assertTrue(tiles.isEmpty())
            }
        }
    }

    @Test fun verticalOverscanAndIncomingOrOutgoingTilesNeverLoadOffscreen() {
        val settings = SectionSettings(listOf(usb), mapOf(usb to SectionView.LIST), setOf(usb))
        val sections = Sections(emptyList(), null, listOf(volume(usb, media)), emptyMap(), 3, Access.FULL, settings)
        val layout = CatalogLayout(sections, RowGeometry(1f, 1f, 1, false))
        val first = sections.nav.locate(Item.keyOf(usb, "m0"))!!.row
        val height = layout.height(first)
        val before = CatalogFrame(layout, layout.top(first), height)
        val after = CatalogFrame(layout, layout.top(first + 20), height, before)
        fun requested() = after.visibleThumbnails(PIN).first.map { (it as Item).entry.id }
        after.fraction = 0f
        assertTrue(requested().isEmpty())
        after.fraction = 1f
        assertEquals(listOf("m20"), requested())
        assertTrue(after.files.size > requested().size)
    }

    @Test fun compactProgramsShowSixPostersAt720pAndOnlyTheFocusedWindowSurvivesAHeldKey() {
        val settings = SectionSettings(listOf(feed), mapOf(feed to SectionView.COMPACT), setOf(feed))
        for (light in listOf(false, true)) for (scale in listOf(1f, 1.15f, 1.3f)) {
            val nav = CatalogNavigator(HomeCursor(), RowGeometry(2f / 3, scale, 1, light)) { paths, full ->
                Sections(emptyList(), null, emptyList(), paths, if (light) 5 else 2, Access.FULL,
                    settings, channels = listOf(channel), fullSection = full)
            }
            nav.refresh()
            nav.resize(620)
            nav.arrow(1, 0, 0, 0L, 0L)
            repeat(33) { nav.arrow(1, 0, it + 1, 500L + it * 50L, 0L) }
            nav.frame.fraction = 1f
            assertEquals(nav.structure.programKey(feed, 36), nav.current.value)
            val (tiles, posters) = nav.frame.visibleThumbnails(nav.current.value)
            assertEquals(6, tiles.size)
            assertEquals(nav.current.value, tiles.first().key)
            assertEquals(tiles.map { it.key }.toSet(), posters)
            assertEquals((34..39).map { "c$it" }.toSet(), tiles.map { (it as Program).card.key }.toSet())
            nav.move(0, 1)
            nav.move(0, -1)
            assertEquals(nav.structure.programKey(feed, 36), nav.current.value)
        }
    }

    @Test fun compactFolderExpansionCentersChildAndNeverRequestsCloseOrFolder() {
        val settings = SectionSettings(listOf(usb), mapOf(usb to SectionView.COMPACT), setOf(usb))
        val folder = Entry("f", "Folder", Kind.FOLDER, children = media)
        val cursor = HomeCursor()
        val entries = media.take(15).map { it.copy(id = "prior:" + it.id) } + folder
        val nav = local(settings, entries, cursor)
        nav.move(15, 0)
        nav.frame.fraction = 1f
        val key = Item.keyOf(usb, folder.id)
        assertEquals(key, nav.current.value)
        val before = nav.frame.files.single { !it.leaving && it.cell.key == key }
        nav.expand(nav.structure.file(key)!!)
        val after = nav.frame.files.single { !it.leaving && it.cell.key == key }
        assertEquals(before.x(1f), after.x(0f), 0f)
        assertEquals(before.y(1f), after.y(0f), 0f)
        assertEquals(0f, after.x(1f), 0f)
        assertEquals(2f, nav.frame.files.single { it.cell.key == nav.current.value }.x(1f), 0f)
        nav.frame.fraction = 1f
        val cards = nav.frame.visibleThumbnails(nav.current.value).first
        assertEquals(Item.keyOf(usb, "m0"), cards.first().key)
        assertEquals(4, cards.size)
        assertTrue(cards.none { (it as Item).isFolder })
        val restored = local(settings, entries, cursor)
        assertEquals(nav.current.value, restored.current.value)
        restored.back { fail("Unexpected exit") }
        assertEquals(key, restored.current.value)
    }
}
