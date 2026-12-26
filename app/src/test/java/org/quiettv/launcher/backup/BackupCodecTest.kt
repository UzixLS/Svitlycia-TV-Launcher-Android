package org.quiettv.launcher.backup

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import net.lingala.zip4j.io.outputstream.ZipOutputStream as EncryptedZip
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.CompressionMethod
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.junit.Assert.*
import org.junit.Test
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Volume
import org.quiettv.launcher.data.VolumeStatus
import org.quiettv.launcher.channels.ChannelCard
import org.quiettv.launcher.channels.AppChannel
import org.quiettv.launcher.channels.ChannelRows
import org.quiettv.launcher.favorites.*
import org.quiettv.launcher.iptv.IptvInterval
import org.quiettv.launcher.network.NetworkOptions
import org.quiettv.launcher.prefs.Accent
import org.quiettv.launcher.prefs.Backdrop
import org.quiettv.launcher.prefs.Mode
import org.quiettv.launcher.prefs.Preferences
import org.quiettv.launcher.prefs.RECENT_SECTION
import org.quiettv.launcher.prefs.SectionSettings
import org.quiettv.launcher.prefs.SectionView

class BackupCodecTest {
    private val password = "Тест 🔒 Demo!".toCharArray()
    private val disk = "usb:1234-abcd"
    private val shareId = "00000000-0000-4000-8000-000000000001"
    private val playlistId = "00000000-0000-4000-8000-000000000002"
    private val component = "org.example.demo/org.example.demo.Launcher"
    private val channel = "channel:org.example.demo:provider:%D0%A2%D0%92+2"
    private val row = "channel:org.example.demo:row:17"

    private fun share(id: String = shareId, address: String = "smb://nas.example:1445/Видео/Дети",
                      guest: Boolean = false) =
        BackupNetwork(NetworkOptions(id, "Папка", address, "GROUP\\user", guest), "Тест 🔑".toCharArray())

    private fun playlist(url: String = "https://tv.example.org/list?token=sample", interval: Int = 24) =
        BackupPlaylist(playlistId, "Телеканалы", url, interval, true)

    private fun failure(reason: BackupError, action: () -> Unit) {
        val error = assertThrows(BackupException::class.java) { action() }
        assertEquals(reason, error.reason)
        assertEquals(reason.name, error.message)
        assertNull(error.cause)
    }

