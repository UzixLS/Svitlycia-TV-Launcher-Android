package org.quiettv.launcher.backup

import java.io.ByteArrayOutputStream
import java.time.LocalDateTime
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Test
import org.quiettv.launcher.prefs.Accent
import org.quiettv.launcher.prefs.Backdrop
import org.quiettv.launcher.prefs.Mode
import org.quiettv.launcher.prefs.SectionView

class BackupBrandingTest {
    @Test fun onlyNewStorageNamesAreGeneratedWhileBothFamiliesRemainDiscoverable() {
        val fixed = LocalDateTime.of(2026, 2, 3, 10, 4, 5)
        val id = UUID.fromString("1234abcd-0000-4000-8000-0123456789ab")
        val label = BackupNames.title(fixed, id)
        assertEquals("Svitlycia-20260203-100405-1234abcd.zip", label)
        assertEquals("Download/Svitlycia/", BackupNames.folder("Download"))
        assertEquals("Download/QuietTV/", BackupNames.legacyFolder("Download"))
        assertTrue(BackupNames.isBackup(label))
        assertTrue(BackupNames.isBackup("QuietTV-20260203-100405-1234abcd.zip"))
        assertTrue(BackupNames.isBackup("QuietTV-20260203-100405-1234abcd (1).ZIP"))
        for (invalid in listOf(
            "unrelated.zip", "QuietTV-other.zip.tmp", "Svitlycia-../example.zip",
            "Svitlycia-other\n.zip", "QuietTV-other\\file.zip", "not-Svitlycia-example.zip",
        )) assertFalse(BackupNames.isBackup(invalid))
    }

    @Test fun readsVersionFiveFromBeforeTheRenameWithoutDependingOnTheCurrentEncoder() {
        // A synthetic 0.1.18 profile. Neither the file name nor the product label belongs in settings.json.
        val profile = """
            {
              "version": 5,
              "preferences": {
                "favorites": ["org.example.tv/.Main"],
                "showRecent": true, "rememberRecent": false,
                "links": {"favoriteLinks": {}, "hidden": {}, "hiddenApps": {}},
                "hiddenVolumes": [], "types": ["VIDEO", "AUDIO", "PHOTO"],
                "grid": false, "remote": false, "mode": "DARK", "accent": "AMBER",
                "backdrop": "CUSTOM", "language": "uk", "scale": 1, "customRgb": 123456,
                "shortcuts": {},
                "sections": {
                  "order": ["favorites", "recent"], "views": {"recent": "STRIP"},
                  "thumbnails": ["recent"], "limits": {"recent": 6}
                },
                "channels": []
              },
              "channelNames": {}, "networks": [], "playlists": []
            }
        """.trimIndent()
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("settings.json"))
            zip.write(profile.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
        val bytes = out.toByteArray()
        assertFalse(BackupCodec.requiresPassword(bytes))
        BackupCodec.decode(bytes, charArrayOf()).use { imported ->
            val p = imported.preferences
            assertEquals(Accent.AMBER, p.accent)
            assertEquals(Mode.DARK, p.mode)
            assertEquals(Backdrop.CUSTOM, p.backdrop)
            assertEquals(123456, p.customRgb)
            assertEquals("uk", p.language)
            assertEquals("org.example.tv/.Main", p.favorites.single())
            assertTrue(p.showRecent)
            assertFalse(p.rememberRecent)
            assertEquals(SectionView.STRIP, p.sections.views["recent"])
            assertEquals(6, p.sections.limits.getValue("recent"))
            val exported = BackupCodec.encode(imported, charArrayOf())
            BackupCodec.decode(exported, charArrayOf()).use { assertEquals(p, it.preferences) }
        }
    }
}
