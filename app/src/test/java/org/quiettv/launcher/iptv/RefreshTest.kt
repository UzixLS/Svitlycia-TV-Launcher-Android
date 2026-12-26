package org.quiettv.launcher.iptv

import java.io.Closeable
import java.net.SocketTimeoutException
import javax.net.ssl.SSLHandshakeException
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

    @Test fun realCheckCountsTlsDenialAndBrokenStreamsTwiceButLetsRecoveryThrough() = runBlocking {
        val keys = listOf("stable", "tls", "denied", "login", "lost", "transient")
        val sources = keys.map { IptvChannel(it, it, "", null, "https://media.example.org/$it", true) }
        val gets = arrayListOf<String>()
        val closed = arrayListOf<String>()
        val events = arrayListOf<RefreshProgress>()
        val segment = ByteArray(3 * 188).apply {
            repeat(3) { this[it * 188] = 0x47; this[it * 188 + 3] = 0x10 }
        }
        val client = IptvClient { uri, _, _ ->
            val name = uri.path.drop(1)
            gets.add(name)
            val bytes = when {
                name == "tls" -> throw SSLHandshakeException("synthetic handshake failure")
                name == "denied" -> throw IptvException(IptvError.NETWORK, StreamIssue.HTTP)
                name == "login" -> "<html>Please sign in</html>".toByteArray()
                name == "lost.ts" -> throw SocketTimeoutException()
                name == "transient" && gets.count { it == name } == 1 -> throw SSLHandshakeException("synthetic temporary failure")
                name.endsWith(".ts") -> segment
                else -> "#EXTM3U\n#EXT-X-TARGETDURATION:5\n#EXTINF:5,\n/$name.ts\n".toByteArray()
            }
            IptvReply(uri, 200, null, null, bytes.size.toLong(), bytes.inputStream(), Closeable { closed.add(name) })
        }
        val hidden = unavailableChannels(sources, client::check, events::add)
        assertEquals(setOf("tls", "denied", "login", "lost"), hidden)
        assertEquals(keys + keys.drop(1), gets.filterNot { it.endsWith(".ts") })
        assertEquals(listOf("stable.ts", "lost.ts", "lost.ts", "transient.ts"), gets.filter { it.endsWith(".ts") })
        assertEquals(listOf("stable", "stable.ts", "login", "lost", "login", "lost", "transient", "transient.ts"), closed)
        assertEquals(listOf(1 to 6, 2 to 5), events.map { it.phase to it.total }.distinct())
    }

    @Test fun aDownloadedListIsNotACompletedCheckEvenWhenTheOptionWasJustEnabled() {
        val saved = IptvSnapshot("test", "TV", "https://example.org", 0, false, 1, channels)
        val off = saved.reference(null, false, RefreshProgress())
        assertEquals(ChannelCheck.OFF, off.check)
        assertEquals(3, off.loaded)
        assertFalse(saved.keepsVerification(saved.url, true))
        val enabled = saved.copy(hideUnavailable = true)
        val candidate = enabled.copy(lastSuccessMs = 2L, channels = channels.take(2))
        for (stage in listOf(RefreshProgress(), RefreshProgress(1, 1, 2), RefreshProgress(2, 1, 1),
            RefreshProgress(error = IptvError.STORAGE))) {
            val state = enabled.reference(candidate, stage.phase > 0, stage)
            assertEquals(ChannelCheck.INCOMPLETE, state.check)
            assertEquals(3, state.loaded)
            assertTrue(state.previous)
            assertTrue(state.pending)
        }
        val firstEver = enabled.copy(lastSuccessMs = 0, channels = emptyList())
            .reference(candidate, false, RefreshProgress())
        assertFalse(firstEver.previous)
        assertEquals(2, firstEver.loaded)
        assertEquals(ChannelCheck.INCOMPLETE, firstEver.check)
    }

    @Test fun onlyThePreviouslyCommittedResultIsDisplayedDuringRefreshAndAfterAnError() {
        val saved = IptvSnapshot("test", "TV", "https://example.org", 0, true,
            1, channels, setOf("offline"), verified = true)
        assertTrue(saved.keepsVerification(saved.url, true))
        assertFalse(saved.keepsVerification(saved.url, false))
        assertFalse(saved.keepsVerification("https://example.org/new", true))
        val candidate = saved.copy(lastSuccessMs = 2L, channels = channels.take(1),
            verified = false, hidden = emptySet())
        val idle = saved.reference(null, false, RefreshProgress())
        assertEquals(ChannelCheck.VERIFIED, idle.check)
        assertFalse(idle.previous)
        for (state in listOf(saved.reference(candidate, true, RefreshProgress(1, 1, 1)),
            saved.reference(candidate, false, RefreshProgress()),
            saved.reference(null, false, RefreshProgress(error = IptvError.NETWORK)))) {
            assertTrue(state.previous)
            assertEquals(ChannelCheck.VERIFIED, state.check)
            assertEquals(1L, state.lastSuccessMs)
            assertEquals(3, state.loaded)
            assertEquals(1, state.hiddenCount)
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

    @Test fun refreshOptionsKeepTheStoredHoursAndMenuOrder() {
        val hours = listOf(0, 1, 6, 12, 24, 72, 168)
        assertEquals(hours, IptvInterval.entries.map { it.hours })
        for (interval in IptvInterval.entries) assertSame(interval, IptvInterval.fromHours(interval.hours))
        for (invalid in listOf(-1, 2, 36, 169, Int.MAX_VALUE)) assertNull(IptvInterval.fromHours(invalid))
    }

    @Test fun dueOnlyWhenRequired() {
        assertFalse(isDue(0, 0, Long.MAX_VALUE))
        for (option in IptvInterval.entries - IptvInterval.MANUAL) {
            val interval = option.hours
            val deadline = interval * 3_600_000L + 1
            assertTrue(isDue(interval, 0, 1))
            assertFalse(isDue(interval, 1, deadline - 1))
            assertTrue(isDue(interval, 1, deadline))
            assertTrue(isDue(interval, 1, deadline + 60_000))
            assertTrue(isDue(interval, deadline, 1))
        }
    }
}
