package org.quiettv.launcher.iptv

import javax.crypto.KeyGenerator
import org.junit.Assert.*
import org.junit.Test

/** Only synthetic data and a transient JCA key. No Android device, profile or network. */
class IptvStoreTest {
    private val secret = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val id = "deadbeef-0000-4000-8000-0123456789ab"
    private val source = IptvSnapshot(
        id, "Семейный список", "https://example.invalid/list", 24, true, 1234L,
        listOf(
            IptvChannel("a", "Море", "Природа", null, "https://example.invalid/a", false),
            IptvChannel("b", "Гори", "Природа", "https://example.invalid/p",
                "https://example.invalid/b", true, "192.0.2.1", true),
        ),
        setOf("b"),
    )

    @Test fun allPlaybackFieldsAndHiddenChannelsRoundTripInOriginalOrder() {
        val record = IptvRecord.seal(source, secret)
        assertEquals(source, IptvRecord.open(id, record, secret))
        assertEquals("IptvSnapshot(<redacted>)", source.toString())
        val empty = source.copy(intervalHours = 0, channels = emptyList(), hidden = emptySet())
        assertEquals(empty, IptvRecord.open(id, IptvRecord.seal(empty, secret), secret))
    }

    @Test fun aRecordIsSpecificToItsProfileAndMustBeComplete() {
        val record = IptvRecord.seal(source, secret)
        val other = "deadbeef-0000-4000-8000-0123456789ac"
        assertThrows(Exception::class.java) { IptvRecord.open(other, record, secret) }
        assertThrows(Exception::class.java) { IptvRecord.open(id, record.copyOf(record.size - 1), secret) }
        assertThrows(IllegalArgumentException::class.java) {
            IptvRecord.seal(source.copy(id = "../other"), secret)
        }
    }

    @Test fun staleHiddenKeysAndDuplicateChannelIdsCannotReplaceAValidSnapshot() {
        assertThrows(IllegalArgumentException::class.java) {
            IptvRecord.seal(source.copy(hidden = setOf("missing")), secret)
        }
        assertThrows(IllegalArgumentException::class.java) {
            IptvRecord.seal(source.copy(channels = source.channels + source.channels.first()), secret)
        }
    }

    @Test fun largeListsStayBoundedByBothCountAndActualUtf8Size() {
        val channel = source.channels.first()
        val entries = List(20_000) { channel.copy(key = it.toString()) }
        val value = source.copy(channels = entries, hidden = setOf("19999"))
        val restored = IptvRecord.open(id, IptvRecord.seal(value, secret), secret)
        assertEquals(20_000, restored.channels.size)
        assertEquals(entries.last(), restored.channels.last())
        assertEquals(setOf("19999"), restored.hidden)
        assertThrows(IllegalArgumentException::class.java) {
            IptvRecord.seal(value.copy(channels = entries + channel), secret)
        }
        val longUrl = "https://example.invalid/" + "a".repeat(7800)
        val enlarged = List(1600) { channel.copy(key = it.toString(), url = longUrl) }
        assertThrows(IllegalArgumentException::class.java) {
            IptvRecord.seal(value.copy(channels = enlarged, hidden = emptySet()), secret)
        }
    }
}
