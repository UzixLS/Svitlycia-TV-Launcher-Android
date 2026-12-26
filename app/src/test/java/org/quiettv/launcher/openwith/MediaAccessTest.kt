package org.quiettv.launcher.openwith

import java.io.Closeable
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind

class MediaAccessTest {
    private val profile = "dd42453e-a592-4cd7-903c-655b2c5e2e33"
    private val source = "content://media/12ab-34cd/video/media/12345678901"
    private val viewer = "org.example.viewer"
    private val owner = "org.example.home"
    private val uid = 10203
    private val media = requireNotNull(SharedMedia.parse(Kind.VIDEO, "dir/a.MKV", source, 100))
    private fun session() = MediaAccess(media.newUri(owner), media, viewer, uid, 50L, MediaInput::close)

    @Test fun sharingUsesOnlyAGenericUriAndAnIndependentOpaqueHandle() {
        val file = requireNotNull(SharedMedia.parse(
            Kind.VIDEO, "smb:$profile/Юг A/recording%+.MP4",
            "smbqt://$profile/%D0%AE%D0%B3%20A/recording%25%2B.MP4", 9_000_000_000L,
        ))
        assertTrue(file.network)
        assertEquals(9_000_000_000L, file.size)
        assertEquals("media.mp4", file.uriName)
        assertEquals("media.mp4", file.displayName)
        assertEquals("video/mp4", file.mime)
        val pattern = Regex("content://org\\.example\\.home\\.openmedia/[a-zA-Z0-9_-]{43}/media\\.mp4")
        val issued = List(12) { file.newUri(owner) }
        assertEquals(12, issued.distinct().size)
        for (uri in issued) assertTrue(pattern.matches(uri))
        assertFalse(file.toString().contains("recording"))
        assertFalse(file.toString().contains(profile))
    }

    @Test fun acceptOnlyCatalogMediaWithMatchingSourceCollections() {
        assertEquals("video/x-matroska", media.mime)
        assertEquals("media.mkv", media.uriName)
        assertEquals("a.mkv", media.displayName)
        assertFalse(media.network)
        val root = "content://media/external"
        assertEquals("audio/mpeg", SharedMedia.parse(Kind.AUDIO, "a.MP3", "$root/audio/media/9", 0)?.mime)
        assertEquals("image/jpeg", SharedMedia.parse(Kind.PHOTO, "a.JPG", "$root/images/media/9", 1)?.mime)
        assertEquals("video/ogg", SharedMedia.parse(Kind.VIDEO, "a.ogm", "$root/file/9", 1)?.mime)
        assertNull(SharedMedia.parse(Kind.VIDEO, "a.mp4", "$root/file/9", 1))
        assertNull(SharedMedia.parse(Kind.VIDEO, "a.mp4", "$root/images/media/9", 1))
        assertNull(SharedMedia.parse(Kind.AUDIO, "a.mp3", source, 1))
        assertNull(SharedMedia.parse(Kind.FOLDER, "a.mp4", source, 1))
        assertNull(SharedMedia.parse(Kind.OTHER, "a.mp4", source, 1))
        assertNull(SharedMedia.from(Entry("a.mp4", "a", Kind.VIDEO)))
        val unknown = requireNotNull(SharedMedia.parse(Kind.VIDEO, "file.privateSuffix", source, 1))
        assertEquals("media", unknown.displayName)
        assertEquals("video/*", unknown.mime)
    }

    @Test fun onlyASafeLeafNameIsExposedInMetadataWithoutRepeatingTheExtension() {
        val name = "Кино №2 (2024).MKV"
        val media = requireNotNull(SharedMedia.parse(Kind.VIDEO, "Private/Secret folder/$name", source, 10))
        assertEquals("Кино №2 (2024).mkv", media.displayName)
        assertEquals("media.mkv", media.uriName)
        assertFalse(media.newUri(owner).contains("Кино"))
        val remote = requireNotNull(SharedMedia.parse(
            Kind.VIDEO, "smb:$profile/Folder/Subfolder/Movie #3.mp4",
            "smbqt://$profile/Folder/Subfolder/Movie%20%233.mp4", 10,
        ))
        assertEquals("Movie #3.mp4", remote.displayName)
        assertEquals("media.mp4", remote.uriName)
        val dup = SharedMedia.parse(Kind.VIDEO, "Clip.mkv.MKV", source, 10)
        assertEquals("Clip.mkv", dup?.displayName)
        val long = "Короткая серия ".repeat(18) + "Серия 123.mkv"
        val shortened = requireNotNull(SharedMedia.parse(Kind.VIDEO, long, source, 10)).displayName
        assertTrue(shortened.endsWith("Серия 123.mkv"))
        assertTrue(shortened.length <= 128)
        assertTrue(shortened.toByteArray().size <= 240)
    }

