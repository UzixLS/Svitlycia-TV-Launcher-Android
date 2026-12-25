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

class ChannelSectionsTest {
    private val first = "channel:org.example.tv:provider:news"
    private val other = "channel:org.example.tv:row:4"
    private val usb = Volume("usb:media", "Archive", VolumeStatus.READY, listOf(Entry("film", "Film", Kind.VIDEO)))
    private fun feed(id: String, count: Int) = AppChannel(id, "App · Channel", List(count) {
        ChannelCard("$id:card:$it", "Program $it")
    })

    private fun navigator(
        channels: List<AppChannel>, prefs: SectionSettings = SectionSettings(),
        cursor: HomeCursor = HomeCursor(), volumes: List<Volume> = emptyList(),
    ) = CatalogNavigator(cursor, RowGeometry(1f, 1f, 1, false)) { paths, full ->
        Sections(emptyList(), null, volumes, paths, 3, Access.NONE, prefs, grid = false,
            channels = channels, fullSection = full)
    }.apply { refresh() }

    @Test fun inactiveOrEmptyChannelsHaveNoFocusableRowButRemainOrderable() {
        val prefs = SectionSettings(listOf(other, first, FAVORITES_SECTION, usb.id))
        assertEquals(SectionView.STRIP, prefs.view(first, true))
        assertEquals(SectionView.STRIP, prefs.view(first, false))
        assertEquals(listOf(other, first, FAVORITES_SECTION), prefs.ordered(listOf(first, other)))
        val sections = navigator(listOf(feed(first, 4), feed(other, 0)), prefs).structure
        val title = sections.rows.filterIsInstance<SectionRow.ChannelHeading>().single()
        assertEquals("App · Channel", title.title)
        assertEquals(first, title.id)
        assertTrue(title.keys.isEmpty())
        assertNull(sections.programKey(other, 0))
        assertFalse(ACCESS in sections.nav)
        assertEquals(sections.programKey(first, 0), sections.start)
        assertEquals(PIN, sections.nav.move(sections.start, 0, 1))
        assertNull(sections.file(sections.start))
        val sources = listOf(feed(first, 4), feed(other, 4))
        val mixed = navigator(sources, prefs, volumes = listOf(usb)).structure
        assertEquals(listOf(other, first, usb.id), mixed.rows.filterIsInstance<SectionRow.Heading>().map { it.id })
        assertEquals(usb.id, mixed.file(Item.keyOf(usb.id, "film"))!!.volume)
    }

    @Test fun programKeysSurviveIdenticalTitlesWithoutCollidingWithFilesOrNeighboringChannels() {
        val duplicate = ChannelCard("same", "Film")
        val channels = listOf(first, other).map { AppChannel(it, "Same", listOf(duplicate, duplicate)) }
        val sections = navigator(channels).structure
        val a = sections.programKey(first, 0)!!
        val b = sections.programKey(other, 0)!!
        assertNotEquals(a, b)
        assertEquals(1, sections.row(a)!!.keys.size)
        assertSame(duplicate, sections.program(a)!!.card)
        assertEquals(other, sections.program(b)!!.channel)
        assertNull(sections.program(PIN))
        assertNull(sections.file(a))
        assertNull(sections.program(a)!!.source)
    }

    @Test fun arrowTransitionsPreserveChannelSelectionInAllViews() {
        for (view in SectionView.entries) {
            val prefs = SectionSettings(views = mapOf(first to view))
            val nav = navigator(listOf(feed(first, 8), feed(other, 8)), prefs)
            val rows = nav.structure.rows.filterIsInstance<SectionRow.Cards>().filter { it.id == first }
            assertEquals(when (view) {
                SectionView.LIST -> 8
                SectionView.TILES -> 3
                SectionView.STRIP, SectionView.COMPACT -> 1
            }, rows.size)
            nav.move(0, 1)
            assertEquals(nav.structure.programKey(first, 0), nav.current.value)
            val last = nav.structure.programKey(first, 7)!!
            nav.choose(last)
            nav.refresh()
            nav.move(0, 1)
            assertEquals(nav.structure.programKey(other, 0), nav.current.value)
            nav.move(2, 0)
            nav.move(0, -1)
            assertEquals(last, nav.current.value)
            nav.move(0, 1)
            assertEquals(nav.structure.programKey(other, 2), nav.current.value)
            nav.back { fail() }
            assertEquals(nav.structure.programKey(other, 0), nav.current.value)
            nav.back { fail() }
            assertEquals(PIN, nav.current.value)
        }
    }

    @Test fun reorderingAndRemovingProgramsWhileAwayResolvesCurrentByIdentityThenIndex() {
        val cursor = HomeCursor()
        val data = feed(first, 40)
        val nav = navigator(listOf(data), cursor = cursor)
        nav.move(0, 1)
        nav.move(17, 0)
        val active = nav.current.value
        val newList = data.copy(cards = data.cards.reversed())
        val reordered = navigator(listOf(newList), cursor = cursor)
        assertEquals(active, reordered.current.value)
        assertSame(data.cards[17], reordered.structure.program(active)!!.card)
        val focused = reordered.frame.files.single { it.cell.key == active && !it.leaving }
        assertTrue(focused.x(1f) in 0f..2f)
        val reduced = navigator(listOf(feed(first, 2)), cursor = cursor)
        assertEquals(reduced.structure.programKey(first, 1), reduced.current.value)
        assertNull(reduced.structure.program(active))
        val revoked = navigator(emptyList(), cursor = cursor)
        assertEquals(PIN, revoked.current.value)
        assertTrue(cursor.channelSelection.isEmpty())
        assertTrue(cursor.stripSelection.isEmpty())
        assertTrue(cursor.offsets.isEmpty())
    }

    @Test fun replacingTheFirstProgramDoesNotResetFocusOnTheOrderedFirstChannel() {
        val cursor = HomeCursor()
        val prefs = SectionSettings(order = listOf(first, FAVORITES_SECTION))
        val data = feed(first, 10)
        val active = navigator(listOf(data), prefs, cursor).current.value
        val changed = navigator(listOf(data.copy(cards = data.cards.reversed())), prefs, cursor)
        assertEquals(active, changed.current.value)
        assertEquals(9, changed.structure.nav.locate(active)!!.col)
        assertTrue(changed.frame.files.single { it.cell.key == active }.x(1f) in 0f..2f)
    }

    @Test fun aLongStripBuildsOnlyTheVisibleCellsAndNeverInvokesTheLocalQueue() {
        val nav = navigator(listOf(feed(first, 1200)))
        nav.move(0, 1)
        nav.arrow(1, 0, 0, 0L, 0L)
        repeat(99) {
            nav.arrow(1, 0, it + 1, 500L + it * 105L, 0L)
            nav.frame.fraction = .20f
            assertTrue(nav.frame.files.size <= 10)
            assertNotNull(nav.structure.program(nav.current.value))
            assertNull(nav.structure.file(nav.current.value))
            assertTrue(nav.frame.files.all { it.cell.tile is Program && it.cell.file == null })
        }
        assertEquals(nav.structure.programKey(first, 630), nav.current.value)
    }
}
