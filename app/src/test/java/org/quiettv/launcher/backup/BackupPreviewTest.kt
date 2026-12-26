package org.quiettv.launcher.backup

import java.io.IOException
import org.junit.Assert.*
import org.junit.Test
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.Volume
import org.quiettv.launcher.data.VolumeStatus
import org.quiettv.launcher.favorites.FavoriteState
import org.quiettv.launcher.favorites.Favorites
import org.quiettv.launcher.network.NetworkOptions
import org.quiettv.launcher.prefs.Preferences

class BackupPreviewTest {
    private fun preview(data: BackupData, mounted: Set<String> = emptySet()) =
        BackupPreview(data, mapProfile(data, emptyMap(), emptySet(), mounted, 0))

    private fun sample(): BackupData {
        val share = NetworkOptions("demo", "Library", "smb://server.invalid/demo", "reader", false)
        return BackupData(Preferences(), listOf(BackupNetwork(share, charArrayOf('a', 'b'))),
            wallpaper = byteArrayOf(3, 5))
    }

    private fun assertCleared(data: BackupData) {
        assertArrayEquals(CharArray(2), data.networks.single().password)
        assertArrayEquals(ByteArray(2), data.wallpaper)
    }

    @Test fun dismissBeforeConfirmationWipesOwnedDataAndPreventsReuse() {
        val data = sample()
        val preview = preview(data)
        preview.close()
        preview.close()
        assertCleared(data)
        assertThrows(IllegalStateException::class.java) { preview.take() }
    }

    @Test fun confirmedRestoreOwnsTheSnapshotUntilItFailsEvenIfThePreviewIsDismissed() {
        val data = sample()
        val preview = preview(data)
        assertThrows(IOException::class.java) {
            preview.take().use { snapshot ->
                preview.close()
                assertSame(data, snapshot)
                assertArrayEquals(charArrayOf('a', 'b'), snapshot.networks.single().password)
                assertArrayEquals(byteArrayOf(3, 5), snapshot.wallpaper)
                assertThrows(IllegalStateException::class.java) { preview.take() }
                throw IOException("Interrupted staging")
            }
        }
        assertCleared(data)
    }

    @Test fun restoringWithoutTheOriginalDriveDoesNotBindToNamesOrStaleEntries() {
        val movie = Entry("archive/film.mp4", "Film", Kind.VIDEO, size = 800, modified = 10)
        val hidden = movie.copy(id = "archive/extra.mp4", title = "Extra")
        val disk = Volume("usb:ab12-cd34", "Films", VolumeStatus.READY, listOf(movie, hidden))
        val profile = Preferences()
            .toggleFavorite(requireNotNull(Favorites.entry(disk, movie)))
            .hide(requireNotNull(Favorites.entry(disk, hidden)))
        val other = disk.copy(id = "usb:ef12-3456")
        val restored = preview(BackupData(profile), setOf(other.id)).use {
            assertEquals(1, it.summary.missingDrives)
            it.mapped.preferences
        }

        fun resolve(volume: Volume) =
            Favorites.resolve(restored, emptyList(), listOf(volume), emptyList()).single()
        assertEquals(FavoriteState.OFFLINE, resolve(other).state)
        assertEquals(other.entries, Favorites.visible(listOf(other), restored).single().entries)
        val changed = disk.copy(entries = listOf(movie.copy(modified = 20), hidden.copy(size = 900)))
        assertEquals(FavoriteState.OFFLINE, resolve(changed).state)
        assertEquals(changed.entries, Favorites.visible(listOf(changed), restored).single().entries)

        val fresh = movie.copy()
        val remounted = disk.copy(entries = listOf(hidden.copy(), fresh))
        assertSame(fresh, resolve(remounted).entry)
        assertSame(fresh, Favorites.visible(listOf(remounted), restored).single().entries.single())
    }
}
