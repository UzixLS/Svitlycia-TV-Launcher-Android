package org.quiettv.launcher.backup

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.google.gson.stream.JsonWriter
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.ProviderException
import java.util.zip.CRC32
import net.lingala.zip4j.io.inputstream.ZipInputStream
import net.lingala.zip4j.io.outputstream.ZipOutputStream
import net.lingala.zip4j.model.FileHeader
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.AesVersion
import net.lingala.zip4j.model.enums.CompressionMethod
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.quiettv.launcher.channels.ChannelLink
import org.quiettv.launcher.channels.validPackage
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.favorites.*
import org.quiettv.launcher.iptv.IptvCatalog
import org.quiettv.launcher.iptv.IptvInterval
import org.quiettv.launcher.iptv.IptvPolicy
import org.quiettv.launcher.network.NetworkOptions
import org.quiettv.launcher.prefs.Accent
import org.quiettv.launcher.prefs.Backdrop
import org.quiettv.launcher.prefs.FAVORITES_SECTION
import org.quiettv.launcher.prefs.RECENT_SECTION
import org.quiettv.launcher.prefs.Mode
import org.quiettv.launcher.prefs.Preferences
import org.quiettv.launcher.prefs.MAX_SECTION_LIMIT
import org.quiettv.launcher.prefs.SectionSettings
import org.quiettv.launcher.prefs.SectionView
import org.quiettv.launcher.prefs.ShortcutGroup
import org.quiettv.launcher.smb.remote

internal class BackupNetwork(val options: NetworkOptions, val password: CharArray) {
    override fun toString() = "BackupNetwork"
}

internal class BackupPlaylist(
    val id: String,
    val label: String,
    val url: String,
    val intervalHours: Int,
    val hideUnavailable: Boolean,
) {
    override fun toString() = "BackupPlaylist"
}

/** Owns the mutable secrets and the PNG. The caller separately owns the file password. */
internal class BackupData(
    val preferences: Preferences,
    val networks: List<BackupNetwork> = emptyList(),
    val playlists: List<BackupPlaylist> = emptyList(),
    val wallpaper: ByteArray? = null,
    val channelNames: Map<String, String> = emptyMap(),
) : Closeable {
    override fun close() {
        networks.forEach { it.password.fill('\u0000') }
        wallpaper?.fill(0)
    }

    override fun toString() = "BackupData"
}

internal enum class BackupError { PASSWORD, INVALID, UNSUPPORTED, TOO_LARGE, CRYPTO }
internal class BackupException(val reason: BackupError) : IOException(reason.name)

private fun fail(reason: BackupError): Nothing = throw BackupException(reason)

private const val SETTINGS = "settings.json"
private const val IMAGE = "wallpaper.png"
private const val BASE_VERSION = 1
private const val LIMITS_VERSION = 2
private const val LINKS_VERSION = 3
private const val RECENT_VERSION = 4
private const val ACCENT_VERSION = 5

private val Preferences.usesRecentSettings: Boolean
    get() = showRecent || !rememberRecent || RECENT_SECTION in sections.order ||
        RECENT_SECTION in sections.views || RECENT_SECTION in sections.thumbnails || RECENT_SECTION in sections.limits
private const val MAX_JSON = 4 * 1024 * 1024

/** Blocking in-memory ZIP. Only a deliberately empty password selects unencrypted output. */
internal object BackupCodec {
    const val MIN_PASSWORD = 8
    const val MAX_PASSWORD = 256
    const val MAX_BYTES = 16 * 1024 * 1024
    const val MAX_WALLPAPER_BYTES = 12 * 1024 * 1024

    fun validPassword(password: CharArray): Boolean = password.isEmpty() ||
        password.size in MIN_PASSWORD..MAX_PASSWORD && validSecret(password) &&
        password.any { !it.isWhitespace() } && Character.codePointCount(password, 0, password.size) >= MIN_PASSWORD

    fun requiresPassword(bytes: ByteArray): Boolean = guarded { Directory(bytes).entries.first().encrypted }

    fun encode(data: BackupData, password: CharArray): ByteArray = guarded {
        if (!validPassword(password)) fail(BackupError.PASSWORD)
        val imageSize = bounded(data.wallpaper?.size ?: 0, MAX_WALLPAPER_BYTES)
        validate(data)
        val settings = json(data)
        try {
            val capacity = bounded(settings.size + imageSize, MAX_BYTES)
            val out = LimitedOutput(MAX_BYTES, minOf(MAX_BYTES, capacity + 512))
            val encrypted = password.isNotEmpty()
            try {
                ZipOutputStream(out, password).use { zip ->
                    zip.entry(SETTINGS, settings, encrypted)
                    data.wallpaper?.let { zip.entry(IMAGE, it, encrypted) }
                }
                out.toByteArray().also { if (requiresPassword(it) != encrypted) fail(BackupError.CRYPTO) }
            } finally {
                out.clear()
            }
        } finally {
            settings.fill(0)
        }
    }