    @Test fun suspiciousOrUnreadableNamesAreNeverSharedAsDisplayLabels() {
        for (stem in listOf(
            "", "  ", "…", ".hidden", "example.org", "пример.рф", "127.0.0.1", "2001:db8::1",
            "user@example", "DOMAIN\\login", "user name", "api_key-123", "key=123", "password 123",
            "bearer abc", "movie?session", "token-123", "логин_guest", "пароль 123", "Movie%20clip",
            "movie#secret", "item&token", "abc\u202eexe", "bad\nname", "a＠b", "a".repeat(40),
        )) {
            val item = requireNotNull(SharedMedia.parse(Kind.VIDEO, "folder/$stem.mp4", source, 1))
            assertEquals("media.mp4", item.displayName)
            assertEquals("media.mp4", item.uriName)
        }
    }

    @Test fun rejectOtherProvidersArbitraryPathsAndDecoratedContentUris() {
        for (bad in listOf(
            "file:///storage/dir/file.mp4", "https://example.org/a.m3u8", "content://elsewhere/file/3",
            "content://media/external_primary/video/media/2", "content://media/internal/video/media/2",
            "content://media/external/video/media/9223372036854775808", "content://media/external/video/media/-1",
            "content://media/external/video/media/0", "content://media/../video/media/4",
            "$source/another.mp4", "$source#id", "$source?redirect", "$source%2fother",
        )) assertNull(SharedMedia.parse(Kind.VIDEO, "file.mp4", bad, 5))
    }

    @Test fun networkUrisRequireTheExactProfileAndSingleDecodedCatalogPath() {
        fun accepted(path: String, uri: String) = SharedMedia.parse(Kind.VIDEO, "smb:$profile/$path", uri, 10)
        val base = "smbqt://$profile/"
        assertNotNull(accepted("a/video.mkv", base + "a/video.mkv"))
        assertNull(accepted("a/video.mkv", base + "a/other.mkv"))
        assertNull(accepted("a/video.mkv", base + "a%2fvideo.mkv"))
        assertNull(accepted("a/../video.mkv", base + "a/%2e%2e/video.mkv"))
        assertNull(accepted("a\\video.mkv", base + "a%5cvideo.mkv"))
        assertNull(accepted("a//video.mkv", base + "a//video.mkv"))
        assertNull(accepted("video.mkv", base + "video.mkv?q"))
        assertNull(accepted("video.mkv", base + "video.mkv#id"))
        assertNull(accepted("video.mkv", "smbqt://other@$profile/video.mkv"))
        assertNull(accepted("video.mkv", "smbqt://$profile:445/video.mkv"))
        assertNull(accepted("video.mkv", "smbqt://example.org/video.mkv"))
        assertNull(accepted("video.mkv", "smbqt://$profile/video%"))
        assertNull(accepted("audio.mp3", base + "audio.mp3"))
    }

    @Test fun requireExactCapabilityRecipientAndRealReadPermissionUntilTheDeadline() {
        val active = session()
        val path = active.uri
        assertTrue(active.permits(path, uid, viewer, true, 49))
        assertFalse(active.permits(path, uid + 1, viewer, true, 49))
        assertFalse(active.permits(path, uid, "org.example.other", true, 49))
        assertFalse(active.permits(path, uid, null, true, 49))
        assertFalse(active.permits(path, uid, viewer, false, 49))
        for (uri in listOf(
            session().uri, "$path/child", "$path#frag", "$path?k", "$path/../media.mkv",
            path.replace("/media.", "/%6dedia."), path.replace(".mkv", ".mp4"),
        )) assertFalse(active.permits(uri, uid, viewer, true, 49))
        assertFalse(active.permits(path, uid, viewer, true, 50))
        assertNull(active.reserve("r", 50))
        active.revoke()
        assertFalse(active.permits(path, uid, viewer, true, 49))
        assertNull(active.reserve("r", 49))
    }

