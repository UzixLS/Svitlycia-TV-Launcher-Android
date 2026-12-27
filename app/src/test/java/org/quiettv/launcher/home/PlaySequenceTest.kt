package org.quiettv.launcher.home

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.quiettv.launcher.data.*
import org.quiettv.launcher.favorites.*
import org.quiettv.launcher.prefs.Preferences

class PlaySequenceTest {
    private val usb = Volume("usb:disk", "Disk", VolumeStatus.READY)
    private val video = Kind.VIDEO
    private val audio = Kind.AUDIO
    private val smb = Volume("smb:test", "Share", VolumeStatus.READY, sourceToken = "server")
    private val prefs = Preferences()
    private fun file(path: String, kind: Kind = video) = Entry(path, path.substringAfterLast('/'), kind)
    private fun folder(path: String, vararg files: Entry) = file(path, Kind.FOLDER).copy(children = files.toList())
    private suspend fun PlaySequence.local(kind: Kind) = start(kind) { _, _ -> error("unexpected SMB read") }

    @Test fun naturalOrderUsesAllFilesInThisFolderFirstThenEachSubtree() = runBlocking {
        val root = CatalogTree().apply {
            add("Series/Disc 10", "same.mp4", video)
            add("Series/Disc 2/Extra", "same.mp4", video)
            add("Series/Disc 2", "same.mp4", video)
            add("Series", "10.mp4", video)
            add("Series", "2.mp4", video)
            add("Series/Disc 2", "song.mp3", audio)
            add("Elsewhere", "same.mp4", video)
        }.entries().single { it.id == "Series" }
        val direct = PlaySequence(usb, prefs, root, root.children, false)
        val both = PlaySequence(usb, prefs, root, root.children, true)
        val here = listOf("Series/2.mp4", "Series/10.mp4")
        assertEquals(listOf(video), direct.choices)
        assertEquals(here, direct.local(video)!!.items.map { it.id })
        assertEquals(listOf(video, audio), both.choices)
        assertEquals(here + listOf("Series/Disc 2/same.mp4", "Series/Disc 2/Extra/same.mp4", "Series/Disc 10/same.mp4"),
            both.local(video)!!.items.map { it.id })
        assertEquals("Series/Disc 2/song.mp3", both.local(audio)!!.items.single().id)
    }

    @Test fun startFromExactFileExcludesEarlierFilesAndOtherTypes() = runBlocking {
        for (kind in listOf(video, audio)) {
            val a = file("start", kind)
            val b = file("end", kind)
            val files = listOf(folder("sub", file("sub/movie")), file("before", kind), a,
                file("photo", Kind.PHOTO), file("other", if (kind == video) audio else video), b)
            val plan = PlaySequence(usb, prefs, a, files, true)
            assertEquals(listOf(kind), plan.choices)
            val playback = plan.local(kind)!!
            assertTrue(playback.playAll)
            assertFalse(playback.fromBeginning)
            assertEquals(listOf(a, b), playback.items)
            assertTrue(PlaySequence(usb, prefs, a.copy(size = 7), files, false).choices.isEmpty())
        }
    }

    @Test fun hiddenItemsFilterWholeBranchesButASelectedFavoriteStillWorks() = runBlocking {
        val a = file("root/A")
        val b = file("root/B")
        val hidden = folder("root/skip", file("root/skip/A"))
        val root = folder("root", hidden, a, b)
        val filtered = prefs.hide(Favorites.entry(usb, hidden)!!).hide(Favorites.entry(usb, a)!!)
        assertEquals(listOf(b), PlaySequence(usb, filtered, root, root.children, true).local(video)!!.items)
        assertEquals(listOf(a, b), PlaySequence(usb, filtered, a, root.children, false, true).local(video)!!.items)
        assertEquals(3, PlaySequence(usb.copy(id = "usb:other"), filtered, root, root.children, true).local(video)!!.items.size)
    }

