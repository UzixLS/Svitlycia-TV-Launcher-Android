package org.quiettv.launcher.recent

import org.junit.Assert.*
import org.junit.Test
import org.quiettv.launcher.channels.AppChannel
import org.quiettv.launcher.channels.ChannelCard
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.Volume
import org.quiettv.launcher.data.VolumeStatus
import org.quiettv.launcher.favorites.*
import org.quiettv.launcher.iptv.iptvId
import org.quiettv.launcher.prefs.*
import org.quiettv.launcher.smb.SmbLocation

class RecentHistoryTest {
    private val usb = Volume("usb:0123-4567", "USB", VolumeStatus.READY)
    private var stored: String? = null
    private var writes = 0
    private fun newHistory() = RecentHistory({ stored }, { stored = it; writes++ })
    private fun video(number: Int) = requireNotNull(Favorites.entry(
        usb, Entry("private name/$number.mp4", "Episode $number", Kind.VIDEO, size = 8),
    ))

    @Test fun fortyNewestUniqueRecordsSurviveRestartAndRepeatedRecordAtHeadDoesNotWrite() {
        val history = newHistory()
        val entries = (1..48).map(::video)
        entries.forEach(history::record)
        val expected = entries.asReversed().take(40)
        assertEquals(expected, newHistory().links())
        val count = writes
        history.record(expected.first())
        assertEquals(count, writes)
        val promoted = expected.last().copy(title = "Updated")
        history.record(promoted)
        assertEquals(listOf(promoted) + expected.dropLast(1), newHistory().links())
        history.remove(promoted.id)
        assertEquals(expected.dropLast(1), newHistory().links())
        history.clear()
        assertTrue(newHistory().links().isEmpty())
        assertNull(stored)
    }

    @Test fun localPlaybackPathsAndPublisherLaunchDataCannotTravelWithTheList() {
        val history = newHistory()
        val key = "channel:org.example.demo:row:9"
        val card = ChannelCard("$key:card:4", "Demo", "org.example.demo", "sample://stream/35?token=private")
        val item = requireNotNull(Favorites.card(key, card, "Demo"))
        val id = "smb:00000000-0000-4000-8000-0123456789ab"
        val source = Volume(id, "server.invalid", VolumeStatus.READY, sourceToken =
            networkToken(SmbLocation("server.invalid", "share", "private name", username = "demo")))
        val folder = Entry("$id/private name/Episodes", "Episodes", Kind.FOLDER)
        val pinned = requireNotNull(Favorites.entry(source, folder))
        val unsafe = requireNotNull(Favorites.entry(usb, Entry(
            "private name/secret.jpg", "https://server.invalid/photo?token=private", Kind.PHOTO,
        )))
        assertEquals("…", unsafe.title)
        for (link in listOf(video(3), item, pinned, unsafe)) history.record(link)
        val raw = requireNotNull(stored)
        for (privateText in listOf("private", "server.invalid", "token=", "sample://", "https://", "secret.jpg",
                "share", "org.example.demo", "usb:0123-4567")) assertFalse(raw.contains(privateText))
        val restored = newHistory().links()
        val feed = AppChannel(key, "Demo", listOf(card))
        val current = resolveRecent(restored, emptyList(), listOf(feed))
        assertEquals(restored.map { it.id }, current.map { it.id })
        assertSame(card, current[2].card)
        assertTrue(current.filterIndexed { i, _ -> i != 2 }.all { it.state == FavoriteState.OFFLINE })
        assertEquals(pinned.route, restored[1].route)
    }

    @Test fun malformedRecordsAndAppsAreNeverLaunchable() {
        val history = newHistory()
        val clip = video(1)
        history.record(clip.copy(kind = FavoriteKind.APP))
        history.record(clip.copy(kind = FavoriteKind.OTHER))
        history.record(clip.copy(title = "login:pass@server.invalid"))
        history.record(clip.copy(sourceTitle = "C:\\Private"))
        history.record(clip.copy(sourceToken = "http://example.invalid"))
        assertTrue(history.links().isEmpty())
        assertEquals(0, writes)
        history.record(clip)
        val good = requireNotNull(stored)
        for (bad in listOf("", "[] garbage", good.dropLast(1), good.replace("Episode 1", "a/b"),
            good.replace(clip.target, "../fake"), good.replace("VIDEO", "APP"), "x".repeat(200_000))) {
            stored = bad
            assertTrue(history.links().isEmpty())
        }
        history.record(clip)
        assertEquals(listOf(clip), newHistory().links())
    }

