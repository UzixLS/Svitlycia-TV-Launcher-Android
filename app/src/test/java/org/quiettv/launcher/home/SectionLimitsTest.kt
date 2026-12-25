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
import org.quiettv.launcher.prefs.MAX_SECTION_LIMIT
import org.quiettv.launcher.prefs.SectionSettings
import org.quiettv.launcher.prefs.SectionView

class SectionLimitsTest {
    private val usb = "usb:test"
    private val share = "smb:test"
    private val playlist = "iptv:test"
    private val channel = "channel:example.tv:row:4"
    private val sources = listOf(usb, share, playlist, channel)
    private fun files(count: Int) = List(count) { Entry("file/$it", "Film $it", Kind.VIDEO) }
    private fun key(id: String, index: Int) = Item.keyOf(id, "file/$index")
    private fun catalog(
        id: String, view: SectionView, limit: Int, entries: List<Entry> = files(40),
        cursor: HomeCursor = HomeCursor(), change: (Entry, Boolean) -> Unit = { _, _ -> },
    ): CatalogNavigator {
        val prefs = SectionSettings(listOf(id), mapOf(id to view), setOf(id)).withLimit(id, limit)
        val volumes = if (id == channel) emptyList() else listOf(Volume(id, "Media", VolumeStatus.READY, entries))
        val channels = if (id != channel) emptyList() else listOf(
            AppChannel(id, "Feed", entries.map { ChannelCard(it.id, it.title) }),
        )
        return CatalogNavigator(cursor, RowGeometry(1f, 1f, 3, false), change) { paths, full ->
            Sections(emptyList(), null, volumes, paths, 3, Access.FULL, prefs,
                channels = channels, fullSection = full)
        }.apply { refresh() }
    }

    private fun Sections.keys(id: String) = rows.filter { it.sectionId == id }.flatMap { it.keys }

    @Test fun previousSettingsAreUnlimitedAndRoundTripIndependentlyOfViews() {
        val initial = SectionSettings()
        assertTrue(initial.limits.isEmpty())
        var p = initial
        for ((i, id) in (sources + FAVORITES_SECTION).withIndex()) p = p.withLimit(id, i + 1)
        p = p.withLimit(channel, MAX_SECTION_LIMIT).withView(channel, SectionView.COMPACT)
        val malformed = setOf("0:other", "junk", "9:", "-1:a", "10000:b", "x:y:z")
        assertEquals(p.limits, SectionSettings.decodeLimits(p.encodeLimits() + malformed))
        assertEquals(p.limits - share, p.without(share).limits)
        assertSame(p, p.withLimit(usb, MAX_SECTION_LIMIT + 1))
        assertEquals(p.views, p.withLimit(channel, 0).views)
        assertFalse(channel in p.withLimit(channel, 0).limits)
        assertEquals(p.limits, p.move(p.ordered(sources), share, -1).limits)
    }

    @Test fun favoriteRowsIncludeOneActionEvenWhenItNeedsItsOwnRow() {
        for (view in SectionView.entries) for (limit in 1..8) {
            val model = SectionWindow(FAVORITES_SECTION, 12, limit)
            val actual = mutableListOf<String>()
            var rows = 0
            model.rows(model.favoriteWidth(view)) { from, end, more, last ->
                rows++
                for (i in from until end) actual.add("app:$i")
                if (more != null) {
                    assertTrue(last)
                    actual.add(more)
                    if (from == end) {
                        val row = SectionRow.Favorites(emptyList(), false, view, more)
                        assertEquals(listOf(more), row.keys)
                        assertFalse(PIN in row.keys)
                    }
                }
            }
            assertEquals(List(limit) { "app:$it" } + moreKey(FAVORITES_SECTION), actual)
            val width = model.favoriteWidth(view)
            assertEquals((limit + width) / width, rows)
        }
    }

    @Test fun fullAndShortSectionsNeverFadeOrShowAnAction() {
        for (id in sources) for (view in SectionView.entries) for (limit in listOf(0, 3, 5)) {
            val s = catalog(id, view, limit, files(3)).structure
            assertEquals(3, s.keys(id).size)
            assertFalse(moreKey(id) in s.nav)
            for (key in s.keys(id)) assertEquals(1f, s.opacity(key, PIN), 0f)
        }
    }

