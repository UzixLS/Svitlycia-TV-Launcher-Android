package org.quiettv.launcher.prefs

import android.content.Context
import org.quiettv.launcher.backup.ProfileSlots
import androidx.core.content.edit
import org.json.JSONArray
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.TvApp
import org.quiettv.launcher.favorites.*

private const val DEFAULT_RGB = 0x346CB0

internal fun opaqueRgb(rgb: Int): Long = 0xFF000000L or (rgb.toLong() and 0xFFFFFFL)

enum class Mode { SYSTEM, LIGHT, DARK }
enum class Accent {
    DEFAULT, BLUE, CYAN, TEAL, GREEN, LIME, AMBER, ORANGE, CORAL, RED, PINK, PURPLE, INDIGO;

    companion object {
        internal fun stored(name: String?) = entries.firstOrNull { it.name == name } ?: DEFAULT
    }
}

enum class Backdrop(val rgb: Long?) {
    DEFAULT(null), BLUE(0xFF0D2841), GREEN(0xFF0D342E), GRAPHITE(0xFF24262A), SAND(0xFFE9DCC6), PHOTO(null), CUSTOM(null)
}

data class Preferences(
    val favorites: List<String> = emptyList(),
    val hiddenVolumes: Set<String> = emptySet(),
    val types: Set<Kind> = setOf(Kind.VIDEO, Kind.PHOTO, Kind.AUDIO),
    val grid: Boolean = false,
    val remote: Boolean = false,
    val mode: Mode = Mode.SYSTEM,
    val backdrop: Backdrop = Backdrop.DEFAULT,
    val language: String = "",
    val scale: Int = 0,
    val photoToken: Long = 0,
    val customRgb: Int = DEFAULT_RGB,
    val shortcuts: Map<Int, String> = emptyMap(),
    val sections: SectionSettings = SectionSettings(),
    val channels: Set<String> = emptySet(),
    val favoriteLinks: Map<String, FavoriteLink> = emptyMap(),
    val hidden: Map<String, FavoriteLink> = emptyMap(),
    val hiddenApps: Map<String, String> = emptyMap(),
    val showRecent: Boolean = false,
    val rememberRecent: Boolean = true,
    val accent: Accent = Accent.DEFAULT,
) {
    override fun toString() = "Preferences"
    val backgroundColor: Long?
        get() = if (backdrop == Backdrop.CUSTOM) opaqueRgb(customRgb) else backdrop.rgb

    val fontScale get() = listOf(1f, 1.15f, 1.30f)[scale.coerceIn(0, 2)]

    fun reorder(id: String, delta: Int): Preferences {
        val old = favorites.indexOf(id)
        val new = old + delta
        if (old < 0 || new !in favorites.indices) return this
        return copy(favorites = favorites.toMutableList().apply { add(new, removeAt(old)) })
    }

    fun toggleChannel(id: String) = copy(
        channels = if (id in channels) channels - id else channels + id
    )

    fun toggleFavorite(id: String): Preferences = when {
        id in favorites -> removeFavorite(id)
        id.startsWith("fav:") || favorites.size >= MAX_LINKS -> this
        else -> copy(favorites = favorites + id)
    }

    fun toggleFavorite(link: FavoriteLink): Preferences = when {
        link.id in favorites -> removeFavorite(link.id)
        favorites.size >= MAX_LINKS || !link.valid() -> this
        else -> copy(favorites = favorites + link.id, favoriteLinks = favoriteLinks + (link.id to link))
    }

    fun removeFavorite(id: String) = copy(favorites = favorites - id, favoriteLinks = favoriteLinks - id)

    fun hide(link: FavoriteLink): Preferences =
        if (hidden.size >= MAX_LINKS || !link.valid()) this else copy(hidden = hidden + (link.id to link))

    fun hide(app: TvApp): Preferences = if (hiddenApps.size >= MAX_LINKS) this else copy(
        hiddenApps = hiddenApps + (app.id to Favorites.safeTitle(app.title).ifEmpty { "…" }),
    )

    fun unhide(id: String) = copy(hidden = hidden - id, hiddenApps = hiddenApps - id)
}

/** Keep the legacy component IDs and their order. Only explicit shortcuts carry an offline caption. */
class PreferenceStore(context: Context, private val slot: String? = null) {
    private val app = context.applicationContext
    private val data get() = app.getSharedPreferences("preferences" + (slot ?: ProfileSlots.active(app)), Context.MODE_PRIVATE)

    // The KTX edit block discards commit()'s boolean result. Staging must detect failed writes.
    @android.annotation.SuppressLint("UseKtx")
    internal fun discard() = check(data.edit().clear().commit())

    fun shortcutMap(): Map<Int, String> = data.getStringSet("shortcuts", emptySet()).orEmpty().mapNotNull { item ->
            val code = item.substringBefore(':').toIntOrNull() ?: return@mapNotNull null
            val component = item.substringAfter(':', "")
            if (component.isBlank()) null else code to component
        }.toMap()

    private fun strings(key: String) = runCatching {
        val a = JSONArray(data.getString(key, "[]"))
        List(a.length()) { a.getString(it) }.distinct()
    }.getOrDefault(emptyList())