    private fun ZipOutputStream.entry(name: String, data: ByteArray, encrypted: Boolean) {
        putNextEntry(ZipParameters().apply {
            fileNameInZip = name
            // JDK streaming readers only support data descriptors on DEFLATE entries.
            compressionMethod = if (encrypted) CompressionMethod.STORE else CompressionMethod.DEFLATE
            if (encrypted) entrySize = data.size.toLong()
            isWriteExtendedLocalFileHeader = true
            isEncryptFiles = encrypted
            if (encrypted) {
                encryptionMethod = EncryptionMethod.AES
                aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256
                aesVersion = AesVersion.TWO
            }
        })
        // Zip4j may encrypt the supplied buffer in place. Never mutate the caller's image.
        val block = ByteArray(16384)
        try {
            var offset = 0
            while (offset < data.size) {
                val count = minOf(block.size, data.size - offset)
                data.copyInto(block, 0, offset, offset + count)
                write(block, 0, count)
                offset += count
            }
            closeEntry()
        } finally {
            block.fill(0)
        }
    }

    fun decode(bytes: ByteArray, password: CharArray): BackupData = guarded {
        val entries = Directory(bytes).entries
        if (!validPassword(password) || entries.first().encrypted != password.isNotEmpty()) fail(BackupError.PASSWORD)
        var settings: ByteArray? = null
        var image: ByteArray? = null
        var success = false
        try {
            for (file in entries) {
                val clear = file.unpack(bytes, password)
                if (file.name == SETTINGS) settings = clear else image = clear
            }
            val decoded = readJson(requireNotNull(settings), image)
            success = true
            decoded
        } finally {
            settings?.fill(0)
            if (!success) image?.fill(0)
        }
    }

    // Do not forward exceptions from ZIP, URI or JSON parsers: they may quote a field value.
    private inline fun <T> guarded(block: () -> T): T = try {
        block()
    } catch (e: BackupException) {
        throw e
    } catch (_: ProviderException) {
        fail(BackupError.CRYPTO)
    } catch (_: IOException) {
        fail(BackupError.INVALID)
    } catch (_: RuntimeException) {
        fail(BackupError.INVALID)
    }
}

private class LimitedOutput(private val limit: Int, initial: Int) : ByteArrayOutputStream(initial) {
    override fun write(b: Int) {
        if (count >= limit) fail(BackupError.TOO_LARGE)
        super.write(b)
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        if (len > limit - count) fail(BackupError.TOO_LARGE)
        super.write(b, off, len)
    }

    fun clear() { buf.fill(0) }
}

/** One previously verified local record. Zip4j independently checks CRC and the WinZip authentication code at EOF. */
private class Record(
    val name: String, val offset: Int, val dataEnd: Int, val end: Int,
    val length: Int, val compressed: Int, val crc: Long, val aes: Int,
) {
    val encrypted get() = aes != 0

    fun unpack(bytes: ByteArray, password: CharArray): ByteArray {
        val source = ByteArrayInputStream(bytes, offset, dataEnd - offset)
        val expected = FileHeader().apply {
            setFileName(name)
            setEncrypted(this@Record.encrypted)
            setCompressedSize(compressed.toLong())
            setUncompressedSize(length.toLong())
            setCrc(this@Record.crc)
        }
        val output = ByteArray(length)
        var success = false
        try {
            ZipInputStream(source, password).use { zip ->
                // Supply the checked central sizes even for streamed ZIPs with data descriptors.
                val entry = requireNotNull(zip.getNextEntry(expected, false))
                require(entry.fileName == name && entry.isEncrypted == encrypted && !entry.isDirectory)
                var n = 0
                val scratch = ByteArray(16384)
                try {
                    while (true) {
                        val count = zip.read(scratch)
                        if (count < 0) break
                        require(count > 0 && count <= length - n)
                        scratch.copyInto(output, n, 0, count)
                        n += count
                    }
                } finally {
                    scratch.fill(0)
                }
                require(n == length && source.available() == 0)
            }
            if (aes != 2) require(CRC32().apply { update(output) }.value == crc)
            success = true
            return output
        } catch (_: IOException) {
            fail(if (encrypted) BackupError.PASSWORD else BackupError.INVALID)
        } finally {
            if (!success) output.fill(0)
        }
    }
}