    @Test fun allSettingsTravelWithoutDeviceStateOrPlaintext() {
        val settings = Preferences(
            favorites = listOf("org.other.app/.Main", component),
            hiddenVolumes = setOf(disk),
            types = setOf(Kind.AUDIO, Kind.OTHER),
            grid = true, remote = true, mode = Mode.DARK, backdrop = Backdrop.PHOTO,
            language = "uk", scale = 2, photoToken = 123456L, customRgb = 0x345678,
            shortcuts = mapOf(131 to component),
            sections = SectionSettings(
                order = listOf(channel, "favorites", "smb:$shareId", disk, row, "iptv:$playlistId"),
                views = mapOf(disk to SectionView.LIST, row to SectionView.STRIP,
                    "favorites" to SectionView.COMPACT, "smb:$shareId" to SectionView.TILES),
                thumbnails = setOf(channel, disk),
            ),
            channels = setOf(channel, row),
        )
        val guest = BackupNetwork(NetworkOptions(playlistId, "Гости", "//nas.example/Общее", "", true), charArrayOf())
        val source = BackupData(settings, listOf(share(), guest), listOf(playlist()), png(),
            mapOf(row to "Demo · Второй", channel to "Demo · Первый"))
        val file = BackupCodec.encode(source, password)
        val second = BackupCodec.encode(source, password)
        assertTrue(BackupCodec.requiresPassword(file))
        assertTrue(file.take(4).toByteArray().contentEquals(byteArrayOf(80, 75, 3, 4)))
        assertFalse(file.contentEquals(second))
        val view = view(file)
        assertEquals(99, view.getShort(8).toInt())
        assertEquals(3, file[30 + "settings.json".length + 8].toInt()) // AES-256
        assertArrayEquals(png(), source.wallpaper)
        val url = source.playlists.single().url
        assertFalse(file.toString(Charsets.ISO_8859_1).contains(url))
        assertFalse(file.toString(Charsets.UTF_16BE).contains(url))
        assertEquals("BackupData", source.toString())
        assertEquals("BackupPlaylist", source.playlists.single().toString())
        assertEquals("BackupNetwork", source.networks.first().toString())
        val restored = BackupCodec.decode(file, password)
        restored.use {
            assertEquals(settings.copy(photoToken = 0L), it.preferences)
            assertEquals(source.channelNames, it.channelNames)
            assertArrayEquals(source.wallpaper, it.wallpaper)
            val actual = it.networks.first()
            assertEquals(shareId, actual.options.id)
            assertEquals("GROUP\\user", actual.options.login)
            assertEquals(source.networks.first().options.address, actual.options.address)
            assertArrayEquals(source.networks.first().password, actual.password)
            assertTrue(it.networks.last().options.guest)
            assertTrue(it.networks.last().password.isEmpty())
            val list = it.playlists.single()
            assertEquals(url, list.url)
            assertEquals(24, list.intervalHours)
            assertTrue(list.hideUnavailable)
        }
        assertTrue(restored.networks.first().password.all { it == '\u0000' })
        assertTrue(restored.wallpaper!!.all { it.toInt() == 0 })
        assertTrue(source.networks.first().password.any { it != '\u0000' })
        source.close()
        assertArrayEquals("Тест 🔒 Demo!".toCharArray(), password)
    }

    private val open = charArrayOf()
    private fun view(data: ByteArray) = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
    private fun central(data: ByteArray) = view(data).getInt(data.size - 6)
    private fun firstBody(data: ByteArray) = 30 + view(data).getShort(26) + view(data).getShort(28)

    @Test fun openZipReadableWithJdkAndRepackedInReverseOrder() {
        val p = Preferences(language = "ru", backdrop = Backdrop.PHOTO)
        val archive = BackupCodec.encode(BackupData(p, listOf(share()), wallpaper = png()), open)
        assertFalse(BackupCodec.requiresPassword(archive))
        val (text, image) = ZipInputStream(ByteArrayInputStream(archive)).use { zip ->
            assertEquals("settings.json", zip.nextEntry.name)
            val json = zip.readBytes().decodeToString(throwOnInvalidSequence = true)
            assertTrue(json.contains("Тест 🔑"))
            assertTrue(json.contains("\"version\": 1"))
            assertFalse(json.contains("photoToken"))
            assertEquals("wallpaper.png", zip.nextEntry.name)
            val pixels = zip.readBytes()
            assertNull(zip.nextEntry)
            json to pixels
        }
        assertArrayEquals(png(), image)
        val edited = text.replace("\"ru\"", "\"uk\"").toByteArray()
        for (stream in listOf(false, true)) {
            val repacked = standard("wallpaper.png" to image, "settings.json" to edited, streaming = stream)
            assertFalse(BackupCodec.requiresPassword(repacked))
            BackupCodec.decode(repacked, open).use {
                assertEquals(p.copy(language = "uk"), it.preferences)
                assertArrayEquals(image, it.wallpaper)
                assertArrayEquals(share().password, it.networks.single().password)
            }
        }
        failure(BackupError.PASSWORD) { BackupCodec.decode(archive, password) }
    }

    @Test fun authenticatedFilesRejectWrongPasswordAndChangesToDataOrAuthenticationCode() {
        val file = BackupCodec.encode(BackupData(Preferences()), password)
        failure(BackupError.PASSWORD) { BackupCodec.decode(file, open) }
        failure(BackupError.PASSWORD) { BackupCodec.decode(file, "other demo!".toCharArray()) }
        val payload = firstBody(file)
        for (index in listOf(payload + 20, payload + view(file).getInt(central(file) + 20) - 1)) {
            val changed = file.clone()
            changed[index] = (file[index].toInt() xor 1).toByte()
            failure(BackupError.PASSWORD) { BackupCodec.decode(changed, password) }
        }
    }

