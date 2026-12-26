package org.quiettv.launcher.network

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.Volume
import org.quiettv.launcher.data.VolumeStatus
import org.quiettv.launcher.home.Catalog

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

    @Test fun profileSwitchAlsoWaitsForPreviouslyCancelledIoToFinish() = runBlocking {
        val unwinding = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        jobs.start(id, this) {
            try {
                awaitCancellation()
            } finally {
                withContext(NonCancellable) {
                    unwinding.complete(Unit)
                    release.await()
                }
            }
        }
        yield()
        jobs.cancelBranch(id)
        unwinding.await()
        val switching = async(start = CoroutineStart.UNDISPATCHED) { jobs.quiesce() }
        try {
            assertFalse(switching.isCompleted)
        } finally {
            release.complete(Unit)
        }
        switching.await()
    }

    @Test fun aSlowParentCannotResetANewerChildResultOrReviveARemovedFolder() = runBlocking {
        val key = "$id/Series"
        val child = Entry("$key/Season", "Season", Kind.FOLDER, status = VolumeStatus.SCANNING)
        val other = child.copy(id = "$key/Season 2")
        val movie = Entry("${child.id}/Film", "Film", Kind.VIDEO)
        for (result in listOf(VolumeStatus.READY, VolumeStatus.ERROR, VolumeStatus.EMPTY)) {
            val files = if (result == VolumeStatus.READY) listOf(movie) else emptyList()
            val cache = other.copy(status = VolumeStatus.READY, children = listOf(movie))
            var root = listOf(Entry(key, "Series", Kind.FOLDER, children = listOf(child, cache)))
            val release = CompletableDeferred<Unit>()
            val published = CompletableDeferred<Unit>()
            jobs.start(key, this) { opened ->
                release.await()
                assertEquals(setOf(child.id), opened)
                fun refresh(entries: List<Entry>) =
                    replaceFolder(root, key, entries, VolumeStatus.READY, opened = opened).single().children
                assertEquals(listOf(other), refresh(listOf(other)))
                val changed = child.copy(kind = Kind.VIDEO)
                assertEquals(listOf(changed), refresh(listOf(changed)))
                val after = refresh(listOf(child, other))
                assertEquals(result, after.first().status)
                assertEquals(files, after.first().children)
                assertSame(other, after.last())
                published.complete(Unit)
            }
            jobs.start(child.id, this) {
                root = replaceFolder(root, child.id, files, result)
                release.complete(Unit)
            }
            published.await()
        }
    }

    @Test fun failedParentShowsRetryAndKeepsOnlyTheNewlyLoadedOpenChild() = runBlocking {
        val key = "$id/Series"
        val child = Entry("$key/Season", "Season", Kind.FOLDER)
        val newMovie = Entry("${child.id}/Film", "Film", Kind.VIDEO)
        val stale = child.copy(id = "$key/Old", children = listOf(newMovie.copy(id = "$key/Old/Film")))
        var tree = listOf(Entry(key, "Series", Kind.FOLDER, children = listOf(child, stale)))
        val loaded = CompletableDeferred<Unit>()
        jobs.start(key, this) {
            loaded.await()
            val failed = replaceFolder(tree, key, emptyList(), VolumeStatus.ERROR, opened = jobs.readyChildren(key))
            val volume = Volume(id, "TV", VolumeStatus.READY, failed)
            val slots = Catalog.items(volume, listOf(key, child.id))
            assertEquals(VolumeStatus.ERROR, slots.single { it.status != null }.status)
            assertFalse(slots.any { it.entry.id == stale.id })
            assertSame(newMovie, slots.single { it.entry.kind == Kind.VIDEO }.entry)
            assertEquals(3, Catalog.items(volume, listOf(key, child.id), limit = 3).size)
            assertTrue(Catalog.items(volume, listOf(key)).none { it.entry.id == child.id })
            assertSame(tree, releaseFailedChild(tree, child.id))
            val closed = releaseFailedChild(failed, child.id).single()
            assertTrue(closed.children.isEmpty())
            assertEquals(VolumeStatus.ERROR, closed.status)
        }
        jobs.start(child.id, this) {
            tree = replaceFolder(tree, child.id, listOf(newMovie), VolumeStatus.READY)
            jobs.published(child.id)
            loaded.complete(Unit)
        }
    }

    @Test fun failedParentDoesNotRetainOldCacheOrAChildClosedBeforeTheFailure() = runBlocking {
        val key = "$id/Series"
        val movie = Entry("$key/Season/Film", "Film", Kind.VIDEO)
        val child = Entry("$key/Season", "Season", Kind.FOLDER, children = listOf(movie))
        val cached = listOf(Entry(key, "Series", Kind.FOLDER, children = listOf(child)))
        for (closed in listOf(false, true)) {
            val release = CompletableDeferred<Unit>()
            val done = CompletableDeferred<Unit>()
            jobs.start(key, this) {
                release.await()
                val brief = replaceFolder(cached, key, emptyList(), VolumeStatus.ERROR,
                    opened = jobs.readyChildren(key)).single()
                assertEquals(VolumeStatus.ERROR, brief.status)
                assertTrue(brief.children.isEmpty())
                done.complete(Unit)
            }
            jobs.start(child.id, this) {
                if (closed) jobs.published(child.id)
            }
            yield()
            if (closed) jobs.cancelBranch(child.id)
            release.complete(Unit)
            done.await()
        }
    }

    @Test fun closingWhileScanningAllowsFreshReadOfTheSamePath() = runBlocking {
        val key = "$id/Series"
        val folder = Entry(key, "Series", Kind.FOLDER, status = VolumeStatus.SCANNING)
        val volume = Volume(id, "TV", VolumeStatus.READY, listOf(folder))
        val waiting = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        jobs.start(key, this) {
            try {
                waiting.complete(Unit)
                awaitCancellation()
            } finally {
                withContext(NonCancellable) {
                    release.await()
                    finished.complete(Unit)
                }
            }
        }
        waiting.await()
        jobs.cancelBranch(key)
        val opened = Catalog.items(volume, emptyList()).single().toggle()
        val pending = Catalog.items(volume, opened.first).single { it.key == opened.second }
        assertEquals(VolumeStatus.SCANNING, pending.status)
        val movie = Entry("$key/Film", "Film", Kind.VIDEO)
        val done = CompletableDeferred<Unit>()
        jobs.start(key, this) {
            release.complete(Unit)
            finished.await()
            val fresh = replaceFolder(volume.entries, key, listOf(movie), VolumeStatus.READY)
            val rows = Catalog.items(volume.copy(entries = fresh), opened.first)
            assertTrue(rows.none { it.status != null })
            assertSame(movie, rows.last().entry)
            done.complete(Unit)
        }
        done.await()
    }
}