/**
 * Accept a small, single-disk ZIP32, without extracting anything to a path. Check both name
 * tables, flags, lengths, extra fields and descriptors before handing a bounded slice to Zip4j.
 */
private class Directory(private val bytes: ByteArray) {
    private val zip = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    private fun word(at: Int) = zip.getShort(at).toInt() and 0xffff
    private fun int(at: Int) = zip.getInt(at)
    private fun crc(at: Int) = int(at).toLong() and 0xffffffffL
    val entries: List<Record>

    init {
        bounded(bytes.size, BackupCodec.MAX_BYTES)
        val end = bytes.size - 22
        require(end >= 0 && int(end) == 0x06054b50 && word(end + 20) == 0 && int(end + 4) == 0)
        val count = word(end + 10)
        require(count in 1..2 && word(end + 8) == count)
        val central = int(end + 16)
        require(central in 1 until end && int(end + 12) == end - central)
        val items = mutableListOf<Record>()
        var cursor = central
        repeat(count) {
            require(cursor <= end - 46 && int(cursor) == 0x02014b50)
            require(word(cursor + 32) == 0 && word(cursor + 34) == 0)
            val attrs = int(cursor + 38)
            require(attrs and 0x418 == 0 && (attrs ushr 28 == 0 || attrs ushr 28 == 8))
            val n = word(cursor + 28)
            val extra = word(cursor + 30)
            require(cursor + 46 + n + extra <= end)
            items += record(cursor, central, n, extra)
            cursor += 46 + n + extra
        }
        require(cursor == end && items.map { it.name }.toSet().size == count && items.any { it.name == SETTINGS })
        entries = items.sortedBy { it.offset }
        var previous = 0
        for (item in entries) {
            require(item.encrypted == entries.first().encrypted && item.offset == previous)
            previous = item.end
        }
        require(previous == central)
    }

    private fun record(c: Int, central: Int, n: Int, extra: Int): Record {
        require(n == SETTINGS.length || n == IMAGE.length)
        val name = String(bytes, c + 46, n, Charsets.US_ASCII)
        require(name == SETTINGS || name == IMAGE)
        val flags = word(c + 8)
        require(flags and 0x080f == flags)
        val stream = flags and 8 != 0
        val encrypted = flags and 1 != 0
        val method = word(c + 10)
        require(encrypted == (method == 99))
        val code = extras(c + 46 + n, extra, encrypted, method)
        val aes = code ushr 16
        val compression = code and 0xffff
        val checksum = crc(c + 16)
        if (aes == 2) require(checksum == 0L)
        val packed = int(c + 20)
        val length = bounded(int(c + 24), if (name == SETTINGS) MAX_JSON else BackupCodec.MAX_WALLPAPER_BYTES)
        val overhead = if (encrypted) 28 else 0
        require(length > 0 && packed in (overhead + 1)..central)
        if (compression == 0) require(packed == length + overhead)

        val local = int(c + 42)
        require(local >= 0 && local <= central - 30 && int(local) == 0x04034b50)
        require(word(local + 4) == word(c + 6) && word(local + 6) == flags && word(local + 8) == method)
        require(word(local + 26) == n)
        val extraLength = word(local + 28)
        val data = local + 30 + n + extraLength
        require(data <= central - packed && String(bytes, local + 30, n, Charsets.US_ASCII) == name)
        require(extras(local + 30 + n, extraLength, encrypted, method) == code)
        fun matches(value: Int, expected: Int) = value == expected || stream && value == 0
        require(matches(int(local + 14), checksum.toInt()) && matches(int(local + 18), packed) &&
            matches(int(local + 22), length))
        val dataEnd = data + packed
        var end = dataEnd
        if (stream) {
            if (int(end) == 0x08074b50) end += 4
            require(end <= central - 12 && crc(end) == checksum && int(end + 4) == packed && int(end + 8) == length)
            end += 12
        }
        return Record(name, local, dataEnd, end, length, packed, checksum, aes)
    }

