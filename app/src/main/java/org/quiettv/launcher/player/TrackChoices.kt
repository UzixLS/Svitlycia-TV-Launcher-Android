package org.quiettv.launcher.player

import androidx.media3.common.C
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import org.quiettv.launcher.data.Entry
import java.util.Locale

internal enum class TrackSupport { NORMAL, LIMITED, UNAVAILABLE }

internal data class TrackChoice(
    val type: Int,
    val name: String,
    val selection: TrackSelectionOverride?,
    val active: Boolean,
    val support: TrackSupport = TrackSupport.NORMAL,
    val source: Int = 0,
    val details: String = "",
) {
    val selectable get() = support != TrackSupport.UNAVAILABLE
}

/** Media3 prefixes merged group identifiers with the child index and a colon. */
internal fun sourceIndex(id: String, count: Int): Int =
    id.substringBefore(':', "").toIntOrNull()?.takeIf { it in 1..count } ?: 0

@androidx.annotation.OptIn(UnstableApi::class)
internal fun trackSupport(value: Int): TrackSupport = when (value) {
    C.FORMAT_HANDLED -> TrackSupport.NORMAL
    C.FORMAT_EXCEEDS_CAPABILITIES -> TrackSupport.LIMITED
    else -> TrackSupport.UNAVAILABLE
}

internal fun preferredSound(choices: List<TrackChoice>): TrackChoice? {
    val audio = choices.filter { it.type == C.TRACK_TYPE_AUDIO && it.selectable }
    val normal = audio.filter { it.support == TrackSupport.NORMAL }
    val candidates = normal.ifEmpty { audio }
    return candidates.firstOrNull { it.source == 0 && it.active }
        ?: candidates.firstOrNull { it.source == 0 }
        ?: candidates.firstOrNull()
}

internal fun trackMenuStart(choices: List<TrackChoice>, type: Int?): Int? {
    val indexes = choices.indices.filter { type == null || choices[it].type == type }
        .ifEmpty { choices.indices.toList() }
    return indexes.firstOrNull { choices[it].active && choices[it].selectable }
        ?: indexes.firstOrNull { choices[it].selectable } ?: indexes.firstOrNull()
}

internal fun sidecarLabel(movie: String, title: String): String {
    val suffix = if (movie.isNotBlank() && title.startsWith(movie, ignoreCase = true)) title.drop(movie.length) else title
    return suffix.trim(' ', '.', '-', '_', '(', ')', '[', ']').replace('_', ' ').take(100)
}

private val threeLetterLanguages by lazy {
    Locale.getISOLanguages().mapNotNull { code ->
        runCatching { Locale.forLanguageTag(code).getISO3Language() to code }.getOrNull()
    }.toMap()
}

internal fun displayLanguage(raw: String?, locale: Locale): String {
    val tag = raw.orEmpty().trim().lowercase(Locale.ROOT).replace('_', '-')
    if (tag.isBlank() || tag in setOf("und", "zxx", "mul")) return ""
    val language = Locale.forLanguageTag(if (tag.length == 3) threeLetterLanguages[tag] ?: tag else tag)
    return language.getDisplayLanguage(locale).replaceFirstChar { it.titlecase(locale) }
}

private fun codecName(mime: String?): String = when (mime) {
    "audio/mp4a-latm" -> "AAC"
    "audio/ac3" -> "AC-3"
    "audio/eac3", "audio/eac3-joc" -> "E-AC-3"
    "audio/vnd.dts" -> "DTS"
    "audio/vnd.dts.hd" -> "DTS-HD"
    "audio/mpeg-L2" -> "MP2"
    "audio/mpeg" -> "MP3"
    "audio/raw" -> "PCM"
    "audio/flac" -> "FLAC"
    "audio/opus" -> "Opus"
    "audio/vorbis" -> "Vorbis"
    else -> ""
}

@androidx.annotation.OptIn(UnstableApi::class)
internal fun trackChoices(
    tracks: Tracks,
    type: Int,
    movie: String,
    attachments: List<Entry>,
    locale: Locale,
    activeFormatId: String?,
): List<TrackChoice> {
    val options = mutableListOf<TrackChoice>()
    var active = -1
    for (group in tracks.groups.filter { it.type == type }) {
        val source = sourceIndex(group.mediaTrackGroup.id, attachments.size)
        val external = attachments.getOrNull(source - 1)?.let { sidecarLabel(movie, it.title) }.orEmpty()
        for (i in 0 until group.length) {
            val f = group.getTrackFormat(i)
            val label = f.label.orEmpty().trim().take(100)
            val language = displayLanguage(f.language, locale)
            val description = listOf(language, label, external).filter(String::isNotBlank)
                .distinctBy { it.lowercase(Locale.ROOT) }
            val name = (listOf((options.size + 1).toString()) + description).joinToString(" · ")
            val channels = when (f.channelCount) {
                1 -> "1.0"
                2 -> "2.0"
                6 -> "5.1"
                8 -> "7.1"
                else -> ""
            }
            val details = listOf(codecName(f.sampleMimeType), channels).filter(String::isNotBlank).joinToString(" · ")
            // An adaptive selection may mark several variants as selected. Show one current stream.
            if (group.isTrackSelected(i) && (active == -1 || activeFormatId != null && f.id == activeFormatId)) {
                active = options.size
            }
            options += TrackChoice(
                type, name, TrackSelectionOverride(group.mediaTrackGroup, i), false,
                trackSupport(group.getTrackSupport(i)), source, details,
            )
        }
    }
    if (active >= 0) options[active] = options[active].copy(active = true)
    if (type == C.TRACK_TYPE_TEXT && options.isNotEmpty()) {
        options.add(0, TrackChoice(type, "", null, active == -1))
    }
    return options
}