    @Test fun namesAreDisambiguatedBySourceAndThenRealParentOrStableNumber() {
        val a = Entry("A/one.jpg", "Same", Kind.PHOTO)
        val b = Entry("B/one.jpg", "Same", Kind.PHOTO)
        val drive = usb.copy(entries = listOf(
            Entry("A", "A", Kind.FOLDER, children = listOf(a)),
            Entry("B", "B", Kind.FOLDER, children = listOf(b)),
        ))
        val second = usb.copy(id = "usb:7777-0000", title = "Pictures", entries = listOf(a))
        val links = listOf(Favorites.entry(drive, a), Favorites.entry(drive, b), Favorites.entry(second, a))
            .map { requireNotNull(it) }
        val visible = resolveRecent(links, listOf(drive, second), emptyList())
        assertEquals(listOf("Same · USB · A", "Same · USB · B", "Same · Pictures"), visible.map { it.title })
        assertSame(a, visible.first().entry)
        fun offline(items: List<FavoriteLink>) = resolveRecent(items, emptyList(), emptyList())
            .associate { it.id to it.title }
        val names = offline(links)
        assertEquals(names, offline(links.reversed()))
        assertEquals(3, names.values.toSet().size)
        assertTrue("Same · USB #1" in names.values)
    }

    @Test fun playlistGroupsChannelsAndMediaRemainBoundToTheirOwnSources() {
        val id = "iptv:00000000-0000-4000-8000-0123456789ab"
        val channel = Entry("$id/" + iptvId("station"), "Talk", Kind.VIDEO)
        val group = Entry("$id/group/" + iptvId("news"), "News", Kind.FOLDER, children = listOf(channel))
        val tv = Volume(id, "TV", VolumeStatus.READY, listOf(group), playlistToken("https://tv.invalid/example"))
        val song = Entry("Music.ogg", "Music", Kind.AUDIO)
        val drive = usb.copy(entries = listOf(song))
        val history = newHistory()
        for ((volume, entry) in listOf(drive to song, tv to group, tv to channel)) {
            history.record(requireNotNull(Favorites.entry(volume, entry)))
        }
        val links = newHistory().links()
        val items = resolveRecent(links, listOf(tv, drive), emptyList())
        assertEquals(listOf(channel, group, song), items.map { it.entry })
        val changed = tv.copy(sourceToken = playlistToken("https://tv.invalid/new"))
        assertTrue(resolveRecent(links, listOf(changed), emptyList()).none { it.available })
    }

    @Test fun activeProfileOnlyChangesAfterConfirmedSwitch() {
        val slots = mutableMapOf<Int, String?>()
        var active = 0
        val history = RecentHistory({ slots[active] }, { slots[active] = it })
        history.record(video(1))
        slots[1] = null
        assertEquals(listOf(video(1)), history.links())
        active = 1
        assertTrue(history.links().isEmpty())
        history.record(video(2))
        assertEquals(listOf(video(2)), history.links())
        assertEquals(SectionView.STRIP, SectionSettings().view(RECENT_SECTION, false))
        val settings = SectionSettings().toggleThumbnails(RECENT_SECTION).withLimit(RECENT_SECTION, 4)
            .move(listOf(FAVORITES_SECTION, RECENT_SECTION), RECENT_SECTION, -1)
        assertTrue(RECENT_SECTION in settings.thumbnails)
        assertEquals(listOf(RECENT_SECTION, FAVORITES_SECTION), settings.ordered(listOf(RECENT_SECTION)))
        assertEquals(listOf(FAVORITES_SECTION), settings.ordered(emptyList()))
        assertFalse(Preferences().showRecent)
        assertTrue(Preferences().rememberRecent)
    }
}
