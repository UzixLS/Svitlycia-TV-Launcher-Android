package org.quiettv.launcher.data

import android.net.Uri

/** Paths are relative to one source volume. Only visible leaves create a directory. */
internal class CatalogTree {
    private class Directory(val name: String, val path: String, val parent: Directory?) {
        val entries = mutableMapOf<String, Entry>()
    }

    private val captions = mutableListOf<Entry>()
    private val root = Directory("", "", null)
    private val directories = linkedMapOf("" to root)

    fun add(
        directory: String,
        name: String,
        kind: Kind,
        uri: Uri? = null,
        durationMs: Long = 0,
        modified: Long = 0,
        size: Long = 0,
    ) {
        // Android MediaProvider reports a single slash for files at the root of a volume.
        if (kind == Kind.FOLDER || !validSegment(name)) return
        if (directory != "/" && directory.startsWith('/')) return
        val relative = directory.trimEnd('/')
        val folder = directories[relative] ?: createPath(relative) ?: return
        val path = if (relative.isEmpty()) name else "$relative/$name"
        val stem = name.substringBeforeLast('.')
        val title = if (kind == Kind.OTHER || stem.isBlank()) name else stem
        folder.entries[name] = Entry(
            path, title, kind, uri,
            durationMs.coerceAtLeast(0), modified.coerceAtLeast(0), size.coerceAtLeast(0),
        )
    }

    fun caption(directory: String, name: String, uri: Uri, size: Long) {
        if (!Companions.isText(name) || !validSegment(name) || size !in 1..16_777_216L) return
        val folder = directory.trimEnd('/')
        if (folder.isNotEmpty() && folder.split('/').any { !validSegment(it) }) return
        val path = if (folder.isEmpty()) name else "$folder/$name"
        captions.add(Entry(path, name.substringBeforeLast('.'), Kind.OTHER, uri, size = size))
    }

    private fun createPath(relative: String): Directory? {
        var current = root
        for (segment in relative.split('/')) {
            if (!validSegment(segment)) return null
            val path = if (current === root) segment else current.path + "/" + segment
            current = directories.getOrPut(path) { Directory(segment, path, current) }
        }
        return current
    }

    // Parents are created first, so reverse insertion order avoids recursion on deep trees.
    fun entries(): List<Entry> {
        val attached = Companions.attach(directories.values.flatMap { it.entries.values }, captions)
        for ((path, movie) in attached) {
            directories[path.substringBeforeLast('/', "")]?.entries?.set(path.substringAfterLast('/'), movie)
        }
        for (folder in directories.values.toList().asReversed()) {
            val parent = folder.parent ?: continue
            if (folder.entries.isEmpty()) continue
            parent.entries[folder.name] = Entry(
                folder.path, folder.name, Kind.FOLDER,
                children = folder.entries.values.sortedWith(entryOrder),
            )
        }
        return root.entries.values.sortedWith(entryOrder)
    }

    private fun validSegment(value: String) =
        value.isNotBlank() && value != "." && value != ".." && '/' !in value && '\u0000' !in value
}

private val entryOrder = Comparator<Entry> { a, b ->
    val type = a.kind.compareTo(b.kind)
    if (type != 0) type else compareNames(a.title, b.title).takeIf { it != 0 } ?: a.id.compareTo(b.id)
}

/** Natural order without converting arbitrarily long digit sequences to machine integers. */
internal fun compareNames(first: String, second: String): Int {
    var a = 0
    var b = 0
    while (a < first.length && b < second.length) {
        if (first[a] in '0'..'9' && second[b] in '0'..'9') {
            val aStart = a
            val bStart = b
            while (a < first.length && first[a] in '0'..'9') a++
            while (b < second.length && second[b] in '0'..'9') b++
            val left = first.substring(aStart, a).trimStart('0')
            val right = second.substring(bStart, b).trimStart('0')
            if (left.length != right.length) return left.length.compareTo(right.length)
            if (left != right) return left.compareTo(right)
        } else {
            val order = first[a++].lowercaseChar().compareTo(second[b++].lowercaseChar())
            if (order != 0) return order
        }
    }
    return (first.length - a).compareTo(second.length - b)
}
