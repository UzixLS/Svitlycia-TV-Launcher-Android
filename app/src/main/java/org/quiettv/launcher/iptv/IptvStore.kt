package org.quiettv.launcher.iptv

import android.content.Context
import org.quiettv.launcher.backup.ProfileSlots
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyStore
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal data class IptvSnapshot(
    val id: String,
    val label: String,
    val url: String,
    val intervalHours: Int,
    val hideUnavailable: Boolean,
    val lastSuccessMs: Long = 0L,
    val channels: List<IptvChannel> = emptyList(),
    val hidden: Set<String> = emptySet(),
    // Completion belongs to this particular list, not to the check box or refresh date.
    val verified: Boolean = false,
) {
    fun keepsVerification(address: String, enabled: Boolean): Boolean =
        enabled && address == url && hideUnavailable && verified

    /** The edit is committed before the next download. Only the same source may reuse a list. */
    fun edited(
        name: String, address: String, intervalHours: Int, hideUnavailable: Boolean,
        pending: IptvSnapshot? = null,
    ): IptvSnapshot {
        if (address != url) return IptvSnapshot(id, name, address, intervalHours, hideUnavailable)
        // Turning checks off can publish a newer download without waiting for its remaining probes.
        val latest = pending?.takeIf {
            !hideUnavailable && it.id == id && it.url == url && it.hideUnavailable &&
                it.lastSuccessMs > lastSuccessMs && it.channels.isNotEmpty()
        } ?: this
        return copy(
            label = name, intervalHours = intervalHours, hideUnavailable = hideUnavailable,
            lastSuccessMs = latest.lastSuccessMs, channels = latest.channels,
            hidden = if (hideUnavailable) hidden else emptySet(),
            verified = keepsVerification(address, hideUnavailable),
        )
    }

    override fun toString() = "IptvSnapshot(<redacted>)"
}

private val profileId = Regex("[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}")
private const val MAX_RECORD = 12 * 1024 * 1024
private const val MAX_CHANNELS = 20_000
private const val IV_BYTES = 12
private const val TAG_BITS = 128
private const val VERSION = 2

/**
 * Private, blocking operations. No preference file, plaintext staging file or key material
 * in the application directory. One damaged or incomplete record never hides another.
 */