    private fun extras(start: Int, size: Int, encrypted: Boolean, method: Int): Int {
        require(size <= 1024)
        var pos = start
        val end = start + size
        var aes = 0
        var compression = method
        val seen = hashSetOf<Int>()
        while (pos < end) {
            require(pos <= end - 4)
            val tag = word(pos)
            val length = word(pos + 2)
            pos += 4
            require(seen.add(tag) && length <= end - pos)
            when (tag) {
                0x9901 -> {
                    require(encrypted && length == 7 && word(pos + 2) == 0x4541 && bytes[pos + 4].toInt() == 3)
                    aes = word(pos)
                    require(aes == 1 || aes == 2)
                    compression = word(pos + 5)
                }
                // File times and UNIX ownership only. No ZIP64, alternate path, link or encryption fields.
                0x000a, 0x5455, 0x7875 -> Unit
                else -> fail(BackupError.INVALID)
            }
            pos += length
        }
        require(encrypted == (aes != 0) && (compression == 0 || compression == 8))
        return (aes shl 16) or compression
    }
}

private const val PROFILES = 64
private const val FAVORITES = 512
private const val SHORTCUTS = 44
private const val DISKS = 256
private const val SECTIONS = 1024
private const val CHANNELS = 512
private const val SECTION_KEY = 4900 // URL-encoded 512 UTF-16 units, owner package and prefix
private const val COMPONENT = 255 + 1 + 512
private const val USB_KEY = 4 + 9 + 255

private fun bounded(value: Int, max: Int): Int {
    require(value >= 0)
    if (value > max) fail(BackupError.TOO_LARGE)
    return value
}

private fun json(data: BackupData): ByteArray {
    val output = LimitedOutput(MAX_JSON, 4096)
    return try {
        JsonWriter(OutputStreamWriter(output, Charsets.UTF_8.newEncoder())).use { w ->
            w.setFormattingStyle(com.google.gson.FormattingStyle.PRETTY)
            fun strings(name: String, items: Iterable<String>) {
                w.name(name).beginArray()
                for (value in items) w.value(value)
                w.endArray()
            }
            fun links(name: String, values: Map<String, FavoriteLink>) {
                w.name(name).beginObject()
                for ((id, link) in values) {
                    w.name(id).beginObject()
                    w.name("kind").value(link.kind.name)
                    w.name("title").value(link.title)
                    w.name("sourceTitle").value(link.sourceTitle)
                    w.name("source").value(link.source)
                    w.name("sourceToken").value(link.sourceToken)
                    w.name("target").value(link.target)
                    strings("route", link.route)
                    w.endObject()
                }
                w.endObject()
            }
            val p = data.preferences
            w.beginObject()
            // Write the earliest schema able to express the user's current settings.
            val version = when {
                p.accent != Accent.DEFAULT -> ACCENT_VERSION
                p.usesRecentSettings -> RECENT_VERSION
                p.favoriteLinks.isNotEmpty() || p.hidden.isNotEmpty() || p.hiddenApps.isNotEmpty() -> LINKS_VERSION
                p.sections.limits.isNotEmpty() -> LIMITS_VERSION
                else -> BASE_VERSION
            }
            w.name("version").value(version.toLong())
            w.name("preferences").beginObject()
            strings("favorites", p.favorites)
            if (version >= RECENT_VERSION) {
                w.name("showRecent").value(p.showRecent)
                w.name("rememberRecent").value(p.rememberRecent)
            }
            if (version >= LINKS_VERSION) {
                w.name("links").beginObject()
                links("favoriteLinks", p.favoriteLinks)
                links("hidden", p.hidden)
                w.name("hiddenApps").beginObject()
                for ((component, title) in p.hiddenApps) w.name(component).value(title)
                w.endObject()
                w.endObject()
            }
            strings("hiddenVolumes", p.hiddenVolumes)
            strings("types", p.types.map { it.name })
            w.name("grid").value(p.grid)
            w.name("remote").value(p.remote)
            w.name("mode").value(p.mode.name)
            if (version >= ACCENT_VERSION) w.name("accent").value(p.accent.name)
            w.name("backdrop").value(p.backdrop.name)
            w.name("language").value(p.language)
            w.name("scale").value(p.scale.toLong())
            w.name("customRgb").value(p.customRgb.toLong())
            w.name("shortcuts").beginObject()
            for ((code, component) in p.shortcuts) w.name(code.toString()).value(component)
            w.endObject()
            w.name("sections").beginObject()
            strings("order", p.sections.order)
            w.name("views").beginObject()
            for ((id, view) in p.sections.views) w.name(id).value(view.name)
            w.endObject()
            strings("thumbnails", p.sections.thumbnails)
            if (version >= LIMITS_VERSION) {
                w.name("limits").beginObject()
                for ((id, count) in p.sections.limits) w.name(id).value(count.toLong())
                w.endObject()
            }
            w.endObject()
            strings("channels", p.channels)
            w.endObject()
            w.name("channelNames").beginObject()
            for ((id, title) in data.channelNames) w.name(id).value(title)
            w.endObject()
            w.name("networks").beginArray()
            for (record in data.networks) {
                val options = record.options
                w.beginObject()
                w.name("id").value(options.id)
                w.name("label").value(options.label)
                w.name("address").value(options.address)
                w.name("login").value(options.login)
                w.name("guest").value(options.guest)
                w.name("password").value(String(record.password))
                w.endObject()
            }
            w.endArray()
            w.name("playlists").beginArray()
            for (playlist in data.playlists) {
                w.beginObject()
                w.name("id").value(playlist.id)
                w.name("label").value(playlist.label)
                w.name("url").value(playlist.url)
                w.name("intervalHours").value(playlist.intervalHours.toLong())
                w.name("hideUnavailable").value(playlist.hideUnavailable)
                w.endObject()
            }
            w.endArray()
            w.endObject()
        }
        output.toByteArray()
    } finally {
        output.clear()
    }
}

