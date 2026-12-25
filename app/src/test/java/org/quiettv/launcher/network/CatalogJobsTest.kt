package org.quiettv.launcher.network

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class CatalogJobsTest {
    private val jobs = CatalogJobs()
    private val id = "smb:test"

    @Test fun successfulReadReachesNavigationEvenWhenItSupersedesEarlierListings() = runBlocking {
        val ended = mutableListOf<String>()
        val published = mutableListOf<String>()
        for (key in listOf(id, "$id/Series", "smb:test2")) {
            jobs.start(key, this) {
                try { awaitCancellation() } finally { ended += key }
            }
        }
        yield()
        repeat(2) {
            val result = jobs.favorite(id, read = { yield(); "same" }, publish = { published += it })
            // Calling CoroutineScope.cancel(id) would commit the snapshot above
            // and then throw before returning any result to the UI.
            assertEquals("same", result)
            ensureActive()
        }
        yield()
        assertEquals(listOf("same", "same"), published)
        assertEquals(setOf(id, "$id/Series"), ended.toSet())
        jobs.quiesce()
        assertEquals("smb:test2", ended.last())
    }

    @Test fun backAndRefreshPreventStalePublicationAndAllowRetry() = runBlocking {
        for (action in listOf("back", "refresh", "profile")) {
            val published = mutableListOf<String>()
            val slow = async(start = CoroutineStart.UNDISPATCHED) {
                jobs.favorite(id, read = {
                    try { awaitCancellation() } catch (_: CancellationException) { "late" }
                }, publish = { published += it })
            }
            when (action) {
                "back" -> slow.cancel()
                "refresh" -> jobs.cancelBranch(id)
                else -> jobs.quiesce()
            }
            slow.join()
            assertTrue(slow.isCancelled)
            assertTrue(published.isEmpty())
            assertEquals("fresh", jobs.favorite(id, read = { "fresh" }, publish = { published += it }))
            assertEquals(listOf("fresh"), published)
        }
    }

    @Test fun newestRequestOwnsTheResultAndIndependentSharesStayActive() = runBlocking {
        val published = mutableListOf<String>()
        val release = CompletableDeferred<Unit>()
        fun queued(key: String) = async(start = CoroutineStart.UNDISPATCHED) {
            jobs.favorite(key, read = { release.await(); key }, publish = { published += it })
        }
        val superseded = queued(id)
        val unrelated = queued("smb:other")
        val current = queued(id)
        superseded.join()
        assertTrue(superseded.isCancelled)
        assertTrue(current.isActive)
        assertTrue(unrelated.isActive)
        release.complete(Unit)
        assertEquals(id, current.await())
        assertEquals("smb:other", unrelated.await())
        assertEquals(listOf(id, "smb:other"), published.sortedDescending())
    }

    @Test fun missingResultDoesNotCancelOtherReadsOrPublish() = runBlocking {
        val ready = CompletableDeferred<Boolean>()
        jobs.start(id, this) { yield(); ready.complete(true) }
        assertNull(jobs.favorite<String>(id, read = { null }, publish = { fail("No result") }))
        assertTrue(ready.await())
    }
}
