package org.quiettv.launcher.iptv

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class RefreshTest {
    private val channels = listOf("available", "recovered", "offline").map {
        IptvChannel(it, it, "", null, "https://example.org/$it", false)
    }

    private suspend fun unavailableChannels(
        items: List<IptvChannel>,
        inspect: suspend (IptvChannel) -> Boolean,
        progress: (RefreshProgress) -> Unit,
    ): Set<String> {
        val value = IptvSnapshot("test", "TV", "https://example.org", 0, true, 1, items)
        return IptvPass(value, PassCursor(1, items.size), System::nanoTime) {}.check(inspect, progress)
    }

    @Test fun everyUpdateGetsItsOwnTwoOrderedPasses() = runBlocking {
        val attempts = arrayListOf<String>()
        val states = arrayListOf<RefreshProgress>()
        val hidden = unavailableChannels(channels, {
            attempts.add(it.key)
            it.key == "available" || it.key == "recovered" && attempts.size > 3
        }, states::add)
        assertEquals(listOf("available", "recovered", "offline", "recovered", "offline"), attempts)
        assertEquals(setOf("offline"), hidden)
        assertEquals(listOf(1 to 3, 2 to 2), states.map { it.phase to it.total }.distinct())
        attempts.clear()
        assertTrue(unavailableChannels(channels, { attempts.add(it.key) }) {}.isEmpty())
        assertEquals(channels.map { it.key }, attempts)
    }

    @Test fun allFailedIncludingOneChannel() = runBlocking {
        for (candidates in listOf(channels.take(1), channels)) {
            val names = candidates.map { it.key }
            val visits = arrayListOf<String>()
            val hidden = unavailableChannels(candidates, { visits.add(it.key); false }) {}
            assertEquals(names + names, visits)
            assertEquals(names.toSet(), hidden)
        }
    }

    @Test fun cancellationDoesNotFinishWithPartialResults() = runBlocking {
        var count = 0
        try {
            unavailableChannels(channels, { if (++count == 4) throw CancellationException(); false }) {}
            fail()
        } catch (_: CancellationException) {
            assertEquals(4, count)
        }
    }

    @Test fun dueOnlyWhenRequired() {
        assertFalse(isDue(0, 0, Long.MAX_VALUE))
        for (interval in listOf(1, 6, 12, 24, 72, 168)) {
            val deadline = interval * 3_600_000L + 1
            assertTrue(isDue(interval, 0, 1))
            assertFalse(isDue(interval, 1, deadline - 1))
            assertTrue(isDue(interval, 1, deadline))
            assertTrue(isDue(interval, 1, deadline + 60_000))
            assertTrue(isDue(interval, deadline, 1))
        }
    }
}