private fun readJson(bytes: ByteArray, image: ByteArray?): BackupData {
    val input = InputStreamReader(ByteArrayInputStream(bytes), Charsets.UTF_8.newDecoder())
    return JsonReader(input).use {
        it.setStrictness(Strictness.STRICT)
        SettingsReader(it).read(image)
    }
}

/** Fixed-depth, streaming schema. Every field is required once and has an exact JSON type. */
private class SettingsReader(private val r: JsonReader) {
    private fun text(max: Int): String {
        require(r.peek() == JsonToken.STRING)
        return r.nextString().also { bounded(it.length, max) }
    }

    private fun bool(): Boolean {
        require(r.peek() == JsonToken.BOOLEAN)
        return r.nextBoolean()
    }

    private fun integer(): Int {
        require(r.peek() == JsonToken.NUMBER)
        val token = r.nextString()
        return token.toInt().also { require(it.toString() == token) }
    }

    private fun fields(keys: String, optional: String? = null, read: (String) -> Unit) {
        val expected = keys.split(' ').toMutableSet()
        r.beginObject()
        while (r.hasNext()) {
            val name = r.nextName()
            require(expected.remove(name))
            read(name)
        }
        r.endObject()
        if (optional != null) expected.removeAll(optional.split(' ').toSet())
        require(expected.isEmpty())
    }

    private fun array(max: Int, read: () -> Unit) {
        r.beginArray()
        var count = 0
        while (r.hasNext()) {
            bounded(++count, max)
            read()
        }
        r.endArray()
    }

    private fun strings(max: Int, length: Int): Set<String> = buildSet {
        array(max) { require(add(text(length))) }
    }

    private fun <T : Any> map(max: Int, keyLength: Int, read: () -> T): Map<String, T> = buildMap {
        r.beginObject()
        while (r.hasNext()) {
            bounded(size + 1, max)
            val key = r.nextName()
            bounded(key.length, keyLength)
            require(!containsKey(key))
            put(key, read())
        }
        r.endObject()
    }

    private var hasLinks = false
    private var hasShowRecent = false
    private var hasRememberRecent = false
    private var hasAccent = false

    private fun link(): FavoriteLink {
        var kind = FavoriteKind.APP
        var title = ""
        var section = ""
        var source = ""
        var token = ""
        var target = ""
        var route = emptyList<String>()
        fields("kind title sourceTitle source sourceToken target route") {
            when (it) {
                "kind" -> kind = FavoriteKind.valueOf(text(16))
                "title" -> title = text(MAX_LABEL)
                "sourceTitle" -> section = text(MAX_SOURCE_LABEL)
                "source" -> source = text(48)
                "sourceToken" -> token = text(43)
                "target" -> target = text(43)
                "route" -> route = strings(MAX_ROUTE, 43).toList()
            }
        }
        return FavoriteLink(kind, title, section, source, token, target, route)
    }

    private fun links(profile: Preferences): Preferences {
        hasLinks = true
        var p = profile
        fields("favoriteLinks hidden hiddenApps") {
            p = when (it) {
                "favoriteLinks" -> p.copy(favoriteLinks = map(MAX_LINKS, 47, ::link))
                "hidden" -> p.copy(hidden = map(MAX_LINKS, 47, ::link))
                "hiddenApps" -> p.copy(hiddenApps = map(MAX_LINKS, COMPONENT) { text(MAX_LABEL) })
                else -> fail(BackupError.INVALID)
            }
        }
        return p
    }

