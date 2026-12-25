package org.quiettv.launcher.home

import org.junit.Assert.assertEquals
import org.junit.Test
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.Volume
import org.quiettv.launcher.data.VolumeStatus

class GeometryTest {
    private val video = Entry("movie", "A film", Kind.VIDEO)
    private fun folder(id: String, children: List<Entry>) = Entry(id, id, Kind.FOLDER, children = children)

    private fun target(subfolders: Int, columns: Int, y: Int, leading: Int = 0): String {
        val folders = List(subfolders) { folder("sub$it", listOf(video.copy(id = "movie$it"))) }
        val parent = folder("open", folders + video)
        val root = List(leading) { folder("closed$it", listOf(video)) } + parent
        val volumes = listOf(Volume("d", "Disk", VolumeStatus.READY, root))
        val sections = Sections(emptyList(), null, volumes, mapOf("d" to listOf("open")), columns, Access.FULL)
        val geometry = RowGeometry(1f, 1f, columns, false)
        val key = Item.keyOf("d", "open")
        val item = requireNotNull(sections.file(key))
        return geometry.fitChild(sections, key, item.firstChildFileKey(),
            Item.keyOf("d", parent.children.first().id), y, 934)
    }

    @Test fun listLeavesRoomForCloseAndFirstChild() {
        val g = RowGeometry(1f, 1f, 1, false)
        assertEquals(148, g.below(true))
        assertEquals("item:d:movie", target(0, 1, 712))
        assertEquals("item:d:open", target(0, 1, 713))
    }

    @Test fun nestedDirectoriesNeverPullSelectedParentOffScreen() {
        assertEquals("item:d:movie", target(1, 1, 200))
        assertEquals("item:d:sub0", target(1000, 1, 200))
        assertEquals("item:d:open", target(0, 1, 850))
    }

    @Test fun gridComputesTheNewRowAfterWrapping() {
        assertEquals("item:d:movie", target(0, 3, 730, leading = 0))
        assertEquals("item:d:open", target(0, 3, 730, leading = 2))
        assertEquals("item:d:movie", target(0, 3, 550, leading = 2))
        assertEquals("item:d:sub0", target(1000, 3, 550, leading = 2))
    }

    @Test fun marginAndReservationsScaleWithTheScreen() {
        assertEquals(8, RowGeometry(2f / 3, 1.3f, 1, false).margin)
        assertEquals(246, RowGeometry(1f, 1f, 5, true).below(true))
        assertEquals(0, RowGeometry(2f, 1f, 1, false).below(false))
    }
}
