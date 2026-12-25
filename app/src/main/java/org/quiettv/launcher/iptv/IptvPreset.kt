package org.quiettv.launcher.iptv

import java.util.UUID

/**
 * Offline catalogue only. A subscription becomes an ordinary saved playlist on explicit opt-in.
 * A private UUIDv8 namespace preserves ownership through the existing ZIP schema. Both the
 * namespace and the exact address must match. Never adopt a manually supplied URL or retarget
 * a saved subscription when the catalogue changes.
 */
internal enum class IptvPreset(code: Int, val publisher: String, val url: String) {
    RUSSIAN(1, "IPTV-org", "https://iptv-org.github.io/iptv/languages/rus.m3u"),
    UKRAINIAN(2, "IPTV-org", "https://iptv-org.github.io/iptv/languages/ukr.m3u"),
    DOCUMENTARY(3, "IPTV-org", "https://iptv-org.github.io/iptv/categories/documentary.m3u"),
    EDUCATION(4, "IPTV-org", "https://iptv-org.github.io/iptv/categories/education.m3u"),
    WORLD(5, "Free-TV", "https://raw.githubusercontent.com/Free-TV/IPTV/master/playlist.m3u8");

    // Stable across releases and translations. Never recycle a code when replacing a preset.
    private val namespace = 0x5154495054568000L or code.toLong()
    private val prefix = UUID(namespace, 0).toString().take(19)

    fun newId(): String = UUID(namespace, UUID.randomUUID().leastSignificantBits).toString()

    fun owns(snapshot: IptvSnapshot): Boolean = snapshot.id.startsWith(prefix) && snapshot.url == url

    fun activeId(saved: Sequence<IptvSnapshot>): String? = saved.firstOrNull(::owns)?.id

    companion object {
        fun find(snapshot: IptvSnapshot): IptvPreset? = entries.firstOrNull { it.owns(snapshot) }
    }
}
