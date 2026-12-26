package org.quiettv.launcher.iptv

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.DeflaterOutputStream
import javax.crypto.Cipher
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

    @Test fun changingAddressNeverPublishesOldChannelsWhenTheNewDownloadFails() {
        val old = source.copy(verified = true)
        val pending = old.copy(lastSuccessMs = 1300, channels = old.channels.reversed(),
            hidden = emptySet(), verified = false)
        for (replacement in listOf("https://other.invalid/new", old.url + "?v=2")) {
            for (check in listOf(true, false)) {
                val value = old.edited("Another", replacement, 6, check, pending)
                // The edit reaches storage before the refresh starts. On failure it survives a restart.
                val saved = IptvRecord.open(id, IptvRecord.seal(value, secret), secret)
                val failed = saved.reference(null, false, RefreshProgress(error = IptvError.NETWORK))
                assertEquals(0, failed.loaded)
                assertFalse(failed.previous)
                assertEquals(IptvSnapshot(id, "Another", replacement, 6, check), saved)
            }
        }
    }

    @Test fun sameAddressKeepsTheLastGoodResultAndCanAcceptItsPendingListWhenChecksStop() {
        val old = source.copy(verified = true)
        val pending = old.copy(lastSuccessMs = 1300, channels = old.channels.reversed(),
            hidden = emptySet(), verified = false)
        val renamed = old.edited("Another", old.url, 6, true, pending)
        assertEquals(old.copy(label = "Another", intervalHours = 6), renamed)
        assertTrue(renamed.reference(null, false, RefreshProgress(error = IptvError.NETWORK)).previous)
        val disabled = old.edited("Another", old.url, 6, false, pending)
        assertEquals(pending.copy(label = "Another", intervalHours = 6, hideUnavailable = false), disabled)
        val expected = renamed.copy(hideUnavailable = false, hidden = emptySet(), verified = false)
        assertEquals(expected, old.edited("Another", old.url, 6, false))
        for (unrelated in listOf(pending.copy(url = "https://other.invalid/list"),
            pending.copy(id = "deadbeef-0000-4000-8000-0123456789ac"), pending.copy(lastSuccessMs = 1100))) {
            assertEquals(expected, old.edited("Another", old.url, 6, false, unrelated))
        }
    }

    @Test fun allPlaybackFieldsAndHiddenChannelsRoundTripInOriginalOrder() {
        val record = IptvRecord.seal(source, secret)
        assertEquals(source, IptvRecord.open(id, record, secret))
        assertEquals("IptvSnapshot(<redacted>)", source.toString())
        val empty = source.copy(intervalHours = 0, channels = emptyList(), hidden = emptySet())
        assertEquals(empty, IptvRecord.open(id, IptvRecord.seal(empty, secret), secret))
    }

    @Test fun persistedChecksDistinguishAllPassedFromNeverCheckedAfterRestart() {
        val enabled = source.copy(hidden = emptySet())
        val confirmed = enabled.copy(verified = true)
        for (snapshot in listOf(enabled.copy(hideUnavailable = false), enabled, confirmed)) {
            val stored = IptvRecord.seal(snapshot, secret)
            val restored = IptvRecord.open(id, stored, secret)
            val expected = when (snapshot) {
                enabled -> ChannelCheck.INCOMPLETE
                confirmed -> ChannelCheck.VERIFIED
                else -> ChannelCheck.OFF
            }
            assertEquals(expected, restored.reference(null, false, RefreshProgress()).check)
            assertEquals(snapshot, restored)
        }
        assertThrows(IllegalArgumentException::class.java) {
            IptvRecord.seal(confirmed.copy(hideUnavailable = false), secret)
        }
        assertThrows(IllegalArgumentException::class.java) {
            IptvRecord.seal(confirmed.copy(lastSuccessMs = 0), secret)
        }
    }

    @Test fun oldProfilesKeepTheirListsButOnlyRecordedFailuresProveACompletedCheck() {
        for (failed in listOf(false, true)) {
            // Version 1 has no completion bit. Synthetic ASCII fields use two-byte lengths.
            val bytes = ByteArrayOutputStream()
            DataOutputStream(DeflaterOutputStream(bytes)).use { out ->
                out.writeUTF("TV")
                out.writeUTF("https://example.org/list")
                out.writeInt(24)
                out.writeBoolean(true)
                out.writeLong(1234L)
                out.writeInt(1)
                for (field in listOf("a", "One", "", "", "https://example.org/channel", "")) out.writeUTF(field)
                out.writeBoolean(false)
                out.writeBoolean(false)
                out.writeBoolean(failed)
            }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, secret)
            cipher.updateAAD("QuietTV:iptv:1:$id".toByteArray(Charsets.US_ASCII))
            val record = byteArrayOf(1) + cipher.iv + cipher.doFinal(bytes.toByteArray())
            val restored = IptvRecord.open(id, record, secret)
            assertEquals(1, restored.channels.size)
            assertEquals(failed, restored.verified)
            assertEquals(failed, "a" in restored.hidden)
            assertEquals(restored, IptvRecord.open(id, IptvRecord.seal(restored, secret), secret))
        }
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