    private fun preferences(): Preferences {
        var p = Preferences()
        fields("favorites hiddenVolumes types grid remote mode backdrop language scale customRgb shortcuts sections channels links showRecent rememberRecent accent",
            optional = "links showRecent rememberRecent accent") {
            p = when (it) {
                "favorites" -> p.copy(favorites = strings(FAVORITES, COMPONENT).toList())
                "showRecent" -> {
                    hasShowRecent = true
                    p.copy(showRecent = bool())
                }
                "rememberRecent" -> {
                    hasRememberRecent = true
                    p.copy(rememberRecent = bool())
                }
                "links" -> links(p)
                "hiddenVolumes" -> p.copy(hiddenVolumes = strings(DISKS, USB_KEY))
                "types" -> p.copy(types = strings(4, 16).mapTo(linkedSetOf(), Kind::valueOf))
                "grid" -> p.copy(grid = bool())
                "remote" -> p.copy(remote = bool())
                "mode" -> p.copy(mode = Mode.valueOf(text(16)))
                "accent" -> {
                    hasAccent = true
                    p.copy(accent = Accent.valueOf(text(16)))
                }
                "backdrop" -> p.copy(backdrop = Backdrop.valueOf(text(16)))
                "language" -> p.copy(language = text(2))
                "scale" -> p.copy(scale = integer())
                "customRgb" -> p.copy(customRgb = integer())
                "shortcuts" -> p.copy(shortcuts = map(SHORTCUTS, 4) { text(COMPONENT) }.mapKeys { (code, _) ->
                    code.toInt().also { key -> require(key.toString() == code) }
                })
                "sections" -> p.copy(sections = sections())
                "channels" -> p.copy(channels = strings(CHANNELS, SECTION_KEY))
                else -> fail(BackupError.INVALID)
            }
        }
        return p
    }

    private var hasLimits = false

    private fun sections(): SectionSettings {
        var s = SectionSettings()
        fields("order views thumbnails limits", optional = "limits") {
            s = when (it) {
                "order" -> s.copy(order = strings(SECTIONS, SECTION_KEY).toList())
                "views" -> s.copy(views = map(SECTIONS, SECTION_KEY) { SectionView.valueOf(text(16)) })
                "thumbnails" -> s.copy(thumbnails = strings(SECTIONS, SECTION_KEY))
                "limits" -> {
                    hasLimits = true
                    s.copy(limits = map(SECTIONS, SECTION_KEY) { integer() })
                }
                else -> fail(BackupError.INVALID)
            }
        }
        return s
    }

    private fun network(): BackupNetwork {
        var id = ""
        var label = ""
        var address = ""
        var login = ""
        var guest = false
        var secret = ""
        fields("id label address login guest password") {
            when (it) {
                "id" -> id = text(36)
                "label" -> label = text(255)
                "address" -> address = text(2048)
                "login" -> login = text(255)
                "guest" -> guest = bool()
                "password" -> secret = text(255)
            }
        }
        return BackupNetwork(NetworkOptions(id, label, address, login, guest), secret.toCharArray())
    }

    private fun playlist(): BackupPlaylist {
        var id = ""
        var label = ""
        var url = ""
        var interval = 0
        var hide = false
        fields("id label url intervalHours hideUnavailable") {
            when (it) {
                "id" -> id = text(36)
                "label" -> label = text(80)
                "url" -> url = text(8192)
                "intervalHours" -> interval = integer()
                "hideUnavailable" -> hide = bool()
            }
        }
        return BackupPlaylist(id, label, url, interval, hide)
    }

    fun read(image: ByteArray?): BackupData {
        var p: Preferences? = null
        var version = 0
        var names = emptyMap<String, String>()
        val networks = mutableListOf<BackupNetwork>()
        val playlists = mutableListOf<BackupPlaylist>()
        var success = false
        try {
            fields("version preferences channelNames networks playlists") {
                when (it) {
                    "version" -> {
                        version = integer()
                        if (version !in BASE_VERSION..ACCENT_VERSION) fail(BackupError.UNSUPPORTED)
                    }
                    "preferences" -> p = preferences()
                    "channelNames" -> names = map(CHANNELS, SECTION_KEY) { text(1027) }
                    "networks" -> array(PROFILES) { networks += network() }
                    "playlists" -> array(PROFILES) { playlists += playlist() }
                }
            }
            require(r.peek() == JsonToken.END_DOCUMENT)
            require(hasLimits == (version >= LIMITS_VERSION) && hasLinks == (version >= LINKS_VERSION))
            require(hasShowRecent == (version >= RECENT_VERSION) && hasRememberRecent == (version >= RECENT_VERSION))
            require(hasAccent == (version >= ACCENT_VERSION))
            val data = BackupData(requireNotNull(p), networks, playlists, image, names)
            require(version >= RECENT_VERSION || !data.preferences.usesRecentSettings)
            validate(data)
            success = true
            return data
        } finally {
            if (!success) networks.forEach { it.password.fill('\u0000') }
        }
    }
}

