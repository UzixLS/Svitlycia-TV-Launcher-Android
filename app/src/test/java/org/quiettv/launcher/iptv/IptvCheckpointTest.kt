package org.quiettv.launcher.iptv

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class IptvCheckpointTest {
    @get:Rule val disk = TemporaryFolder()
    private val pending = Memory()
    private var nanos = 0L
    private val channels = (0..4).map {
        IptvChannel("key-$it", "Example", "", null, "https://media.example.org/$it", false)
    }
    private val saved = IptvSnapshot(
        "12456789-1234-1234-1234-123456789abc", "Feed", "https://media.example.org/all",
        intervalHours = 6, hideUnavailable = true, lastSuccessMs = 90L,
    )

    private class Memory : IptvCheckpoint.Pending {
        var value: IptvSnapshot? = null
        var writes = 0
        var reject = false
        override fun load(id: String) = value
        override fun save(snapshot: IptvSnapshot) {
            if (reject) throw IOException("details must stay private")
            value = snapshot
            writes++
        }
        override fun remove(id: String) { value = null }
    }

    private fun restart() = IptvCheckpoint(pending, { disk.root }, { 100L }, { nanos })
    private suspend fun begin() = restart().start(saved.copy(channels = channels))
    private fun file() = disk.root.listFiles()!!.single { it.extension == "state" }
    private fun index(channel: IptvChannel) = channels.indexOf(channel)

    @Test fun cancellingInFlightSavesOnlyCompletedInspections() = runBlocking {
        val pass = begin()
        val inspecting = CompletableDeferred<Unit>()
        val job = launch {
            pass.check({
                if (index(it) == 2) {
                    inspecting.complete(Unit)
                    awaitCancellation()
                }
                index(it) != 1
            }) {}
        }
        withTimeout(5_000) { inspecting.await() }
        job.cancelAndJoin()

        val resumed = requireNotNull(restart().resume(saved))
        val checked = arrayListOf<Int>()
        val states = arrayListOf<RefreshProgress>()
        val hidden = resumed.check({
            val i = index(it)
            checked.add(i)
            i == 3 || i == 2 && checked.size > 3
        }, states::add)
        assertEquals(RefreshProgress(1, 2, 5), states.first())
        assertEquals(listOf(2, 3, 4, 1, 2, 4), checked)
        assertEquals(setOf("key-1", "key-4"), hidden)
        assertEquals(RefreshProgress(2, 3, 3), states.last())
        assertEquals(1, pending.writes)
    }

    @Test fun phaseBoundaryAndPartiallyRecoveredRetriesSurviveMultipleRestarts() = runBlocking {
        var cancelled = false
        try {
            begin().check({ index(it) % 2 == 1 }) {
                if (it.phase == 2) throw CancellationException()
            }
        } catch (_: CancellationException) { cancelled = true }
        assertTrue(cancelled)
        assertEquals(RefreshProgress(2, 0, 3), PassCursor.read(file(), 100L, 5)?.progress())

        val visits = arrayListOf<Int>()
        try {
            requireNotNull(restart().resume(saved)).check({
                visits.add(index(it))
                index(it) == 0
            }) {
                if (it.checked == 2) throw CancellationException()
            }
            fail()
        } catch (_: CancellationException) { }
        assertEquals(listOf(0, 2), visits)
        val states = arrayListOf<RefreshProgress>()
        val result = requireNotNull(restart().resume(saved)).check({
            visits.add(index(it))
            true
        }, states::add)
        assertEquals(listOf(0, 2, 4), visits)
        assertEquals(listOf(RefreshProgress(2, 2, 3), RefreshProgress(2, 3, 3)), states)
        assertEquals(setOf("key-2"), result)
        val finished = requireNotNull(restart().resume(saved))
        assertEquals(result, finished.check({ error("A completed channel was rechecked") }) {})
        assertEquals(1, pending.writes)
    }

    @Test fun processDeathReplaysOnlyWorkSinceTheLastPeriodicWrite() = runBlocking {
        val pass = begin()
        lateinit var beforeDeath: ByteArray
        try {
            pass.check({
                nanos += TimeUnit.MILLISECONDS.toNanos(2500)
                true
            }) {
                if (it.checked == 3) {
                    beforeDeath = file().readBytes()
                    throw CancellationException()
                }
            }
            fail()
        } catch (_: CancellationException) { }
        assertEquals(3, PassCursor.read(file(), 100L, 5)?.checked)
        // Simulate process death before a cooperative cancellation could have saved channel 3.
        file().writeBytes(beforeDeath)
        assertEquals(2, PassCursor.read(file(), 100L, 5)?.checked)
        val visited = arrayListOf<Int>()
        val pass2 = requireNotNull(restart().resume(saved))
        assertTrue(pass2.check({ visited.add(index(it)) }) {}.isEmpty())
        assertEquals(listOf(2, 3, 4), visited)
        assertEquals(1, pending.writes)
        assertTrue(requireNotNull(restart().resume(saved)).check({ error("Already done") }) {}.isEmpty())
    }

    @Test fun missingOrCorruptCountersRestartFromTheIntactUnpublishedSnapshot() = runBlocking {
        begin().check({ false }) {}
        assertEquals(34L, file().length())
        val bytes = file().readBytes()
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
        file().writeBytes(bytes)
        val recovered = requireNotNull(restart().resume(saved))
        val calls = mutableListOf<Int>()
        assertTrue(recovered.check({ calls.add(index(it)) }) {}.isEmpty())
        assertEquals((0..4).toList(), calls)
        assertTrue(file().delete())
        assertNotNull(restart().resume(saved))
        assertEquals(0, PassCursor.read(file(), 100L, 5)?.checked)
        assertEquals(1, pending.writes)
    }

    @Test fun requireNewerMatchingIdentityAndFilterWithoutResurrectingOldSettings() = runBlocking {
        assertNull(restart().resume(saved))
        val pass = begin()
        assertTrue(pass.snapshot.lastSuccessMs > saved.lastSuccessMs)
        assertNull(restart().resume(saved.copy(lastSuccessMs = pass.snapshot.lastSuccessMs)))
        assertNull(restart().resume(saved.copy(lastSuccessMs = 200L)))
        assertNull(restart().resume(saved.copy(url = "https://media.example.org/replacement")))
        assertNull(restart().resume(saved.copy(id = "00000000-0000-0000-0000-000000000000")))
        assertNull(restart().resume(saved.copy(hideUnavailable = false)))
        val updated = saved.copy(label = "New", intervalHours = 12)
        val next = requireNotNull(restart().resume(updated))
        assertEquals("New", next.snapshot.label)
        assertEquals(12, next.snapshot.intervalHours)
        assertEquals(channels, next.snapshot.channels)
        restart().remove(saved.id)
        assertNull(pending.value)
        assertNull(restart().resume(saved))
        assertTrue(disk.root.listFiles()!!.isEmpty())
    }

    @Test fun staleWriterCannotOverwriteASubsequentPass() = runBlocking {
        val checkpoints = restart()
        val original = checkpoints.start(saved.copy(channels = channels))
        try {
            original.check({
                if (index(it) == 1) checkpoints.start(saved.copy(channels = channels.reversed()))
                false
            }) {}
            fail()
        } catch (_: CancellationException) { }
        val fresh = requireNotNull(checkpoints.resume(saved))
        assertEquals(channels.reversed(), fresh.snapshot.channels)
        assertEquals(0, PassCursor.read(file(), 100L, 5)?.checked)
    }

    @Test fun storageFailureIsSanitizedAndNotAnEmptyOrFailedChannelList() = runBlocking {
        pending.reject = true
        try {
            begin()
            fail()
        } catch (problem: IptvException) {
            assertEquals(IptvError.STORAGE, problem.reason)
            assertNull(problem.cause)
            assertEquals("STORAGE", problem.message)
        }
    }

    @Test fun maximumCheckpointIsBoundedAndRejectsMismatchedMetadata() {
        val file = disk.newFile("progress")
        val state = PassCursor(3L, 20_000, next = 20_000, checked = 20_000)
        state.failures.set(0, 20_000)
        state.write(file)
        assertEquals(2_533L, file.length())
        assertEquals(20_000, PassCursor.read(file, 3L, 20_000)?.failures?.cardinality())
        assertNull(PassCursor.read(file, 4L, 20_000))
        assertNull(PassCursor.read(file, 3L, 19_999))
    }
}