    @Test fun rejectWeakOrMixedEncryptionAndAcceptOrdinaryAesDeflate() {
        val text = text(Preferences(backdrop = Backdrop.PHOTO))
        fun encrypted(strength: AesKeyStrength, mixed: Boolean = false): ByteArray {
            val out = ByteArrayOutputStream()
            EncryptedZip(out, password).use { zip ->
                for ((name, data) in listOf("wallpaper.png" to png(), "settings.json" to text)) {
                    zip.putNextEntry(ZipParameters().apply {
                        fileNameInZip = name
                        isEncryptFiles = !mixed || name == "settings.json"
                        compressionMethod = CompressionMethod.DEFLATE
                        if (isEncryptFiles) {
                            encryptionMethod = EncryptionMethod.AES
                            aesKeyStrength = strength
                        }
                    })
                    zip.write(data.clone())
                    zip.closeEntry()
                }
            }
            return out.toByteArray()
        }
        failure(BackupError.INVALID) { BackupCodec.requiresPassword(encrypted(AesKeyStrength.KEY_STRENGTH_128)) }
        failure(BackupError.INVALID) { BackupCodec.requiresPassword(encrypted(AesKeyStrength.KEY_STRENGTH_256, true)) }
        BackupCodec.decode(encrypted(AesKeyStrength.KEY_STRENGTH_256), password).use {
            assertArrayEquals(png(), it.wallpaper)
        }
    }

    @Test fun bothNameTablesLengthsFlagsDescriptorsAndCrcMustAgree() {
        val file = standard("settings.json" to text())
        val central = central(file)
        val body = firstBody(file)
        val changes = listOf(0, 6, 8, 14, 18, 22, 30, body + 1,
            central, central + 8, central + 10, central + 16, central + 20, central + 24,
            central + 42, central + 46, file.size - 12, file.size - 6)
        for (index in changes) {
            val modified = file.clone()
            modified[index] = (modified[index].toInt() xor 1).toByte()
            assertThrows(BackupException::class.java) { BackupCodec.decode(modified, open) }
        }
        val badCrc = file.clone()
        view(badCrc).putInt(14, 123).putInt(central + 16, 123)
        failure(BackupError.INVALID) { BackupCodec.decode(badCrc, open) }
        val streaming = standard("settings.json" to text(), streaming = true)
        streaming[central(streaming) - 1] = 3
        failure(BackupError.INVALID) { BackupCodec.requiresPassword(streaming) }
        val link = file.clone()
        view(link).putInt(central + 38, 0xa1ff0000.toInt())
        failure(BackupError.INVALID) { BackupCodec.requiresPassword(link) }
        for (broken in listOf(byteArrayOf(), file.copyOf(file.size - 1), file + 1.toByte())) {
            failure(BackupError.INVALID) { BackupCodec.decode(broken, open) }
        }
    }

    @Test fun noNestedExtraDuplicateOrMissingFiles() {
        val content = text()
        for (name in listOf("../settings.json", "/settings.json", "a\\settings.json",
                "Settings.json", "settings.json/", "wallpaper.png", "programs.json")) {
            failure(BackupError.INVALID) { BackupCodec.requiresPassword(standard(name to content)) }
        }
        val repeated = standard("settings.json" to content, "wallpaper.png" to png())
        val first = central(repeated)
        val second = first + 46 + "settings.json".length + view(repeated).getShort(first + 30)
        val local = view(repeated).getInt(second + 42)
        "settings.json".toByteArray().copyInto(repeated, local + 30)
        "settings.json".toByteArray().copyInto(repeated, second + 46)
        failure(BackupError.INVALID) { BackupCodec.requiresPassword(repeated) }
        failure(BackupError.INVALID) {
            BackupCodec.requiresPassword(standard("settings.json" to content, "wallpaper.png" to png(), "x" to png()))
        }
        failure(BackupError.INVALID) {
            BackupCodec.decode(standard("settings.json" to content, "wallpaper.png" to png()), open)
        }
    }