    @Test fun automaticVideoKeepsItsCompanionsWithoutQueueingThemAsSongs() = runBlocking {
        val dub = file("dub", audio)
        val movie = file("movie").copy(externalAudio = listOf(dub), externalText = listOf(file("caption", Kind.OTHER)))
        val root = folder("root", file("first"), movie, dub)
        val plan = PlaySequence(usb, prefs, root, root.children, true)
        assertEquals(listOf(video), plan.choices)
        assertSame(movie, plan.local(video)!!.items.last())
        assertTrue(PlaySequence(usb, prefs, dub, root.children, false).choices.isEmpty())
        val filtered = prefs.copy(types = setOf(audio))
        assertTrue(PlaySequence(usb, filtered, root, root.children, true).choices.isEmpty())
    }

    @Test fun noChoiceForEmptyOrPhotoOnlyOrCircularFolder() {
        val root = folder("root", file("photo", Kind.PHOTO), folder("root", file("escape")))
        assertTrue(PlaySequence(usb, prefs, root, root.children, true).choices.isEmpty())
        assertTrue(PlaySequence(usb, prefs, root, emptyList(), false).choices.isEmpty())
    }

    @Test fun smbReadsFoldersOnDemandSkipsEmptyAndRejectsCrossTreeAndCycles() = runBlocking {
        val root = folder("smb:test/root")
        val a = folder("smb:test/root/A")
        val b = folder("smb:test/root/B")
        val sub = folder("smb:test/root/A/Extra")
        val sequence = PlaySequence(smb, prefs, root, listOf(a, b, root, folder("smb:test/other")), true)
        val read = mutableListOf<String>()
        assertEquals(listOf(video, audio), sequence.choices)
        val first = sequence.start(video) { _, folder ->
            read.add(folder.id)
            when (folder) {
                a -> listOf(sub, root, file("wrong type", audio))
                sub -> listOf(file("one"))
                b -> listOf(file("two"))
                else -> error("outside root")
            }
        }!!
        assertEquals(listOf(a.id, sub.id), read)
        assertEquals("one", first.items.single().id)
        assertFalse(first.fromBeginning)
        val next = first.nextBatch!!.invoke()!!
        assertTrue(next.fromBeginning)
        assertEquals("two", next.items.single().id)
        assertEquals(listOf(a.id, sub.id, b.id), read)
        assertNull(next.nextBatch)
    }

    @Test fun cancelledNetworkReadCannotOpenAnotherDirectory() = runBlocking {
        val root = folder("smb:test/root")
        val plan = PlaySequence(smb, prefs, root, listOf(folder("smb:test/root/A"), folder("smb:test/root/B")), true)
        val started = CompletableDeferred<Unit>()
        val job = launch {
            plan.start(video) { _, dir ->
                assertEquals("smb:test/root/A", dir.id)
                started.complete(Unit)
                awaitCancellation()
            }
        }
        withTimeout(2000) { started.await() }
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
    }

    @Test fun menuAllowsOnlyFolderMovieOrSongOnRealFileSources() {
        fun menu(kind: FavoriteKind, entry: Entry, id: String = usb.id, siblings: List<Entry> = emptyList()) =
            ItemActions(FavoriteItem("key", "Test", kind, volume = id, entry = entry, siblings = siblings)).canSequence
        assertTrue(menu(FavoriteKind.FOLDER, folder("root").copy(status = VolumeStatus.SCANNING), smb.id))
        assertTrue(menu(FavoriteKind.VIDEO, file("episode")))
        assertTrue(menu(FavoriteKind.AUDIO, file("track", audio)))
        assertFalse(menu(FavoriteKind.PHOTO, file("image", Kind.PHOTO)))
        assertFalse(menu(FavoriteKind.VIDEO, file("episode"), "iptv:test"))
        assertFalse(menu(FavoriteKind.OTHER, file("info", Kind.OTHER)))
        val sidecar = file("dub", audio)
        assertFalse(menu(FavoriteKind.AUDIO, sidecar, siblings = listOf(file("movie").copy(externalAudio = listOf(sidecar)))))
    }
}
