package org.quiettv.launcher.thumbnails

import org.junit.Assert.*
import org.junit.Test
import org.quiettv.launcher.channels.ChannelCard
import org.quiettv.launcher.home.Program
import org.quiettv.launcher.home.RecentTile
import org.quiettv.launcher.favorites.FavoriteItem
import org.quiettv.launcher.favorites.FavoriteKind

/** The production window takes a memory-only cache reader. No Android bitmap or requests are needed. */
class ThumbnailWindowTest {
    private val cache = mutableMapOf<String, Any>()
    private val window = ThumbnailWindow(cache::get)

    private fun program(index: Int, artwork: String = "current") = Program("channel:demo", ChannelCard(
        "card$index", "Demo", "org.example.demo",
        thumbnailUri = "https://example.org/$artwork/thumb$index",
        posterArtUri = "https://example.org/$artwork/poster$index",
    ), null)

    @Test fun sixPostersRemainDrawableAcrossMenuPauseAndReturnWithoutAllowingBackgroundWork() {
        val tiles = List(6) { program(it) }
        val posters = tiles.mapTo(mutableSetOf()) { it.key }
        window.show(tiles, posters)
        val images = tiles.map { tile ->
            val key = requireNotNull(window.activeKey(tile))
            assertTrue(window.allows(key))
            Any().also { cache[key] = it }
        }
        repeat(3) {
            // The overlay, Activity.onPause and the cancelled lifecycle collector can all revoke work.
            window.show(emptyList())
            for ((i, tile) in tiles.withIndex()) {
                assertNull(window.activeKey(tile))
                assertFalse(window.allows(requireNotNull(requestKey(tile, true))))
                assertSame(images[i], window.peek(tile, true))
                assertSame(images[i], window.peek(program(i), true))
            }
        }
        val refreshed = List(6) { program(it) }
        window.show(refreshed, posters)
        for ((i, tile) in refreshed.withIndex()) {
            assertSame(images[i], window.peek(tile, true))
            assertTrue(window.allows(requireNotNull(requestKey(tile, true))))
        }
    }

    @Test fun recycledTileKeysCannotSubstituteTheWrongImageOrArtworkVariant() {
        val old = program(3)
        val replacement = program(3, "new")
        val key = requireNotNull(requestKey(old, true))
        cache[key] = Any()
        window.show(listOf(old), setOf(old.key))
        assertEquals(old.key, replacement.key)
        assertNull(window.peek(old, false))
        assertNull(window.peek(replacement, true))
        assertNull(window.activeKey(replacement))
        window.show(listOf(replacement), setOf(replacement.key))
        assertFalse(window.allows(key))
        assertNull(window.peek(replacement, true))
    }

    @Test fun recentAndOriginalShareOneCacheValueAndNeitherPinsAnEvictedBitmap() {
        val source = program(2)
        val entry = FavoriteItem("fav:test", "Demo", FavoriteKind.CARD)
        val recent = RecentTile(entry, source)
        val key = requireNotNull(requestKey(source, false))
        assertEquals(key, requestKey(recent, false))
        cache[key] = Any()
        window.show(listOf(recent, source))
        assertSame(cache[key], window.peek(recent, false))
        assertSame(cache[key], window.peek(source, false))
        window.show(emptyList())
        assertNull(window.peek(RecentTile(entry, null), false))
        cache.clear()
        assertNull(window.peek(source, false))
        assertNull(window.peek(recent, false))
        assertFalse(window.allows(key))
    }
}
