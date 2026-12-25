package org.quiettv.launcher.network

import android.content.Context
import org.quiettv.launcher.backup.ProfileSlots
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.IOException
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONObject
import org.quiettv.launcher.smb.SmbLocation

internal data class NetworkRef(val id: String, val label: String)

/**
 * The public index contains only the section title and a random identifier.
 * All connection fields are encrypted together. Losing a key never downgrades
 * a connection to guest access. Replacing or removing it is always possible.
 */
internal class NetworkStore(context: Context, private val slot: String? = null) {
    private val app = context.applicationContext
    private val suffix get() = slot ?: ProfileSlots.active(app)
    private val store get() = app.getSharedPreferences("networkFolders" + suffix, Context.MODE_PRIVATE)

    /** An unavailable Keystore or a partial record must fail an export, never lose a share. */
    fun verifiedIndex(): List<NetworkRef> {
        val expected = store.getString("order", "").orEmpty().split(',').filter { it.isNotBlank() }
        val records = list()
        check(records.map { it.id } == expected)
        val ids = expected.toSet()
        for (prefix in listOf("label.", "data.")) {
            check(store.all.keys.filter { it.startsWith(prefix) }.map { it.removePrefix(prefix) }.toSet() == ids)
        }
        return records
    }

    fun discard() {
        require(slot != null && slot == ProfileSlots.inactive(app))
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val suffix = slot
        for (name in keys.aliases().toList()) {
            val id = name.removePrefix("network.folder.").removeSuffix(suffix)
            if (id.length == 36 && name.startsWith("network.folder.") && name.endsWith(suffix) &&
                runCatching { alias(id) == name }.getOrDefault(false)
            ) keys.deleteEntry(name)
        }
        check(store.edit().clear().commit())
    }

    fun list(): List<NetworkRef> = store.getString("order", "").orEmpty().split(',')
        .filter { it.isNotBlank() }.distinct().mapNotNull { id ->
            store.getString("label.$id", null)?.let { NetworkRef(id, it) }
        }

    private fun alias(id: String): String {
        require(UUID.fromString(id).toString() == id)
        return "network.folder.$id$suffix"
    }

    private fun key(id: String, create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val name = alias(id)
        (store.getKey(name, null) as? SecretKey)?.let { return it }
        if (!create) throw IOException("Missing profile key")
        val params = KeyGenParameterSpec.Builder(
            name, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        ).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(params)
            generateKey()
        }
    }

    fun save(options: NetworkOptions, secret: CharArray) {
        val id = options.id
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(id, true))
        cipher.updateAAD(id.toByteArray())
        val bytes = JSONObject().put("address", options.address)
            .put("login", if (options.guest) "" else options.login)
            .put("guest", options.guest)
            .put("secret", if (options.guest) "" else String(secret))
            .toString().toByteArray(Charsets.UTF_8)
        val encrypted = try { cipher.doFinal(bytes) } finally { bytes.fill(0) }
        check(cipher.iv.size == 12)
        val data = Base64.encodeToString(cipher.iv + encrypted, Base64.NO_WRAP)
        val order = (list().map { it.id } + id).distinct().joinToString(",")
        check(store.edit().putString("order", order).putString("label.$id", options.label)
            .putString("data.$id", data).commit())
    }

    private fun read(id: String): JSONObject {
        val value = store.getString("data.$id", null) ?: throw IOException("Unknown folder")
        val bytes = Base64.decode(value, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(id, false), GCMParameterSpec(128, bytes, 0, 12))
        cipher.updateAAD(id.toByteArray())
        val data = cipher.doFinal(bytes, 12, bytes.size - 12)
        return try { JSONObject(String(data, Charsets.UTF_8)) } finally { data.fill(0) }
    }

    private fun fields(id: String, data: JSONObject) = NetworkOptions(
        id, store.getString("label.$id", "").orEmpty(), data.getString("address"),
        data.getString("login"), data.getBoolean("guest"),
    )

    fun edit(id: String): NetworkOptions = fields(id, read(id))
    fun retainedPassword(options: NetworkOptions): CharArray? {
        val json = read(options.id)
        return if (fields(options.id, json).sameAccount(options)) json.getString("secret").toCharArray() else null
    }

    fun location(id: String): SmbLocation {
        val json = read(id)
        return fields(id, json).withPassword(json.getString("secret").toCharArray())
            ?: throw IOException("Invalid folder")
    }

    fun remove(id: String) {
        val order = list().filterNot { it.id == id }.joinToString(",") { it.id }
        check(store.edit().putString("order", order).remove("label.$id").remove("data.$id").commit())
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(alias(id))
    }
}
