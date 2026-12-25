package org.quiettv.launcher.network

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.Volume
import org.quiettv.launcher.data.VolumeStatus
import org.quiettv.launcher.favorites.*
import org.quiettv.launcher.prefs.Preferences
import org.quiettv.launcher.smb.SmbLocation

class FavoriteTreeTest {
    private val id = "smb:00000000-0000-4000-8000-0123456789ab"
    private val root = Entry("$id/A", "A", Kind.FOLDER, status = VolumeStatus.SCANNING)
    private val sibling = Entry("$id/AAA", "AAA", Kind.FOLDER, status = VolumeStatus.SCANNING)
    private val nested = Entry("$id/A/В", "В", Kind.FOLDER, status = VolumeStatus.SCANNING)
    private val film = Entry("$id/A/В/clip.mkv", "clip", Kind.VIDEO, size = 100, modified = 17)
    private val token = networkToken(SmbLocation("nas.invalid", "share", "Library"))
    private val volume = Volume(id, "nas.invalid", VolumeStatus.READY, listOf(sibling, root), token)
    private val file = requireNotNull(Favorites.entry(volume, film))
    private val folder = requireNotNull(Favorites.entry(volume, nested))

    private fun list(path: String) = when (path) {
        "" -> listOf(sibling, root)
        "A" -> listOf(nested)
        "A/В" -> listOf(film)
        else -> throw AssertionError("Unexpected branch")
    }

    @Test fun lazyResolutionListsOnlyVerifiedAncestorsAndPublishesSiblings() = runBlocking {
        val pinned = Preferences().toggleFavorite(file).toggleFavorite(folder)
        val before = Favorites.resolve(pinned, emptyList(), listOf(volume), emptyList())
        assertTrue(before.all { it.state == FavoriteState.UNLOADED && it.available })
        assertEquals("SMB", folder.sourceTitle)
        for (link in listOf(file, folder)) {
            val visited = mutableListOf<String>()
            val loaded = favoriteTree(volume, link) { path ->
                visited += path
                list(path)
            }
            assertEquals(listOf("", "A", "A/В"), visited)
            val actual = requireNotNull(Favorites.resolveEntry(loaded, file))
            assertEquals(listOf(root.id, nested.id), actual.parents)
            assertSame(film, actual.entry)
            assertSame(film, actual.siblings.single())
            val group = requireNotNull(Favorites.resolveEntry(loaded, folder))
            assertEquals(listOf(root.id), group.parents)
            assertSame(film, group.entry!!.children.single())
        }
    }

    @Test fun changedProfileNeverEvenInitiatesAListing() {
        for (replacement in listOf(
            SmbLocation("other.invalid", "share", "Library"),
            SmbLocation("nas.invalid", "new", "Library"),
            SmbLocation("nas.invalid", "share", "new"),
            SmbLocation("nas.invalid", "share", "Library", username = "other"),
        )) {
            val changed = volume.copy(sourceToken = networkToken(replacement))
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { favoriteTree(changed, file) { throw AssertionError("Unexpected listing") } }
            }
        }
        val rotated = SmbLocation("nas.invalid", "share", "Library", username = "demo", password = charArrayOf('a'))
        val second = SmbLocation("nas.invalid", "share", "Library", username = "demo", password = charArrayOf('b'))
        assertEquals(networkToken(rotated), networkToken(second))
    }

    @Test fun missingOrReplacedEntryDoesNotStartUnrelatedContent() = runBlocking {
        val firstOnly = favoriteTree(volume, file) { path ->
            assertEquals("", path)
            listOf(sibling)
        }
        assertNull(Favorites.resolveEntry(firstOnly, file))
        val changed = favoriteTree(volume, file) { path ->
            if (path == "A/В") listOf(film.copy(size = 101)) else list(path)
        }
        assertNull(Favorites.resolveEntry(changed, file))
    }

    @Test fun cancellationStopsBeforeFollowingTheNextSegment() {
        val visited = mutableListOf<String>()
        assertThrows(CancellationException::class.java) {
            runBlocking {
                favoriteTree(volume, file) { path ->
                    visited += path
                    if (path == "A") throw CancellationException()
                    list(path)
                }
            }
        }
        assertEquals(listOf("", "A"), visited)
    }
}