internal class IptvStore(
    context: Context, private val pending: Boolean = false, private val slot: String? = null,
) {
    private val app = context.applicationContext
    private val suffix get() = slot ?: ProfileSlots.active(app)
    private val alias get() = (if (pending) "$ALIAS.pending" else ALIAS) + suffix
    private val folder get() = File(app.noBackupFilesDir, (if (pending) "iptv-pending" else "iptv") + suffix)

    fun discard() = guarded {
        require(slot != null && slot == ProfileSlots.inactive(app))
        folder.listFiles()?.forEach { file ->
            if (file.isFile && (file.name.endsWith(SUFFIX) || file.name.endsWith(".tmp"))) {
                Files.deleteIfExists(file.toPath())
            }
        }
        KeyStore.getInstance(PROVIDER).apply {
            load(null)
            if (containsAlias(alias)) deleteEntry(alias)
        }
        Unit
    }

    fun load(strict: Boolean = false, settingsOnly: Boolean = false): List<IptvSnapshot> = guarded {
        val files = folder.listFiles()
        if (strict && files == null && folder.exists()) throw IOException()
        val records = files?.filter { it.name.endsWith(SUFFIX) && it.isFile }.orEmpty()
        if (records.isEmpty()) return@guarded emptyList()
        val key = key(create = false)
        if (key == null && strict) throw IOException()
        if (key == null) return@guarded emptyList()
        records.sortedBy { it.name }.mapNotNull { file ->
            val id = file.name.removeSuffix(SUFFIX)
            val snapshot = if (profileId.matches(id)) read(file, id, key) else null
            if (strict && snapshot == null) throw IOException()
            if (settingsOnly) snapshot?.copy(lastSuccessMs = 0, channels = emptyList(), hidden = emptySet(),
                verified = false) else snapshot
        }
    }

    fun load(id: String): IptvSnapshot? = guarded {
        val file = path(id)
        if (!file.isFile) return@guarded null
        read(file, id, key(create = false) ?: return@guarded null)
    }

    private fun read(file: File, id: String, key: SecretKey): IptvSnapshot? = try {
        file.inputStream().use { stream ->
            val count = stream.channel.size()
            require(count in 1..MAX_RECORD.toLong())
            val record = ByteArray(count.toInt())
            DataInputStream(stream).readFully(record)
            require(stream.read() == -1)
            IptvRecord.open(id, record, key)
        }
    } catch (_: Exception) {
        null
    }

    fun save(snapshot: IptvSnapshot) = guarded {
        val target = path(snapshot.id)
        val secret = key(create = true) ?: throw IOException()
        val record = IptvRecord.seal(snapshot, secret)
        val parent = folder
        if (!parent.isDirectory && !parent.mkdirs()) throw IOException()
        // The temporary file is on the same filesystem. A failed sync or rename leaves the
        // old profile untouched. Never emulate a failed atomic move using delete + copy.
        val temp = File.createTempFile("new-", ".tmp", parent)
        try {
            temp.outputStream().use {
                it.write(record)
                it.fd.sync()
            }
            Files.move(temp.toPath(), target.toPath(),
                StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            temp.delete()
        }
        Unit
    }

    fun remove(id: String) = guarded {
        Files.deleteIfExists(path(id).toPath())
        Unit
    }

    private fun path(id: String): File {
        require(profileId.matches(id))
        return File(folder, id + SUFFIX)
    }

    private fun key(create: Boolean): SecretKey? {
        val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
        if (store.containsAlias(alias)) return store.getKey(alias, null) as SecretKey
        if (!create) return null
        val params = KeyGenParameterSpec.Builder(alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
            .apply { init(params) }.generateKey()
    }

    private inline fun <T> guarded(action: () -> T): T = synchronized(lock) {
        try {
            action()
        } catch (_: Exception) {
            // Keystore and filesystem exception messages can contain aliases or paths.
            throw IOException("IPTV storage unavailable")
        }
    }

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
        const val ALIAS = "quiettv.iptv.v1"
        const val SUFFIX = ".iptv"
        val lock = Any()
    }
}

/**
 * Version | random nonce | compressed, authenticated binary snapshot. Associated data
 * binds the ciphertext to the UUID in the file name. Authenticate before decompressing.
 * The record never stores generated stream requests or credentials in a separate index.
 */
internal object IptvRecord {
    private const val AES_GCM = "AES/GCM/NoPadding"

    private fun identity(id: String, version: Int): ByteArray {
        require(profileId.matches(id))
        return "QuietTV:iptv:$version:$id".toByteArray(Charsets.US_ASCII)
    }

    private class Packed : ByteArrayOutputStream() {
        fun encrypt(cipher: Cipher): ByteArray {
            require(count <= MAX_RECORD - 1 - IV_BYTES - TAG_BITS / 8)
            val nonce = cipher.iv
            require(nonce.size == IV_BYTES)
            val offset = 1 + IV_BYTES
            val result = ByteArray(offset + count + TAG_BITS / 8)
            result[0] = VERSION.toByte()
            nonce.copyInto(result, 1)
            require(cipher.doFinal(buf, 0, count, result, offset) == result.size - offset)
            return result
        }
        fun erase() = buf.fill(0)
    }

    fun seal(value: IptvSnapshot, key: SecretKey): ByteArray {
        val identity = identity(value.id, VERSION)
        require(value.channels.size <= MAX_CHANNELS && value.hidden.size <= value.channels.size)
        require(!value.verified || value.hideUnavailable && value.channels.isNotEmpty() && value.lastSuccessMs > 0)
        val packed = Packed()
        try {
            DataOutputStream(DeflaterOutputStream(packed)).use { output ->
                fun text(s: String, max: Int) {
                    require(s.length <= max)
                    val bytes = s.toByteArray(Charsets.UTF_8)
                    require(bytes.size <= 65535)
                    output.writeShort(bytes.size)
                    output.write(bytes)
                }
                text(value.label, 80)
                text(value.url, 8192)
                output.writeInt(value.intervalHours)
                output.writeBoolean(value.hideUnavailable)
                output.writeLong(value.lastSuccessMs)
                output.writeInt(value.channels.size)
                var budget = IPTV_SNAPSHOT_LIMIT
                val seen = hashSetOf<String>()
                for (channel in value.channels) {
                    require(seen.add(channel.key))
                    budget -= channel.snapshotBytes()
                    require(budget >= 0)
                    text(channel.key, 128)
                    text(channel.title, 256)
                    text(channel.group, 256)
                    text(channel.logo.orEmpty(), 8192)
                    text(channel.url, 8192)
                    text(channel.allowedOrigin.orEmpty(), 64)
                    output.writeBoolean(channel.hls)
                    output.writeBoolean(channel.httpAllowed)
                    output.writeBoolean(channel.key in value.hidden)
                }
                require(seen.containsAll(value.hidden))
                output.writeBoolean(value.verified)
            }
            val cipher = Cipher.getInstance(AES_GCM)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            cipher.updateAAD(identity)
            return packed.encrypt(cipher)
        } finally {
            packed.erase()
        }
    }

    fun open(id: String, record: ByteArray, key: SecretKey): IptvSnapshot {
        val offset = 1 + IV_BYTES
        require(record.size in (offset + TAG_BITS / 8 + 1)..MAX_RECORD)
        val version = record[0].toInt()
        require(version in 1..VERSION)
        val cipher = Cipher.getInstance(AES_GCM)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, record, 1, IV_BYTES))
        cipher.updateAAD(identity(id, version))
        val packed = cipher.doFinal(record, offset, record.size - offset)
        return try {
            DataInputStream(InflaterInputStream(ByteArrayInputStream(packed))).use { decode(id, it, version) }
        } finally {
            packed.fill(0)
        }
    }

    private fun decode(id: String, input: DataInputStream, version: Int): IptvSnapshot {
        var budget = IPTV_SNAPSHOT_LIMIT + 3 * (80 + 8192)
        fun text(max: Int): String {
            val size = input.readUnsignedShort()
            budget -= size
            require(size <= max * 3 && budget >= 0)
            val bytes = ByteArray(size).also { input.readFully(it) }
            return bytes.decodeToString(throwOnInvalidSequence = true).also { require(it.length <= max) }
        }
        val name = text(80)
        val url = text(8192)
        val interval = input.readInt()
        val hide = input.readBoolean()
        val updated = input.readLong()
        val count = input.readInt()
        require(count in 0..MAX_CHANNELS)
        budget = IPTV_SNAPSHOT_LIMIT
        val hidden = mutableSetOf<String>()
        val seen = hashSetOf<String>()
        val channels = List(count) {
            val key = text(128)
            require(seen.add(key))
            val title = text(256)
            val group = text(256)
            val logo = text(8192).ifEmpty { null }
            val streamUrl = text(8192)
            val origin = text(64).ifEmpty { null }
            val hls = input.readBoolean()
            val http = input.readBoolean()
            if (input.readBoolean()) hidden.add(key)
            IptvChannel(key, title, group, logo, streamUrl, hls, origin, http)
        }
        // In v1 only a nonempty failure set proved that both passes had completed.
        // With zero failures the user might have just enabled checks on an older list.
        val verified = if (version == 1) hide && updated > 0 && hidden.isNotEmpty()
            else input.readUnsignedByte().also { require(it <= 1) } == 1
        require(!verified || hide && channels.isNotEmpty() && updated > 0)
        require(input.read() == -1)
        return IptvSnapshot(id, name, url, interval, hide, updated, channels, hidden, verified)
    }
}