private val profileId = Regex("[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}")

private fun validSecret(value: CharArray): Boolean {
    var i = 0
    while (i < value.size) {
        val c = value[i++]
        if (c.isISOControl() || c.isLowSurrogate()) return false
        if (c.isHighSurrogate() && (i == value.size || !value[i++].isLowSurrogate())) return false
    }
    return true
}

private fun validText(value: String): Boolean {
    var i = 0
    while (i < value.length) {
        val c = value[i++]
        if (c.isISOControl() || c in '\u202A'..'\u202E' || c in '\u2066'..'\u2069' || c.isLowSurrogate()) return false
        if (c.isHighSurrogate() && (i == value.length || !value[i++].isLowSurrogate())) return false
    }
    return true
}

private fun label(value: String) = value.isNotBlank() && validText(value) && "://" !in value &&
    !value.startsWith("intent:", true) && "#Intent;" !in value

private val credentialInTitle = Regex(
    """(?i)(?:^|[\s?&;])(?:access_token|auth|token|password|passwd|secret|signature|key|пароль|токен)\s*[:=]|\bbearer\s+""",
)
private fun validChannelTitle(title: String) = title.length <= 1027 && label(title)

/** Titles are optional hints. A numeric row must be unique among all of its publisher's
 * channels, including the ones the user has left disabled. Never export those other names. */
internal fun exportChannelNames(p: Preferences, available: Map<String, String>): Map<String, String> {
    fun identity(id: String, title: String) = id.substringAfter(':').substringBefore(':') to title
    val counts = available.entries.groupingBy { (id, name) -> identity(id, name) }.eachCount()
    return available.filter { (id, name) ->
        id in p.channels && validChannelTitle(name) && !credentialInTitle.containsMatchIn(name) &&
            (":row:" !in id || counts[identity(id, name)] == 1)
    }
}

private fun validApp(id: String): Boolean {
    val owner = id.substringBefore('/')
    val activity = id.substringAfter('/', "")
    return validPackage(owner) && ChannelLink.validActivity(if (activity.startsWith('.')) owner + activity else activity)
}

private fun validDisk(id: String): Boolean {
    if (!id.startsWith("usb:")) return false
    // Older Android volumes without a UUID can use a single /storage/<name> identifier.
    // This is an opaque preference key. Never open it as a file.
    val name = id.removePrefix("usb:").removePrefix("/storage/")
    return name.length in 1..255 && name != "." && name != ".." && name.none { it in "/\\:" } && label(name)
}

private fun validChannel(id: String): Boolean {
    val parts = id.split(':', limit = 4)
    if (parts.size != 4 || parts[0] != "channel" || !validPackage(parts[1])) return false
    val token = parts[3]
    return when (parts[2]) {
        "row" -> token.toLongOrNull()?.let { it > 0 && it.toString() == token } == true
        "provider" -> {
            val value = URLDecoder.decode(token, "UTF-8")
            value.length in 1..512 && value.isNotBlank() && validText(value) && URLEncoder.encode(value, "UTF-8") == token
        }
        else -> false
    }
}

private fun validSection(id: String): Boolean = when {
    id == FAVORITES_SECTION || id == RECENT_SECTION -> true
    id.startsWith("usb:") -> validDisk(id)
    id.startsWith("smb:") || id.startsWith("iptv:") -> profileId.matches(id.substringAfter(':'))
    id.startsWith("channel:") -> validChannel(id)
    else -> false
}

