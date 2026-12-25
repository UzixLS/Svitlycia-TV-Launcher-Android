package org.quiettv.launcher.iptv

import org.junit.Assert.*
import org.junit.Test

class IptvIdentityTest {
    private fun station(query: String, title: String = "Demo", group: String = "Films"): IptvChannel {
        val url = "https://tv.example.org/stream.m3u8$query"
        return IptvChannel(iptvId(url, title, group), title, group, null, url, true)
    }

    @Test fun uniqueStationSurvivesOnlyKnownAuthorizationChanges() {
        val before = station("?id=41&token=old&expires=100")
        val after = station("?TOKEN=fresh&id=41&expires=200")
        val key = stationIds(listOf(before)).single()
        assertEquals(key, stationIds(listOf(after)).single())
        assertEquals(key, stationIds(listOf(station("?id=41"))).single())
        for (other in listOf(
            station("?id=42&token=old"), station("?id=41&edition=a"),
            station("?id=41", title = "Other"), station("?id=41", group = "Other"),
            after.copy(url = "https://tv.example.org/new.m3u8?id=41"),
        )) assertNotEquals(key, stationIds(listOf(other)).single())
    }

    @Test fun ambiguousRowsAlwaysRequireAnExactStreamMatch() {
        val first = station("?token=a")
        val second = station("?token=b")
        val exact = stationIds(listOf(first, second))
        assertEquals(listOf(first.key, second.key), exact)
        assertFalse(stationIds(listOf(first)).single() in exact)
        assertEquals(exact.reversed(), stationIds(listOf(second, first)))
    }
}
