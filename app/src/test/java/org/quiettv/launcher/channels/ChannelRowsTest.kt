package org.quiettv.launcher.channels

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChannelRowsTest {
    private val source = "org.example.tv"
    private val other = "org.example.another"
    private val type = "TYPE_PREVIEW"
    private val link = "example://video/42"

    @Test fun onlyPreviewChannelsAndProgramsOfMatchingOwnerSurvive() {
        var requests = 0
        val rows = ChannelRows { requests++; "  TV  " }
        rows.channel(1, source, type, "  Archive ", null)
        rows.channel(2, source, type, "TV", "")
        rows.channel(3, source, "TYPE_OTHER", "Ignored", "3")
        rows.channel(4, "not a package", type, "Ignored", null)
        rows.channel(0, source, type, "Ignored", null)
        rows.program(1, 1, other, "Wrong owner", link, 10)
        rows.program(2, 1, source, "Bad URI", "file:///example", 2)
        rows.program(3, 3, source, "Wrong kind", link, 3)
        rows.program(4, 101, source, "Unknown channel", link, 4)
        rows.program(5, 1, source, "\t \n ", link, 5)
        rows.program(0, 1, source, "Invalid ID", link, 6)
        rows.program(6, 1, source, " Good\nvideo ", link, 7)
        rows.program(6, 1, source, "Duplicate", link, 8)
        val channels = rows.result()
        assertEquals(1, requests)
        assertEquals(2, channels.size)
        val archive = channels.single { it.key == "channel:org.example.tv:row:1" }
        assertEquals("TV · Archive", archive.title)
        assertEquals(listOf(ChannelCard(archive.key + ":card:6", "Good video", source, link)), archive.cards)
        val empty = channels.single { it.key == "channel:org.example.tv:row:2" }
        assertEquals("TV", empty.title)
        assertTrue(empty.cards.isEmpty())
    }

    @Test fun publisherKeysSurviveRowRecreationAndSeparateOwners() {
        fun read(id: Long, owner: String): AppChannel {
            val rows = ChannelRows { null }
            rows.channel(id, owner, type, "Name", "one:two +")
            return rows.result().single()
        }
        val channel = read(2, source)
        assertEquals("channel:org.example.tv:provider:one%3Atwo+%2B", channel.key)
        assertEquals("org.example.tv · Name", channel.title)
        assertEquals(channel.key, read(784, source).key)
        assertFalse(channel.key == read(2, other).key)
    }

    @Test fun duplicatePublisherKeysUseDistinctRowIdsWithinTheirOwnPackage() {
        val rows = ChannelRows { "Example" }
        rows.channel(2, source, type, "Series 2", "same")
        rows.channel(3, source, type, "Series 10", "same")
        rows.channel(5, other, type, "Series 1", "same")
        assertEquals(
            listOf(
                "channel:org.example.another:provider:same",
                "channel:org.example.tv:row:2",
                "channel:org.example.tv:row:3",
            ),
            rows.result().map { it.key },
        )
    }

    @Test fun sortCardsByDescendingPublisherWeightThenStableRowId() {
        val rows = ChannelRows { "Example" }
        rows.channel(1, source, type, "Archive", "one")
        rows.program(4, 1, source, "Fourth", link, -10)
        rows.program(3, 1, source, "Third", link, 20)
        rows.program(1, 1, source, "Second", link, 20)
        rows.program(2, 1, source, "First", link, 100)
        assertEquals(listOf("First", "Second", "Third", "Fourth"), rows.result().single().cards.map { it.title })
    }

    @Test fun stringRepresentationsDoNotRevealProviderData() {
        val rows = ChannelRows { "Private app" }
        rows.channel(1, source, type, "Private title", "private-provider")
        rows.program(1, 1, source, "Private film", link, 1)
        val channel = rows.result().single()
        assertEquals("AppChannel(cards=1)", channel.toString())
        assertEquals("ChannelCard", channel.cards.single().toString())
    }
}