    @Test fun configuredSectionLimitsRoundTripWithAndWithoutEncryption() {
        val sections = SectionSettings(limits = mapOf("favorites" to 3, disk to 10, channel to 9999))
        val data = BackupData(Preferences(sections = sections))
        for (secret in listOf(open, password)) {
            val archive = BackupCodec.encode(data, secret)
            BackupCodec.decode(archive, secret).use { assertEquals(sections, it.preferences.sections) }
        }
        for (value in listOf(-1, 0, 10000)) {
            val invalid = SectionSettings(limits = mapOf(disk to value))
            failure(BackupError.INVALID) { BackupCodec.encode(BackupData(Preferences(sections = invalid)), open) }
        }
        BackupCodec.decode(standard("settings.json" to text()), open).use {
            assertTrue(it.preferences.sections.limits.isEmpty())
        }
    }

    @Test fun namedAccentsTravelSeparatelyFromTheThemeAndWallpaper() {
        for (accent in Accent.entries) {
            val prefs = Preferences(
                mode = Mode.SYSTEM, backdrop = Backdrop.CUSTOM, customRgb = 0x375983,
                showRecent = true, accent = accent,
            )
            val raw = text(prefs).decodeToString()
            val version = if (accent == Accent.DEFAULT) 4 else 5
            assertTrue(raw.contains("\"version\": $version"))
            assertEquals(version == 5, raw.contains("\"accent\": \"" + accent.name + "\""))
            BackupCodec.decode(standard("settings.json" to raw.toByteArray()), open).use {
                assertEquals(prefs, it.preferences)
            }
        }
        val custom = Preferences(mode = Mode.LIGHT, backdrop = Backdrop.PHOTO, accent = Accent.BLUE)
        val data = BackupData(custom, wallpaper = png())
        BackupCodec.decode(BackupCodec.encode(data, password), password).use {
            assertEquals(custom, it.preferences)
            assertArrayEquals(data.wallpaper, it.wallpaper)
        }
    }

    @Test fun accentMustBeExactlyOneKnownNameInVersionFiveOnly() {
        val raw = text(Preferences(accent = Accent.BLUE)).decodeToString()
        val field = "\"accent\": \"BLUE\","
        for (tampered in listOf(
            raw.replaceFirst(field, ""),
            raw.replaceFirst(field, "$field $field"),
            raw.replaceFirst("\"version\": 5", "\"version\": 4"),
            raw.replaceFirst("\"BLUE\"", "\"blue\""),
            raw.replaceFirst("\"BLUE\"", "\"#FF0000\""),
            raw.replaceFirst("\"BLUE\"", "1"),
        )) {
            assertNotEquals(raw, tampered)
            failure(BackupError.INVALID) { BackupCodec.decode(standard("settings.json" to tampered.toByteArray()), open) }
        }
    }

