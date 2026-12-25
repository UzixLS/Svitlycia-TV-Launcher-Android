package org.quiettv.launcher.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PictureCatalogTest {
    @Test
    fun modernFolderKeysPreserveTheExactMediaStorePathForSelection() {
        assertEquals("/", picturePath("/", true))
        assertEquals("Фото/2026/", picturePath("Фото/2026/", true))
        assertEquals("A'_B%/C/", picturePath("A'_B%/C/", true))
        assertNull(picturePath(null, true))
    }

    @Test
    fun legacyFolderKeysPreserveTheMountPointAndIgnoreTheFilename() {
        assertEquals("/storage/abcd/Фото", picturePath("/storage/abcd/Фото/1.png", false))
        assertEquals("/storage/abcd", picturePath("/storage/abcd/file.jpg", false))
        assertNotEquals(
            picturePath("/storage/abcd/Фото/1.png", false),
            picturePath("/storage/other/Фото/1.png", false),
        )
    }

    @Test
    fun identicalLabelsDoNotMergeFoldersOrChangeSelectionOnRefresh() {
        val album = PictureFolder("disk-a", "photos/", "USB", "photos", 2)
        assertEquals(album.id, album.copy(count = 5, device = "Disk A").id)
        assertNotEquals(album.id, album.copy(volume = "disk-b").id)
        assertNotEquals(album.id, album.copy(path = "2026/photos/").id)
        assertNotEquals(album.copy(path = "").id, album.copy(path = null).id)
    }
}