private fun validate(data: BackupData) {
    val p = data.preferences
    bounded(p.favorites.size, FAVORITES)
    bounded(p.favoriteLinks.size, MAX_LINKS)
    bounded(p.hidden.size, MAX_LINKS)
    bounded(p.hiddenApps.size, MAX_LINKS)
    bounded(p.hiddenVolumes.size, DISKS)
    bounded(p.shortcuts.size, SHORTCUTS)
    bounded(p.sections.order.size, SECTIONS)
    bounded(p.sections.views.size, SECTIONS)
    bounded(p.sections.thumbnails.size, SECTIONS)
    bounded(p.sections.limits.size, SECTIONS)
    bounded(p.channels.size, CHANNELS)
    bounded(data.channelNames.size, CHANNELS)
    bounded(data.networks.size, PROFILES)
    bounded(data.playlists.size, PROFILES)
    require(p.scale in 0..2 && p.customRgb in 0..0xFFFFFF && p.language in setOf("", "ru", "uk", "en"))
    require((p.backdrop == Backdrop.PHOTO) == (data.wallpaper != null))
    require(Kind.FOLDER !in p.types)
    require(p.favorites.toSet().size == p.favorites.size)
    require(p.favorites.filterNot(::validApp).toSet() == p.favoriteLinks.keys)
    require(p.favoriteLinks.all { (key, link) -> key == link.id && link.valid() })
    require(p.hidden.all { (key, link) -> key == link.id && link.valid() })
    require(p.hiddenApps.all { (key, name) ->
        validApp(key) && name.isNotEmpty() && Favorites.safeTitle(name) == name
    })
    require(p.hiddenVolumes.all(::validDisk))
    require(p.shortcuts.all { (code, app) -> ShortcutGroup.find(code) != null && validApp(app) })
    val sections = p.sections
    require(sections.order.toSet().size == sections.order.size && sections.order.all(::validSection))
    require(sections.views.keys.all(::validSection))
    require(sections.limits.all { (key, count) -> validSection(key) && count in 1..MAX_SECTION_LIMIT })
    require(FAVORITES_SECTION !in sections.thumbnails && sections.thumbnails.all(::validSection))
    require(p.channels.all(::validChannel))
    require(data.channelNames.all { (id, name) -> id in p.channels && validChannelTitle(name) })
    require(data.networks.map { it.options.id }.distinct().size == data.networks.size)
    for (network in data.networks) {
        val options = network.options
        require(options.label.length <= 255 && options.login.length <= 255 && network.password.size <= 255)
        require(profileId.matches(options.id) && label(options.label))
        require(validText(options.address) && validText(options.login) && validSecret(network.password))
        require(!options.guest || options.login.isEmpty() && network.password.isEmpty())
        val location = options.withPassword(network.password) ?: fail(BackupError.INVALID)
        location.remote("") // Validates the share and relative root without opening a connection.
    }
    require(data.playlists.map { it.id }.distinct().size == data.playlists.size)
    for (playlist in data.playlists) {
        require(profileId.matches(playlist.id) && label(playlist.label) && IptvCatalog.validLabel(playlist.label))
        require(IptvInterval.fromHours(playlist.intervalHours) != null)
        require(validText(playlist.url) && IptvPolicy.start(playlist.url) != null)
    }
    data.wallpaper?.let(::validatePng)
}

/** Accept bounded PNG output from Wallpaper. The importer must also decode it before committing a profile. */
private fun validatePng(image: ByteArray) {
    val png = ByteBuffer.wrap(image)
    require(png.long == 0x89504E470D0A1A0AuL.toLong())
    var chunks = 0
    var compressed = 0
    var ancillary = 0
    val crc = CRC32()
    while (png.remaining() >= 12) {
        require(++chunks <= 4096)
        val size = png.int
        require(size in 0..png.remaining() - 8)
        val offset = png.position()
        val type = png.int
        val body = png.position()
        crc.reset()
        crc.update(image, offset, size + 4)
        png.position(body + size)
        require(crc.value.toInt() == png.int)
        if (chunks == 1) require(type == 0x49484452)
        when (type) {
            0x49484452 -> { // IHDR
                require(chunks == 1 && size == 13)
                require(png.getInt(body) in 1..1920 && png.getInt(body + 4) in 1..1080)
                val depth = png.get(body + 8).toInt()
                val color = png.get(body + 9).toInt()
                require(depth in setOf(8, 16) && color in setOf(0, 2, 4, 6))
                require((10..12).all { png.get(body + it).toInt() == 0 })
            }
            0x49444154 -> compressed += size // IDAT
            0x49454E44 -> { // IEND, with no trailing data
                require(compressed > 0 && size == 0 && !png.hasRemaining())
                return
            }
            // Skia can include colour information. Exclude text, EXIF, animations and foreign chunks.
            0x73524742, 0x67414D41, 0x6348524D, 0x73424954, 0x69434350 -> {
                ancillary += size
                require(compressed == 0 && ancillary <= 256 * 1024)
            }
            else -> fail(BackupError.INVALID)
        }
    }
    fail(BackupError.INVALID)
}
