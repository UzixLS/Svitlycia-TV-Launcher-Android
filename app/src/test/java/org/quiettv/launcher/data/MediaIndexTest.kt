package org.quiettv.launcher.data

import android.provider.MediaStore.Files.FileColumns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MediaIndexTest {
    @Test fun onlyReadableOgmRowsCanBeAddedAsUnclassifiedMovies() {
        val none = FileColumns.MEDIA_TYPE_NONE
        for (others in listOf(true, false)) {
            assertEquals(Kind.VIDEO, indexedMediaKind(none, "Clip.OgM", others) { true })
            assertNull(indexedMediaKind(none, "Clip.ogm", others) { false })
        }
        assertNull(indexedMediaKind(none, "Clip.ogm.tmp", false) { error("unexpected file access") })
        assertEquals(Kind.OTHER, indexedMediaKind(none, "Clip.srt", false) { true })
        assertNull(indexedMediaKind(none, "Clip.srt", false) { false })
    }

    @Test fun ordinaryMediaKeepTheirClassificationWithoutOpeningEachFile() {
        for ((type, kind) in listOf(
            FileColumns.MEDIA_TYPE_VIDEO to Kind.VIDEO, FileColumns.MEDIA_TYPE_IMAGE to Kind.PHOTO,
            FileColumns.MEDIA_TYPE_AUDIO to Kind.AUDIO,
        )) {
            assertEquals(kind, indexedMediaKind(type, "Clip.ogm", false) { error("unexpected file access") })
        }
    }
}
