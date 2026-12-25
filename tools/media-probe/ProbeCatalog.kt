package org.quiettv.launcher.player

import android.content.Context
import java.security.MessageDigest
import java.util.LinkedHashMap
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.Volume
import org.quiettv.launcher.data.VolumeStatus
import org.quiettv.launcher.favorites.Favorites
import org.quiettv.launcher.favorites.networkToken
import org.quiettv.launcher.home.Catalog
import org.quiettv.launcher.network.NetworkStore
import org.quiettv.launcher.prefs.PreferenceStore
import org.quiettv.launcher.smb.SmbSource

/** The asset and instrumentation arguments contain no paths, hosts or credentials. */
internal class ProbeCase(val id: Int, val parts: List<String>, val size: Long?)

internal class ProbeStop(val status: String) : Exception()

internal fun readCases(test: Context): LinkedHashMap<Int, ProbeCase> {
    val result = linkedMapOf<Int, ProbeCase>()
    val hex = Regex("[0-9a-f]{64}")
    test.assets.open("cases.jsonl").bufferedReader(Charsets.UTF_8).useLines { lines ->
        for (line in lines) {
            if (line.isBlank()) continue
            require(line.length <= 16384 && result.size < 100_000)
            val item = JSONObject(line.removePrefix("\uFEFF"))
            val id = item.getInt("id")
            val codes = item.getJSONArray("parts")
            require(id >= 0 && id !in result && codes.length() in 1..128)
            val parts = List(codes.length()) { i -> codes.getString(i).also { require(hex.matches(it)) } }
            result[id] = ProbeCase(id, parts, item.optLong("size", -1).takeIf { it >= 0 })
        }
    }
    return result
}

/** Resolve one component at a time. Never traverse a hidden folder or accept an arbitrary path. */
internal class ProbeCatalog(context: Context, alias: String) {
    private val store = NetworkStore(context)
    private val prefs = PreferenceStore(context).read()
    private val uuid = store.list().singleOrNull { it.label.trim().equals(alias, true) }?.id
        ?: throw ProbeStop("alias")
    private val volumeId = "smb:" + uuid
    private val digest = MessageDigest.getInstance("SHA-256")
    private var endpoint: String? = null

    private class Directory(
        val rows: Map<String, Entry>,
        val supported: Set<String>,
        val visible: Set<String>,
        val template: Volume,
    )

    private val cache = LinkedHashMap<String, Directory>(16, .75f, true)
    private var cachedItems = 0

    private fun code(name: String): String {
        val hex = "0123456789abcdef"
        val bytes = digest.digest(name.toByteArray(Charsets.UTF_8))
        return buildString(64) {
            for (byte in bytes) {
                append(hex[(byte.toInt() and 255) ushr 4])
                append(hex[byte.toInt() and 15])
            }
        }
    }

    private suspend fun directory(path: String): Directory {
        cache[path]?.let { return it }
        val loc = store.location(uuid)
        val token: String
        val rows: List<Entry>
        try {
            token = networkToken(loc)
            if (endpoint != null && endpoint != token) throw ProbeStop("alias")
            endpoint = token
            // Include other file types here to distinguish a filtered item from a missing one.
            rows = SmbSource.list(loc, uuid, path, showOther = true)
        } finally {
            loc.password.fill('\u0000')
        }
        val volume = Volume(volumeId, "", VolumeStatus.READY, rows, token)
        val types = Catalog.visible(listOf(volume), prefs.hiddenVolumes, prefs.types)
        val visible = Favorites.visible(types, prefs)
        fun ids(items: List<Volume>) = items.singleOrNull()?.entries?.mapTo(hashSetOf()) { it.id }.orEmpty()
        val byName = hashMapOf<String, Entry>()
        for (row in rows) check(byName.put(code(row.id.substringAfterLast('/')), row) == null)
        val directory = Directory(byName, ids(types), ids(visible), volume.copy(entries = emptyList()))
        cache[path] = directory
        cachedItems += directory.rows.size
        while (cache.size > 1 && (cache.size > 32 || cachedItems > 24_000)) {
            val old = cache.entries.iterator().next()
            cachedItems -= old.value.rows.size
            cache.remove(old.key)
        }
        return directory
    }

    suspend fun find(spec: ProbeCase, result: JSONObject, limitMs: Long): Entry = withTimeout(limitMs) {
        if (volumeId in prefs.hiddenVolumes) throw ProbeStop("hidden")
        var path = ""
        for ((i, part) in spec.parts.withIndex()) {
            val dir = directory(path)
            val item = dir.rows[part] ?: throw ProbeStop("missing")
            if (item.id !in dir.supported) {
                result.put("kind", item.kind.name)
                throw ProbeStop("filtered")
            }
            if (item.id !in dir.visible) throw ProbeStop("hidden")
            if (i != spec.parts.lastIndex) {
                if (item.kind != Kind.FOLDER) throw ProbeStop("missing")
                path = item.id.substringAfter('/')
                continue
            }
            if (spec.size != null && item.size != spec.size) throw ProbeStop("changed")
            fun permitted(items: List<Entry>): List<Entry> {
                if (items.isEmpty() || prefs.hidden.isEmpty()) return items
                return Favorites.visible(listOf(dir.template.copy(entries = items)), prefs).single().entries
            }
            val file = item.copy(externalAudio = permitted(item.externalAudio), externalText = permitted(item.externalText))
            result.put("kind", file.kind.name).put("visible", true).put("size", file.size)
                .put("externalAudio", file.externalAudio.size).put("externalText", file.externalText.size)
            return@withTimeout file
        }
        throw ProbeStop("invalid")
    }
}