    @Test fun boundedIndependentReadHandlesCloseExactlyOnceOnCancelOrRevoke() {
        val active = session()
        for (mode in listOf("", "w", "wt", "wa", "rw", "rwt", "r+", "read")) {
            assertNull(active.reserve(mode, 1L))
        }
        val slots = List(4) { requireNotNull(active.reserve("r", 1)) }
        assertNull(active.reserve("r", 1))
        val closed = IntArray(4)
        for ((index, slot) in slots.withIndex()) {
            val file = slot.reader({ 1L }) { MediaInput(100, Closeable { closed[index]++ }) { _, _, _, n -> n } }
            assertSame(file, slot.reader({ 1L }) { error("Opened twice") })
        }
        slots.first().close()
        slots.first().close()
        assertArrayEquals(intArrayOf(1, 0, 0, 0), closed)
        val reopened = requireNotNull(active.reserve("r", 2))
        active.revoke()
        active.revoke()
        slots.forEach { it.close() }
        assertArrayEquals(intArrayOf(1, 1, 1, 1), closed)
        assertFalse(reopened.active(2))
        assertThrows(IOException::class.java) { reopened.reader({ 2L }) { error("Late open") } }
    }

    @Test fun revokingDuringConnectionOrChangingTheFileSizeDiscardsTheHandle() {
        for (cause in listOf("revoked", "expired", "resized")) {
            var clock = 0L
            var closed = 0
            val active = session()
            val slot = requireNotNull(active.reserve("r", clock))
            assertThrows(IOException::class.java) {
                slot.reader({ clock }) {
                    if (cause == "expired") clock = 50
                    if (cause == "revoked") active.revoke()
                    MediaInput(if (cause == "resized") 99L else 100L, Closeable { closed++ }) { _, _, _, n -> n }
                }
            }
            slot.close()
            assertEquals(1, closed)
        }
    }

    @Test fun seekingFourGiBForwardChangesTheContentEvenAtTheSameLowAddress() {
        val boundary = 1L shl 32
        val stream = MediaInput(boundary + 4096, Closeable {}) { position, bytes, offset, length ->
            val count = minOf(length, 3)
            repeat(count) { i ->
                val address = position + i
                bytes[offset + i] = if (address < boundary) 0x11 else 0x22
            }
            count
        }
        fun read(at: Long): ByteArray = ByteArray(8).also { result ->
            assertEquals(8, stream.read(at, result.size, result) { true })
        }
        assertArrayEquals(ByteArray(8) { 0x11 }, read(64))
        assertArrayEquals(ByteArray(8) { 0x22 }, read(boundary + 64))
        assertArrayEquals(byteArrayOf(17, 17, 17, 17, 34, 34, 34, 34), read(boundary - 4))
        assertArrayEquals(ByteArray(8) { 0x11 }, read(64))
    }

    @Test fun seekAndShortReadsAreExactAboveFourGiBAndAtEof() {
        val base = 5_000_000_000L
        val stream = MediaInput(base + 7, Closeable {}) { position, buffer, offset, length ->
            val n = minOf(length, 3)
            repeat(n) { buffer[offset + it] = (position + it).toByte() }
            n
        }
        val bytes = ByteArray(9)
        assertEquals(7, stream.read(base, 9, bytes) { true })
        assertArrayEquals(ByteArray(7) { (base + it).toByte() }, bytes.copyOf(7))
        assertEquals(0, stream.read(base + 7, 9, bytes) { true })
        assertEquals(0, stream.read(Long.MAX_VALUE, 9, bytes) { true })
        assertEquals(9, stream.read(17, 9, bytes) { true })
        assertArrayEquals(ByteArray(9) { (17 + it).toByte() }, bytes)
        assertThrows(IOException::class.java) { stream.read(-1, 1, bytes) { true } }
        assertThrows(IOException::class.java) { stream.read(0, 10, bytes) { true } }
    }

    @Test fun partialCancellationAndPrematureEofNeverReturnStaleData() {
        var active = true
        var calls = 0
        val input = MediaInput(100, Closeable {}) { _, _, _, _ ->
            calls++
            active = false
            2
        }
        assertThrows(IOException::class.java) { input.read(0, 8, ByteArray(8)) { active } }
        assertEquals(1, calls)
        for (bad in listOf(-1, 0, 5)) {
            val broken = MediaInput(100, Closeable {}) { _, _, _, _ -> bad }
            assertThrows(IOException::class.java) { broken.read(0, 4, ByteArray(4)) { true } }
        }
    }
}