    @Test fun limitingOnlyChangesPresentationAndNeverQueuesOrLoadsTheAction() {
        for (id in sources) for (view in SectionView.entries) for (limit in listOf(1, 3, 5, 6, 8)) {
            val nav = catalog(id, view, limit)
            val s = nav.structure
            val keys = s.keys(id)
            val action = moreKey(id)
            assertEquals(limit + 1, keys.size)
            assertEquals(action, keys.last())
            assertNull(s.file(action))
            assertNull(s.program(action))
            assertEquals(1f, s.opacity(action, PIN), 0f)
            val tail = keys.take(limit).takeLast(3)
            assertTrue(tail.zipWithNext().all { (a, b) -> s.opacity(a, PIN) > s.opacity(b, PIN) })
            assertTrue(s.opacity(tail.last(), PIN) < 1f)
            for (key in tail) assertEquals(1f, s.opacity(key, key), 0f)
            if (id != channel) assertEquals(40, s.file(keys.first())!!.siblings.size)
            nav.choose(action)
            nav.frame.fraction = 1f
            assertTrue(nav.frame.chrome.any { !it.leaving && it.cell.key == action })
            assertFalse(nav.frame.visibleThumbnails(action).first.any { it.key == action })
            val old = s.nav.locate(action)
            assertTrue(nav.expandSection(action))
            assertEquals(old, nav.structure.nav.locate(nav.current.value))
            assertEquals(40, nav.structure.keys(id).size)
            assertEquals(nav.structure.keys(id)[limit], nav.current.value)
            assertFalse(action in nav.structure.nav)
            nav.back { fail("Unexpected exit") }
            assertEquals(action, nav.current.value)
            assertEquals(keys, nav.structure.keys(id))
            nav.back { fail("Unexpected exit") }
            assertEquals(keys.first(), nav.current.value)
        }
    }

    @Test fun focusSurvivesAPlayerRoundTripAndLeavingFoldsTheOldSection() {
        for (id in sources) for (view in SectionView.entries) {
            val cursor = HomeCursor()
            val nav = catalog(id, view, 3, cursor = cursor)
            assertTrue(nav.expandSection(moreKey(id)))
            val last = nav.structure.keys(id).last()
            nav.choose(last)
            val resumed = catalog(id, view, 3, cursor = cursor)
            assertEquals(last, resumed.current.value)
            resumed.move(0, 1)
            assertEquals(PIN, resumed.current.value)
            assertNull(cursor.fullSection)
            assertEquals(4, resumed.structure.keys(id).size)
            assertTrue(moreKey(id) in resumed.structure.nav)
            assertFalse(last in resumed.structure.nav)
            resumed.move(0, -1)
            assertEquals(id, resumed.structure.row(resumed.current.value)?.sectionId)
            assertNotEquals(last, resumed.current.value)
        }
    }

    @Test fun visibleFolderKeepsCloseChildrenAndTheirPlayerQueueReachableAtLimitOne() {
        val entries = listOf(
            Entry("a", "Root", Kind.FOLDER, children = listOf(
                Entry("a/b", "Child", Kind.FOLDER, children = files(20)),
            )),
            Entry("c", "Sibling", Kind.FOLDER, children = listOf(Entry("other", "Other", Kind.VIDEO))),
        )
        for (view in SectionView.entries) {
            val nav = catalog(usb, view, 1, entries)
            val parent = nav.current.value
            nav.expand(nav.structure.file(parent)!!)
            val child = Item.keyOf(usb, "a/b")
            assertEquals(child, nav.current.value)
            nav.expand(nav.structure.file(child)!!)
            assertEquals(key(usb, 0), nav.current.value)
            assertTrue("close:$usb:a/b" in nav.structure.nav)
            nav.choose(key(usb, 18))
            assertEquals(key(usb, 18), nav.current.value)
            nav.back { fail() }
            assertEquals(child, nav.current.value)
            nav.back { fail() }
            assertEquals(parent, nav.current.value)
            assertEquals(listOf(parent, moreKey(usb)), nav.structure.keys(usb))
            nav.expand(nav.structure.file(parent)!!)
            val sibling = Item.keyOf(usb, "c")
            nav.choose(sibling)
            nav.expand(nav.structure.file(sibling)!!)
            nav.back { fail() }
            assertEquals(sibling, nav.current.value)
        }
    }

    @Test fun leavingAnAutomaticallyOpenedShareClosesItsPendingDirectory() {
        val pending = Entry("smb:pending", "Pending", Kind.FOLDER, status = VolumeStatus.SCANNING)
        val events = mutableListOf<Boolean>()
        val nav = catalog(share, SectionView.STRIP, 1, listOf(pending) + files(12)) { _, open -> events.add(open) }
        nav.expand(nav.structure.file(nav.current.value)!!)
        assertEquals(VolumeStatus.SCANNING, nav.structure.file(nav.current.value)?.status)
        nav.move(0, 1)
        assertEquals(listOf(true, false), events)
        assertEquals(listOf(Item.keyOf(share, pending.id), moreKey(share)), nav.structure.keys(share))
    }

    @Test fun channelChangesBeyondTheLimitRevealOnlyTheSelectedPlaylist() {
        for (view in SectionView.entries) {
            val nav = catalog(playlist, view, 2)
            val item = nav.structure.file(nav.current.value)!!
            assertEquals(40, item.queue().items.size)
            nav.selectLiveChannel(playlist, "missing")
            assertTrue(moreKey(playlist) in nav.structure.nav)
            nav.selectLiveChannel(playlist, "file/39")
            assertEquals(key(playlist, 39), nav.current.value)
            nav.move(0, 1)
            assertEquals(PIN, nav.current.value)
            assertTrue(moreKey(playlist) in nav.structure.nav)
        }
    }
}
