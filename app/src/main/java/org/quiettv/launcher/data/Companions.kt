package org.quiettv.launcher.data

import kotlin.math.abs

/** Match optional tracks by source-relative path, never by global titles or release years. */
internal object Companions {
    private val movieAudioFormats = setOf("ac3", "eac3", "dts", "dtshd", "mka", "truehd", "thd")
    private val subtitleTypes = setOf("ass", "ssa", "srt", "vtt")
    private val offset = Regex(
        """(?i)(?:\b(?:delay|offset|задержка|затримка)[ _:=]*([+-]?\d{1,6})|([+-]\d{1,6}))\s*(?:ms|мс)\b""",
    )
    private val delimiters = " ._-[("
    private fun Entry.stem() = id.substringAfterLast('/').substringBeforeLast('.').trim()
    private val separators = Regex("""[._\s]+""")
    private fun Entry.matchKey() = stem().replace(separators, " ")
    private fun Entry.folder() = id.substringBeforeLast('/', "")
    fun isText(name: String) = name.substringAfterLast('.', "").lowercase() in subtitleTypes

    private fun startsWithStem(name: String, stem: String): Boolean =
        stem.isNotBlank() && name.startsWith(stem, ignoreCase = true) &&
            (name.length == stem.length || name[stem.length] in delimiters)

    private fun timingMatches(video: Entry, audio: Entry): Boolean {
        if (minOf(video.durationMs, audio.durationMs) <= 0) return false
        val tolerance = (video.durationMs / 100).coerceIn(1_000L, 20_000L)
        return abs(video.durationMs - audio.durationMs) <= tolerance
    }

    private class Movie(val file: Entry, val key: String)

    private fun associate(videos: List<Movie>, companion: Entry): Entry? {
        val audio = companion.kind == Kind.AUDIO
        val name = companion.matchKey()
        val byName = videos.filter { startsWithStem(name, it.key) }
        if (byName.isNotEmpty()) {
            val size = byName.maxOf { it.key.length }
            val exact = byName.singleOrNull { it.key.length == size }?.file ?: return null
            if (audio && minOf(exact.durationMs, companion.durationMs) > 0 && !timingMatches(exact, companion)) {
                return null
            }
            return exact
        }
        // Separate recordings in the same folder (music, podcasts, previews) stay independent.
        val only = videos.singleOrNull()?.file ?: return null
        return only.takeIf {
            audio && it.durationMs >= 600_000 && timingMatches(it, companion) &&
                companion.id.substringAfterLast('.').lowercase() in movieAudioFormats
        }
    }

    private fun adjusted(track: Entry): Entry {
        val match = offset.find(track.stem()) ?: return track
        val ms = match.groupValues.drop(1).firstOrNull(String::isNotBlank)?.toLongOrNull() ?: return track
        return track.copy(offsetMs = ms)
    }

    fun attach(entries: Collection<Entry>, captions: List<Entry>): Map<String, Entry> {
        if (captions.isEmpty() && entries.none { it.kind == Kind.AUDIO }) return emptyMap()
        val videos = entries.filter { it.kind == Kind.VIDEO }.groupBy({ it.folder() }, { Movie(it, it.matchKey()) })
        val sounds = mutableMapOf<String, MutableList<Entry>>()
        val text = mutableMapOf<String, MutableList<Entry>>()
        for (track in entries) {
            if (track.kind != Kind.AUDIO) continue
            val video = associate(videos[track.folder()].orEmpty(), track) ?: continue
            sounds.getOrPut(video.id) { mutableListOf() }.add(adjusted(track))
        }
        for (track in captions) {
            var folder = track.folder()
            // Subtitles often live under a language folder inside a captions directory.
            for (depth in 0..2) {
                val candidates = videos[folder].orEmpty()
                if (candidates.isNotEmpty()) {
                    val video = associate(candidates, track) ?: break
                    val paired = text.getOrPut(video.id) { mutableListOf() }
                    if (paired.none { it.id == track.id }) paired.add(adjusted(track))
                    break
                }
                if (folder.isEmpty()) break
                folder = folder.substringBeforeLast('/', "")
            }
        }
        return buildMap {
            for (group in videos.values) for (item in group) {
                val video = item.file
                val audio = sounds[video.id].orEmpty()
                val titles = text[video.id].orEmpty()
                if (audio.isEmpty() && titles.isEmpty()) continue
                put(video.id, video.copy(
                    externalAudio = audio.sortedBy { it.id.lowercase() },
                    externalText = titles.sortedBy { it.id.lowercase() },
                ))
            }
        }
    }
}
