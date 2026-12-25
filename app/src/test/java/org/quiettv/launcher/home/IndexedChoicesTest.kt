package org.quiettv.launcher.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IndexedChoicesTest {
    @Test
    fun largeAlbumBindsOnlyRequestedRowsAndResolvesKeysWithoutScanning() {
        var bound = 0
        var opened = -1
        val rows = IndexedChoices(100_000) { index, id ->
            bound++
            Choice(id, "Photo $index") { opened = index }
        }
        assertEquals(100_000, rows.size)
        assertEquals(98_765, rows.position("98765"))
        assertNull(rows.position("-1"))
        assertNull(rows.position("100000"))
        assertNull(rows.position("unavailable"))
        assertEquals(0, bound)

        val row = rows[98_765]
        row.apply()
        assertEquals(98_765, opened)
        assertEquals(1, bound)
        assertEquals("98765", row.id)
    }
}