    @Test fun recentSettingsTravelWithoutIntroducingAHistoryField() {
        val settings = SectionSettings(
            order = listOf(RECENT_SECTION, "favorites", disk),
            views = mapOf(RECENT_SECTION to SectionView.COMPACT),
            limits = mapOf(RECENT_SECTION to 7),
            thumbnails = setOf(RECENT_SECTION),
        )
        val p = Preferences(showRecent = true, rememberRecent = false, sections = settings)
        val raw = text(p).decodeToString()
        assertTrue(raw.contains("\"version\": 4"))
        assertTrue(raw.contains("\"showRecent\": true"))
        assertTrue(raw.contains("\"rememberRecent\": false"))
        for (secret in listOf(open, password)) {
            BackupCodec.decode(BackupCodec.encode(BackupData(p), secret), secret).use { decoded ->
                val mapped = mapProfile(decoded, emptyMap(), emptySet(), setOf(disk), 0)
                assertEquals(p, mapped.preferences)
            }
        }
        for (item in listOf(
            Preferences(showRecent = true), Preferences(rememberRecent = false),
            Preferences(sections = SectionSettings(order = settings.order)),
            Preferences(sections = SectionSettings(views = settings.views)),
            Preferences(sections = SectionSettings(thumbnails = settings.thumbnails)),
            Preferences(sections = SectionSettings(limits = settings.limits)),
        )) assertTrue(text(item).decodeToString().contains("\"version\": 4"))
        val flags = "\"showRecent\": true,"
        for (tampered in listOf(
            raw.replaceFirst("\"version\": 4", "\"version\": 3"),
            raw.replaceFirst(flags, ""),
            raw.replaceFirst("\"rememberRecent\": false", "\"rememberRecent\": 0"),
            raw.replaceFirst(flags, "$flags \"history\": [],"),
            raw.replaceFirst(flags, "$flags $flags"),
            raw.replaceFirst("\"version\": 4", "\"version\": 3").replaceFirst(flags, "")
                .replaceFirst("\"rememberRecent\": false,", ""),
        )) {
            assertNotEquals(raw, tampered)
            failure(BackupError.INVALID) { BackupCodec.decode(standard("settings.json" to tampered.toByteArray()), open) }
        }
    }

    @Test fun mixedLinksAndHiddenOriginalsUseVersionThreeWithoutPathsOrLaunchUris() {
        val film = Entry("Private folder/Movie.mkv", "Movie", Kind.VIDEO, size = 7)
        val drive = Volume(disk, "USB", VolumeStatus.READY, listOf(film))
        val file = requireNotNull(Favorites.entry(drive, film))
        val card = ChannelCard("$row:card:6", "Test", "org.example.demo", "demo://clip?t=private")
        val link = requireNotNull(Favorites.card(row, card, "Demo"))
        val prefs = Preferences(favorites = listOf(component), channels = setOf(row),
            hiddenApps = mapOf(component to "Demo")).toggleFavorite(file).toggleFavorite(link).hide(file).hide(link)
        val raw = text(prefs).decodeToString()
        assertTrue(raw.contains("\"version\": 3"))
        assertFalse(raw.contains("Private folder"))
        assertFalse(raw.contains("demo://"))
        assertFalse(raw.contains("private"))
        for (key in listOf(open, password)) {
            val archive = BackupCodec.encode(BackupData(prefs, channelNames = mapOf(row to "Demo")), key)
            BackupCodec.decode(archive, key).use { decoded ->
                assertEquals(prefs, decoded.preferences)
                val next = "channel:org.example.demo:row:44"
                val current = card.copy(key = "$next:card:2")
                val feeds = listOf(AppChannel(next, "Demo", listOf(current)))
                val mapped = mapProfile(decoded, mapOf(next to "Demo"), setOf(component), setOf(disk), 0)
                assertEquals(0, mapped.summary.missingApps)
                assertEquals(0, mapped.summary.missingDrives)
                val items = Favorites.resolve(mapped.preferences, emptyList(), listOf(drive), feeds)
                assertSame(current, items.last().card)
                assertTrue(Favorites.visibleChannels(feeds, mapped.preferences).single().cards.isEmpty())
                val stale = mapProfile(decoded, mapOf(row to "Other"), setOf(component), emptySet(), 0)
                assertEquals(1, stale.summary.missingDrives)
                val recycled = listOf(AppChannel(row, "Other", listOf(card)))
                assertFalse(Favorites.resolve(stale.preferences, emptyList(), listOf(drive), recycled).last().available)
            }
        }
        for (tampered in listOf(
            raw.replaceFirst("\"version\": 3", "\"version\": 2"),
            raw.replaceFirst(file.id, "fav:" + "A".repeat(43)),
            raw.replaceFirst("\"Movie\"", "\"https://example.org/secret\""),
            raw.replaceFirst(file.target, "/private/path"),
            raw.replaceFirst("\"route\": []", "\"route\": [\"..\"]"),
        )) {
            assertNotEquals(raw, tampered)
            failure(BackupError.INVALID) { BackupCodec.decode(standard("settings.json" to tampered.toByteArray()), open) }
        }
    }

