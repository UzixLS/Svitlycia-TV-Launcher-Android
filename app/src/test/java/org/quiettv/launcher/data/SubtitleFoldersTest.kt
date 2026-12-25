package org.quiettv.launcher.data

import org.junit.Assert.*
import org.junit.Test

class SubtitleFoldersTest {
    private val disk = "usb:ab12-cd34"
    private val root = "AB12-CD34:"

    @Test fun removableUuidAndRelativePathRemainSeparate() {
        assertEquals(SubtitlePath("ab12-cd34", ""), subtitlePath(root))
        assertEquals(SubtitlePath("ab12-cd34", "Кино/Series 8"), subtitlePath(root + "Кино/Series 8"))
        assertEquals("usb:a12345678901234f", subtitlePath("A12345678901234F:Film")?.diskId)
        val uuid = "e8c2734c-9ab8-4ed7-8370-38354d407fe7"
        assertEquals("usb:$uuid", subtitlePath("$uuid:Movie")?.diskId)
        for (invalid in listOf(
            "primary:Film", "home:", "external:Film", "AB12-CD34", "disk:Film",
            root + "/Movies", root + "../Movies", root + "a/../b", root + "a/./b",
            root + "a//b", root + "x\\y", root + "a\u0000b",
        )) assertNull(invalid, subtitlePath(invalid))
    }

    @Test fun foldersOnOtherDrivesAndDuplicateFilesAreIgnored() {
        val walk = SubtitleWalk(disk, listOf("FF00-AA00:Movies", root + "Movies", root + "Movies"))
        val movies = requireNotNull(walk.next())
        assertEquals("Movies", movies.directory)
        assertFalse(walk.accept(movies, "FF00-AA00:Movies/a.srt", "a.srt", false, 12))
        assertTrue(walk.accept(movies, root + "Movies/a.srt", "a.srt", false, 12))
        assertFalse(walk.accept(movies, root + "Movies/a.srt", "a.srt", false, 12))
        assertNull(walk.next())
    }

    @Test fun cyclesCrossDirectoryIdsAndDeeperChildrenCannotEnterTheQueue() {
        val walk = SubtitleWalk(disk, listOf(root))
        val top = requireNotNull(walk.next())
        walk.accept(top, root + "Subs", "Subs", true, 0)
        val subs = requireNotNull(walk.next())
        walk.accept(subs, root, "..", true, 0)
        walk.accept(subs, root + "Subs", "loop", true, 0)
        walk.accept(subs, root + "Other/ru", "ru", true, 0)
        walk.accept(subs, root + "Subs/ru", "ru", true, 0)
        val ru = requireNotNull(walk.next())
        assertEquals(2, ru.depth)
        assertEquals("Subs/ru", ru.directory)
        assertTrue(walk.accept(ru, root + "Subs/ru/Film.VTT", "Film.VTT", false, 10))
        walk.accept(ru, root + "Subs/ru/more", "more", true, 0)
        assertNull(walk.next())
    }

    @Test fun explicitSubfolderGetsItsOwnScopeEvenWhenItsParentIsAlsoGranted() {
        val child = root + "Movies/Subs"
        val walk = SubtitleWalk(disk, listOf(root + "Movies", child))
        val parent = requireNotNull(walk.next())
        walk.accept(parent, child, "Subs", true, 0)
        val subs = requireNotNull(walk.next())
        assertEquals(0, subs.depth)
        assertEquals(child, subs.root)
        walk.accept(subs, "$child/ru", "ru", true, 0)
        val childLevel = requireNotNull(walk.next())
        assertEquals(1, childLevel.depth)
        assertEquals(child, childLevel.root)
        assertNull(walk.next())
    }

    @Test fun onlyBoundedNamedSubtitleFilesFromTheExactDirectoryAreReturned() {
        val walk = SubtitleWalk(disk, listOf(root + "Movies"))
        val movies = requireNotNull(walk.next())
        fun accept(name: String, size: Long, path: String = root + "Movies/" + name) =
            walk.accept(movies, path, name, false, size)

        assertFalse(accept("x.SRT", 0))
        assertFalse(accept("x.SRT", -1))
        assertFalse(accept("x.SRT", 16_777_217))
        assertFalse(accept("x.SRT", 1, root + "Movies/y.SRT"))
        assertFalse(accept("x.SRT", 1, root + "Movies/Subs/x.SRT"))
        assertFalse(accept("../x.SRT", 1))
        assertFalse(accept("x.mp4", 1))
        assertFalse(accept("x.txt", 1))
        assertTrue(accept("x.SRT", 16_777_216))
        assertTrue(accept("x.Ass", 55))
        assertTrue(accept("x.ssa", 11))
        assertTrue(accept("x.vtt", 2))
    }
}
