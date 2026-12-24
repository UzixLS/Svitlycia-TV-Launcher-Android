package org.quiettv.launcher.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogTreeTest {
    @Test
    fun acceptsMediaProviderRootSlashWithoutExposingAbsolutePaths() {
        val tree = CatalogTree()
        tree.add("/", "Фильм.mkv", Kind.VIDEO)
        tree.add("/storage/disk/", "foreign.mp4", Kind.VIDEO)
        assertEquals("Фильм.mkv", tree.entries().single().id)
    }

    @Test
    fun keepsFullPathsAndBuildsOnlyFoldersWithContent() {
        val tree = CatalogTree()
        tree.add("Сериалы/Сезон 1/", "Серия 02.mkv", Kind.VIDEO)
        tree.add("Сериалы/Сезон 2", "Серия 02.mkv", Kind.VIDEO)
        tree.add("Пусто/", "Подпапка", Kind.FOLDER)
        val seasons = tree.entries().single().children
        assertEquals(listOf("Сезон 1", "Сезон 2"), seasons.map { it.title })
        assertEquals("Сериалы/Сезон 1/Серия 02.mkv", seasons[0].children.single().id)
        assertEquals("Сериалы/Сезон 2/Серия 02.mkv", seasons[1].children.single().id)
    }

    @Test
    fun ordersByTypeAndNaturalNumberIncludingLongNames() {
        val tree = CatalogTree()
        tree.add("", "Запись.mp3", Kind.AUDIO)
        tree.add("", "README.txt", Kind.OTHER)
        tree.add("", "Вид.jpeg", Kind.PHOTO)
        tree.add("", "Серия 10.mkv", Kind.VIDEO)
        tree.add("", "серия 2.mkv", Kind.VIDEO)
        tree.add("Музыка", "Песня.1.flac", Kind.AUDIO)
        val entries = tree.entries()
        assertEquals(
            listOf("Музыка", "серия 2", "Серия 10", "Вид", "Запись", "README.txt"),
            entries.map { it.title },
        )
        assertEquals("Песня.1", entries.first().children.single().title)
        assertTrue(compareNames("x" + "9".repeat(34), "x1" + "0".repeat(34)) < 0)
    }

    @Test
    fun handlesDuplicateRowsAndMissingMetadata() {
        val tree = CatalogTree()
        tree.add("Папка/", "Фильм.mkv", Kind.VIDEO, size = 777)
        tree.add("Папка", "Фильм.mkv", Kind.VIDEO, size = 888, durationMs = -1, modified = -1)
        val movie = tree.entries().single().children.single()
        assertEquals(888L, movie.size)
        assertEquals(0L, movie.durationMs)
        assertEquals(0L, movie.modified)
    }

    @Test
    fun ignoresInvalidOrEscapingPaths() {
        val tree = CatalogTree()
        tree.add("/Папка", "Фильм.mkv", Kind.VIDEO)
        tree.add("Папка/../Путь", "Фильм.mkv", Kind.VIDEO)
        tree.add("Папка", "name/film.mp4", Kind.VIDEO)
        tree.add("", ".", Kind.OTHER)
        tree.add("", " ", Kind.PHOTO)
        assertTrue(tree.entries().isEmpty())
    }

    @Test
    fun excludesOtherVolumesWhenAndroidSharesOneMediaCollection() {
        val root = "/storage/F0FA-36DE"
        assertNull(legacyDirectory("/storage/emulated/0/movie.avi", root))
        assertNull(legacyDirectory("/storage/F0FA-36DE2/movie.avi", root))
        assertEquals("", legacyDirectory("/storage/f0fa-36de/movie.avi", root))
        assertEquals("dir/nested", legacyDirectory("$root/dir/nested/movie.avi", root))
    }
}