    @Test fun zipLimitsApplyToDeclaredAndActualInflatedBytes() {
        val oversized = standard("settings.json" to ByteArray(4 * 1024 * 1024 + 1))
        failure(BackupError.TOO_LARGE) { BackupCodec.requiresPassword(oversized) }
        val archive = view(oversized)
        archive.putInt(22, 64).putInt(central(oversized) + 24, 64)
        failure(BackupError.INVALID) { BackupCodec.decode(oversized, open) }
        failure(BackupError.TOO_LARGE) { BackupCodec.requiresPassword(ByteArray(BackupCodec.MAX_BYTES + 1)) }
    }

    @Test fun jsonIsStrictVersionedAndTypedEvenWhenRepackedWithCorrectCrc() {
        val source = text().decodeToString()
        fun changed(before: String, after: String): ByteArray {
            require(before in source)
            return standard("settings.json" to source.replaceFirst(before, after).toByteArray())
        }
        failure(BackupError.UNSUPPORTED) { BackupCodec.decode(changed("\"version\": 1", "\"version\": 6"), open) }
        failure(BackupError.INVALID) { BackupCodec.decode(changed("\"version\": 1", "\"version\": 5"), open) }
        failure(BackupError.INVALID) { BackupCodec.decode(changed("\"version\": 1", "\"version\": 4"), open) }
        failure(BackupError.INVALID) { BackupCodec.decode(changed("\"version\": 1", "\"version\": 3"), open) }
        failure(BackupError.INVALID) { BackupCodec.decode(changed("\"version\": 1", "\"version\": 2"), open) }
        for (broken in listOf(
            changed("{", "{\"unknown\":0,"),
            changed("{", "{\"version\":1,"),
            changed("{", "{/*no comments*/"),
            changed("\"version\": 1", "\"version\": \"1\""),
            changed("\"version\": 1", "\"version\": 1.0"),
            changed("\"grid\": false", "\"grid\": \"false\""),
            changed("\"scale\": 0", "\"scale\": -1"),
            changed("\"favorites\": []", "\"favorites\": [\"intent://x\"]"),
            changed("\"language\": \"\"", "\"language\": null"),
            changed("\"types\":", "\"typos\":"),
            changed("\"customRgb\":", "\"customRgb\": 999999999999999999999, \"extra\":"),
            standard("settings.json" to (source + "{}").toByteArray()),
            standard("settings.json" to (text() + 0xff.toByte())),
        )) failure(BackupError.INVALID) { BackupCodec.decode(broken, open) }
    }

    @Test fun emptyOrValidPasswordOnlyNeverSilentlyDowngradeToPlaintext() {
        assertTrue(BackupCodec.validPassword(open))
        for (value in listOf("1234567", "123456🔒", " ".repeat(9), "x".repeat(257),
                "abcdefgh\n", "a\u0000bcdefgh", "abcdefg\uD800", "abcdefg\uDC00")) {
            assertFalse(BackupCodec.validPassword(value.toCharArray()))
            failure(BackupError.PASSWORD) { BackupCodec.encode(BackupData(Preferences()), value.toCharArray()) }
        }
        assertTrue(BackupCodec.validPassword("1234567🔒".toCharArray()))
        assertTrue(BackupCodec.validPassword("x".repeat(256).toCharArray()))
    }

