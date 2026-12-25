package org.quiettv.launcher.home

import org.junit.Assert.*
import org.junit.Test

class FavoriteLookupTest {
    private val changes = mutableListOf<FavoriteLookup.State>()
    private val lookup = FavoriteLookup { changes += it }
    private fun open(id: String = "one") = FavoriteRequest(id, FavoriteAction.OPEN)
    private fun folder(id: String = "one") = FavoriteJumpRequest("volume", "folder", listOf("root"), id, true)

    @Test fun fastLookupNeverShowsWaitingAndConsumesBeforeLaunching() {
        val request = open()
        assertTrue(lookup.start(request))
        assertEquals("one", lookup.state.activeId)
        assertTrue(lookup.consume(request))
        assertNull(lookup.state.activeId)
        assertFalse(lookup.consume(request))
        assertFalse(lookup.slow(request))
        assertFalse(lookup.cancel())
        assertEquals(2, changes.size)
        assertTrue(changes.all { it.loadingId == null })
    }

    @Test fun repeatedOkDoesNotReplaceThePendingRequestOrRestartItsTimer() {
        val first = open()
        val repeated = open()
        lookup.start(first)
        assertFalse(lookup.start(repeated))
        assertTrue(lookup.active(first))
        assertFalse(lookup.active(repeated))
        assertFalse(lookup.slow(repeated))
        assertTrue(lookup.slow(first))
        assertFalse(lookup.slow(first))
        assertEquals("one", lookup.state.loadingId)
        assertFalse(lookup.consume(repeated))
        assertEquals(2, changes.size)
        assertTrue(lookup.consume(first))
        assertNull(lookup.state.loadingId)
    }

    @Test fun cancelAndRetryOnSameTileRejectsTheFirstResultTimerAndCleanup() {
        val old = open()
        lookup.start(old)
        lookup.slow(old)
        assertTrue(lookup.cancel())
        assertFalse(lookup.cancel())
        val retry = open()
        lookup.start(retry)
        assertFalse(lookup.slow(old))
        assertFalse(lookup.defer(old, folder()))
        assertFalse(lookup.consume(old))
        assertSame(retry, lookup.state.pending)
        assertTrue(lookup.slow(retry))
        assertTrue(lookup.consume(retry))
        assertEquals(FavoriteLookup.State(), lookup.state)
    }

    @Test fun changingTileOrActionInvalidatesLateCallbacks() {
        val previous = open()
        val next = open("two")
        val restart = FavoriteRequest("two", FavoriteAction.RESTART)
        lookup.start(previous)
        lookup.slow(previous)
        assertTrue(lookup.start(next))
        assertNull(lookup.state.loadingId)
        assertFalse(lookup.consume(previous))
        assertFalse(lookup.defer(next, folder("one")))
        assertTrue(lookup.start(restart))
        assertFalse(lookup.slow(next))
        assertFalse(lookup.consume(next))
        assertTrue(lookup.consume(restart))
    }

    @Test fun folderWaitsForLayoutWithoutAnIdleGapAndCannotJumpAfterBack() {
        val request = open()
        val jump = folder()
        lookup.start(request)
        lookup.slow(request)
        assertTrue(lookup.defer(request, jump))
        assertTrue(changes.all { it.activeId == "one" })
        assertNull(lookup.state.pending)
        assertEquals("one", lookup.state.loadingId)
        assertFalse(lookup.start(open()))
        assertSame(jump, lookup.state.jump)
        assertFalse(lookup.consume(request)) // finally of the original lookup
        assertFalse(lookup.slow(request))
        assertTrue(lookup.cancel())
        assertFalse(lookup.consume(jump))
        assertFalse(lookup.cancel())
    }

    @Test fun repeatedOkWhileBuildingLayoutKeepsTheOriginalActionAndIndicatorUntilHandoff() {
        val request = open()
        val destination = folder()
        lookup.start(request)
        lookup.slow(request)
        lookup.defer(request, destination)
        assertFalse(lookup.start(open()))
        assertFalse(lookup.consume(request))
        assertEquals("one", lookup.state.loadingId)
        assertTrue(lookup.consume(destination))
        assertNull(lookup.state.loadingId)
        assertNull(lookup.state.activeId)
        assertFalse(lookup.consume(destination))
    }

    @Test fun obsoleteLayoutCannotConsumeANewJumpWithTheSameDestination() {
        val first = open()
        val oldJump = folder()
        lookup.start(first)
        lookup.defer(first, oldJump)
        val next = FavoriteRequest("one", FavoriteAction.LOCATE)
        val nextJump = folder()
        lookup.start(next)
        assertFalse(lookup.consume(oldJump))
        assertTrue(lookup.defer(next, nextJump))
        assertFalse(lookup.consume(oldJump))
        assertTrue(lookup.consume(nextJump))
        assertNull(lookup.state.activeId)
        assertFalse(lookup.consume(nextJump))
    }

    @Test fun longPressAfterCancellingALookupIsNotAlsoATap() {
        val old = open()
        lookup.start(old)
        lookup.cancel() // next independent key-down
        var holds = 0
        val gesture = OkGesture(500, { lookup.start(open()) }, { holds++ })
        assertFalse(lookup.consume(old))
        gesture.advance(500)
        gesture.advance(900, released = true)
        assertEquals(1, holds)
        assertNull(lookup.state.activeId)
    }
}
