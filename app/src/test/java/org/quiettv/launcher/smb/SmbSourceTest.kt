package org.quiettv.launcher.smb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.VolumeStatus

class SmbSourceTest {
    private val id = "04519fa8-a5d7-4e15-9ea1-a36f26a054d6"
    private val location = SmbLocation(
        "server.invalid", "Медиатека", "Для семьи\\Диск", 1445, "reader", "secret".toCharArray(), "DOMAIN",
    )

    @Test fun shareAndSubdirectoryAreNotPartOfThePublicId() {
        val requested = mutableListOf<String>()
        val rows = SmbCatalog(id, "Сезон 10", false) { path ->
            requested.add(path)
            null
        }
        val name = "Письмо №2 #1 (100%).mkv"
        rows.add(name, false, 5_000_000_000L, 123L)
        val file = rows.entries().single()
        assertEquals("smb:" + id + "/Сезон 10/" + name, file.id)
        assertEquals(listOf("Сезон 10/" + name), requested)
        assertEquals("Для семьи\\Диск\\Сезон 10\\" + name, location.remote(requested.single()))
        assertEquals(5_000_000_000L, file.size)
        assertEquals(123L, file.modified)
        assertEquals(Kind.VIDEO, file.kind)
        assertFalse(location.toString().contains("server.invalid"))
        assertFalse(location.toString().contains("secret"))
        assertFalse(file.toString().contains("Медиатека"))
    }

    @Test fun divxExtensionIsVisibleWithTheDefaultVideoFilter() {
        val catalog = SmbCatalog(id, "", false) { null }
        catalog.add("Film.DiVX", false, 8192L, 1)
        catalog.add("Film.divx.txt", false, 32L, 1)
        val entry = catalog.entries().single()
        assertEquals(Kind.VIDEO, entry.kind)
        assertEquals("Film", entry.title)
        assertTrue(entry.id.endsWith(".DiVX"))
    }

    @Test fun ogmAppearsAsVideoWithoutShowingUnknownFilesOrChangingOggAudio() {
        val catalog = SmbCatalog(id, "Сезон", false) { null }
        for (name in listOf("Серия.OgM", "Серия.OgM.tmp", "Серия.ru.srt", "Мелодия.ogg")) {
            catalog.add(name, false, 8192L, 1)
        }
        val rows = catalog.entries()
        assertEquals(listOf(Kind.VIDEO, Kind.AUDIO), rows.map { it.kind })
        assertEquals("Серия", rows.first().title)
        assertTrue(rows.first().id.endsWith("/Сезон/Серия.OgM"))
        assertTrue(rows.first().externalText.single().id.endsWith("Серия.ru.srt"))
    }

    @Test fun sortByKindThenNaturalOrderAndLazyFolderStatus() {
        val catalog = SmbCatalog(id, "", false) { null }
        for (name in listOf("10", "2")) catalog.add("Сезон " + name, true, 0, 0)
        for (name in listOf("Звук.mp3", "Снимок.HEIC", "10.MP4", "2.avi", "A.txt", ".thumb.png")) {
            catalog.add(name, false, 1, 0)
        }
        val items = catalog.entries()
        assertEquals(listOf("Сезон 2", "Сезон 10", "2", "10", "Снимок", "Звук"), items.map { it.title })
        assertTrue(items.take(2).all { it.status == VolumeStatus.SCANNING && it.children.isEmpty() })
        assertTrue(items.drop(2).all { it.status == VolumeStatus.READY })
    }

    @Test fun sameFolderCaptionAndAudioAssociationPreservesOffsetAndHidesTextByDefault() {
        val catalog = SmbCatalog(id, "Сезоны/Год 2", false) { null }
        for (name in listOf("Весна 01.avi", "Весна.01.ru -330ms.ac3", "Весна_01.en.srt", "Весна 02.srt")) {
            catalog.add(name, false, 50L, 321L)
        }
        catalog.add("Весна 01.fr.vtt", false, 17_000_000L, 321L)
        val entries = catalog.entries()
        val video = entries.single { it.kind == Kind.VIDEO }
        assertEquals(-330L, video.externalAudio.single().offsetMs)
        assertTrue(video.externalText.single().id.endsWith("Весна_01.en.srt"))
        assertTrue(entries.none { it.kind == Kind.OTHER })
    }

    @Test fun rejectEscapesAndServerSuppliedPathSyntax() {
        val invalidNames = listOf("", ".", "..", ".. ", "x/", "/x", "a\\b", "x:y", "\u0000", "?", "*")
        val catalog = SmbCatalog(id, "", true) { null }
        for (bad in invalidNames) {
            catalog.add(bad, true, 0, 0)
            catalog.add(bad, false, 0, 0)
        }
        assertTrue(catalog.entries().isEmpty())
        for (path in listOf("../a", "foo/../x", "a//b", "c:/a", "a/..", "a\\b", "/a", "a/")) {
            assertEquals(SmbError.INVALID, assertThrows(SmbException::class.java) { location.remote(path) }.reason)
        }
        assertThrows(SmbException::class.java) { SmbCatalog("login@invalid", "", false) { null } }
        assertThrows(SmbException::class.java) { SmbLocation("host.invalid", "sh", "../another").remote("") }
        assertThrows(SmbException::class.java) { SmbLocation("host.invalid", "sh", port = 0).remote("") }
        assertThrows(SmbException::class.java) { SmbLocation("u:p@host.invalid", "sh").remote("") }
    }

    @Test fun independentlyConfiguredSharesCannotCollide() {
        fun sample(uuid: String) = SmbCatalog(uuid, "", true) { null }.also {
            it.add("readme.txt", false, 7L, 123L)
        }.entries().single()
        val first = sample(id)
        val second = sample("04519fa8-a5d7-4e15-9ea1-a36f26a054d7")
        assertFalse(first.id == second.id)
        assertEquals("readme.txt", first.title)
        assertEquals(Kind.OTHER, first.kind)
        assertNull(first.uri)
    }
}