    @Test fun onlyTypedPreferencesAndKnownSectionsArePortable() {
        val p = Preferences()
        for (invalid in listOf(
            p.copy(scale = -1), p.copy(scale = 3), p.copy(customRgb = 0x1000000), p.copy(language = "de"),
            p.copy(types = setOf(Kind.FOLDER)), p.copy(backdrop = Backdrop.PHOTO),
            p.copy(favorites = listOf(component, component)), p.copy(favorites = listOf("intent://x#Intent;end")),
            p.copy(shortcuts = mapOf(4 to component)), p.copy(shortcuts = mapOf(131 to "file:///test")),
            p.copy(hiddenVolumes = setOf("usb:/storage/../../data")),
            p.copy(channels = setOf("channel:org.example:row:0")),
            p.copy(channels = setOf("channel:org.example:provider:%FF")),
            p.copy(channels = setOf("$row:card:123")),
            p.copy(sections = SectionSettings(order = listOf("smb:../bad"))),
            p.copy(sections = SectionSettings(order = listOf(disk, disk))),
            p.copy(sections = SectionSettings(thumbnails = setOf("favorites"))),
        )) failure(BackupError.INVALID) { BackupCodec.encode(BackupData(invalid), password) }
        failure(BackupError.INVALID) {
            BackupCodec.encode(BackupData(p, channelNames = mapOf(row to "Demo")), password)
        }
    }

    @Test fun aProviderTitleWithAUrlDoesNotBlockExportOrRelaxImport() {
        val rows = ChannelRows { "Example" }
        rows.channel(10, "org.example.app", "TYPE_PREVIEW", "Learn at https://example.invalid", "news")
        val feed = rows.result().single()
        val p = Preferences(channels = setOf(feed.key), accent = Accent.INDIGO)
        val names = mapOf(feed.key to feed.title)
        val data = BackupData(p, channelNames = exportChannelNames(p, names))
        val zip = BackupCodec.encode(data, open)
        BackupCodec.decode(zip, open).use {
            assertEquals(p, it.preferences)
            assertTrue(it.channelNames.isEmpty())
        }
        for (caption in listOf("News?token=sample", "Guide access_token=sample", "Bearer example")) {
            assertTrue(exportChannelNames(p, mapOf(feed.key to caption)).isEmpty())
        }
        // A supplied archive cannot use this omission rule to bypass label validation.
        val raw = text(p).decodeToString()
        val edited = raw.replace("\"channelNames\": {}", "\"channelNames\": {\"${feed.key}\": \"${feed.title}\"}")
        assertNotEquals(raw, edited)
        failure(BackupError.INVALID) { BackupCodec.decode(standard("settings.json" to edited.toByteArray()), open) }
    }

    @Test fun anUnselectedNamesakeMakesANumericChannelAmbiguousAtExport() {
        val otherRow = "channel:org.example.demo:row:42"
        val uniqueRow = "channel:org.example.demo:row:66"
        val otherPublisher = "channel:org.example.other:row:42"
        val p = Preferences(channels = setOf(row, channel, uniqueRow))
        val available = mapOf(row to "News", otherRow to "News", channel to "World",
            uniqueRow to "Sport", otherPublisher to "Sport")
        val titles = exportChannelNames(p, available)
        assertEquals(mapOf(channel to "World", uniqueRow to "Sport"), titles)
        val zip = BackupCodec.encode(BackupData(p, channelNames = titles), open)
        BackupCodec.decode(zip, open).use {
            val mapped = mapProfile(it, available - row, emptySet(), emptySet(), 0)
            assertEquals(1, mapped.summary.missingChannels)
            assertEquals(setOf(channel, uniqueRow), mapped.preferences.channels)
        }
    }

    @Test fun playlistIntervalsRoundTripAsHoursIncludingManualRefresh() {
        for (interval in IptvInterval.entries) {
            val settings = BackupData(Preferences(), playlists = listOf(playlist(interval = interval.hours)))
            val zip = settings.use { BackupCodec.encode(it, open) }
            BackupCodec.decode(zip, open).use {
                assertEquals(interval.hours, it.playlists.single().intervalHours)
            }
        }
    }