    private fun links(key: String) = buildMap {
        for (row in data.getStringSet(key, emptySet()).orEmpty()) {
            val link = runCatching {
                val a = JSONArray(row)
                require(a.length() in 6..(6 + MAX_ROUTE))
                FavoriteLink(
                    FavoriteKind.valueOf(a.getString(0)), a.getString(1), a.getString(2),
                    a.getString(3), a.getString(4), a.getString(5),
                    List(a.length() - 6) { a.getString(it + 6) },
                ).takeIf { it.valid() }
            }.getOrNull() ?: continue
            put(link.id, link)
        }
    }

    private fun encode(links: Map<String, FavoriteLink>) = links.values.mapTo(linkedSetOf()) { link ->
        JSONArray(listOf(
            link.kind.name, link.title, link.sourceTitle, link.source, link.sourceToken, link.target,
        ) + link.route).toString()
    }

    fun read(): Preferences {
        val savedLinks = links("favoriteLinks")
        val ordered = strings("favorites").filter { !it.startsWith("fav:") || it in savedLinks }
        val used = ordered.toSet()
        return Preferences(
            favorites = ordered,
            favoriteLinks = savedLinks.filterKeys { it in used },
            showRecent = data.getBoolean("showRecent", false),
            rememberRecent = data.getBoolean("rememberRecent", true),
            hidden = links("hiddenLinks"),
            hiddenApps = data.getStringSet("hiddenApps", emptySet()).orEmpty().mapNotNull { item ->
                val id = item.substringBefore(':')
                val title = Favorites.safeTitle(item.substringAfter(':', ""))
                if (id.isBlank() || title.isEmpty()) null else id to title
            }.toMap(),
            channels = data.getStringSet("channels", emptySet()).orEmpty().toSet(),
            sections = SectionSettings(
                order = strings("sectionOrder"),
                views = SectionSettings.decodeViews(data.getStringSet("sectionViews", emptySet()).orEmpty()),
                thumbnails = data.getStringSet("sectionThumbnails", emptySet()).orEmpty() - FAVORITES_SECTION,
                limits = SectionSettings.decodeLimits(data.getStringSet("sectionLimits", emptySet()).orEmpty()),
            ),
            hiddenVolumes = data.getStringSet("hidden", emptySet()).orEmpty().toSet(),
            types = Kind.entries.filterTo(mutableSetOf()) {
                it != Kind.FOLDER && data.getBoolean("show.$it", it != Kind.OTHER)
            },
            grid = data.getBoolean("grid", false),
            remote = data.getBoolean("remote", false),
            mode = Mode.entries.find { it.name == data.getString("mode", null) } ?: Mode.SYSTEM,
            accent = Accent.stored(data.getString("accent", null)),
            backdrop = Backdrop.entries.find { it.name == data.getString("background", null) } ?: Backdrop.DEFAULT,
            language = data.getString("language", "").orEmpty(),
            scale = data.getInt("scale", 0).coerceIn(0, 2),
            photoToken = data.getLong("photoToken", 0),
            shortcuts = shortcutMap(),
            customRgb = data.getInt("customRgb", DEFAULT_RGB) and 0xFFFFFF,
        )
    }

    fun save(p: Preferences) {
        data.edit { applyProfile(p) }
    }

    @android.annotation.SuppressLint("UseKtx")
    internal fun stage(p: Preferences) {
        require(slot != null && slot == ProfileSlots.inactive(app))
        check(data.edit().clear().apply { applyProfile(p) }.commit())
    }

    private fun android.content.SharedPreferences.Editor.applyProfile(p: Preferences) {
        putString("favorites", JSONArray(p.favorites).toString())
        putStringSet("favoriteLinks", encode(p.favoriteLinks))
        putBoolean("showRecent", p.showRecent)
        putBoolean("rememberRecent", p.rememberRecent)
        putStringSet("hidden", p.hiddenVolumes)
        putStringSet("hiddenLinks", encode(p.hidden))
        putStringSet("hiddenApps", p.hiddenApps.mapTo(linkedSetOf()) { (id, name) -> "$id:$name" })
        putStringSet("channels", p.channels)
        putString("sectionOrder", JSONArray(p.sections.order).toString())
        putStringSet("sectionViews", p.sections.encodeViews())
        putStringSet("sectionThumbnails", p.sections.thumbnails)
        putStringSet("sectionLimits", p.sections.encodeLimits())
        for (type in Kind.entries) putBoolean("show.$type", type in p.types)
        putBoolean("grid", p.grid)
        putBoolean("remote", p.remote)
        putString("mode", p.mode.name)
        putString("accent", p.accent.name)
        putString("background", p.backdrop.name)
        putString("language", p.language)
        putInt("scale", p.scale)
        putLong("photoToken", p.photoToken)
        putStringSet("shortcuts", p.shortcuts.mapTo(mutableSetOf()) { (code, app) -> "$code:$app" })
        putInt("customRgb", p.customRgb and 0xFFFFFF)
    }
}