    @Test fun onlyValidManualSourcesCanBeRestored() {
        val p = Preferences()
        for (bad in listOf(
            BackupData(p, listOf(share(id = "../../foo"))),
            BackupData(p, listOf(share(), share())),
            BackupData(p, listOf(share(address = "smb://user@nas.example/video"))),
            BackupData(p, listOf(share(address = "smb://nas.example/video/../other"))),
            BackupData(p, listOf(share(guest = true))),
            BackupData(p, playlists = listOf(playlist(interval = -1))),
            BackupData(p, playlists = listOf(playlist(interval = 2))),
            BackupData(p, playlists = listOf(playlist("file:///data/example"))),
            BackupData(p, playlists = listOf(playlist("https://user:pass@tv.example.org/list"))),
            BackupData(p, playlists = listOf(playlist("http://127.0.0.1/"))),
            BackupData(p, playlists = listOf(playlist(), playlist())),
        )) bad.use { failure(BackupError.INVALID) { BackupCodec.encode(it, password) } }
    }

    @Test fun wallpaperMustBeBoundedPngWithCompleteChunksAndNoTrailingData() {
        val p = Preferences(backdrop = Backdrop.PHOTO)
        val corrupt = png().also { it[19] = 2 }
        for (image in listOf(byteArrayOf(), byteArrayOf(1, 2), corrupt, png(1921), png() + 0.toByte())) {
            failure(BackupError.INVALID) { BackupCodec.encode(BackupData(p, wallpaper = image), password) }
        }
        failure(BackupError.INVALID) { BackupCodec.encode(BackupData(Preferences(), wallpaper = png()), password) }
        failure(BackupError.TOO_LARGE) {
            BackupCodec.encode(BackupData(p, wallpaper = ByteArray(BackupCodec.MAX_WALLPAPER_BYTES + 1)), password)
        }
    }

    private fun text(preferences: Preferences = Preferences()): ByteArray {
        val file = BackupCodec.encode(BackupData(preferences,
            wallpaper = if (preferences.backdrop == Backdrop.PHOTO) png() else null), open)
        return ZipInputStream(ByteArrayInputStream(file)).use { zip ->
            assertEquals("settings.json", zip.nextEntry.name)
            zip.readBytes()
        }
    }

    // Standard Java ZIP, with known sizes (as in Python zipfile) or data descriptors.
    private fun standard(vararg items: Pair<String, ByteArray>, streaming: Boolean = false): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, contents) in items) {
                val entry = ZipEntry(name)
                entry.method = ZipEntry.DEFLATED
                if (!streaming) {
                    val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
                    try {
                        val raw = ByteArrayOutputStream()
                        DeflaterOutputStream(raw, deflater).use { it.write(contents) }
                        entry.size = contents.size.toLong()
                        entry.compressedSize = raw.size().toLong()
                        entry.crc = CRC32().apply { update(contents) }.value
                    } finally {
                        deflater.end()
                    }
                }
                zip.putNextEntry(entry)
                zip.write(contents)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun png(width: Int = 1): ByteArray {
        val output = ByteArrayOutputStream()
        val stream = DataOutputStream(output)
        stream.writeLong(0x89504E470D0A1A0AuL.toLong())
        fun chunk(name: String, data: ByteArray) {
            val payload = name.toByteArray() + data
            stream.writeInt(data.size)
            stream.write(payload)
            stream.writeInt(CRC32().apply { update(payload) }.value.toInt())
        }
        chunk("IHDR", ByteBuffer.allocate(13).putInt(width).putInt(1).put(8).put(6).array())
        val pixel = ByteArrayOutputStream()
        DeflaterOutputStream(pixel).use { it.write(ByteArray(5)) }
        chunk("IDAT", pixel.toByteArray())
        chunk("IEND", byteArrayOf())
        return output.toByteArray()
    }
}
