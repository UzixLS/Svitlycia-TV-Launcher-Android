package org.quiettv.launcher.prefs

enum class SectionView { LIST, TILES, STRIP, COMPACT }

const val FAVORITES_SECTION = "favorites"

/** A device can disappear between edits. Keep its saved slot until it comes back. */
data class SectionSettings(
    val order: List<String> = emptyList(),
    val views: Map<String, SectionView> = emptyMap(),
    val thumbnails: Set<String> = emptySet(),
) {
    fun ordered(volumes: List<String>): List<String> {
        val present = linkedSetOf(FAVORITES_SECTION).apply { addAll(volumes) }
        return buildList {
            for (id in order) if (present.remove(id)) add(id)
            addAll(present)
        }
    }

    fun view(id: String, grid: Boolean): SectionView =
        views[id] ?: when {
            id.startsWith("channel:") -> SectionView.STRIP
            id == FAVORITES_SECTION || grid -> SectionView.TILES
            else -> SectionView.LIST
        }

    fun move(visible: List<String>, id: String, direction: Int): SectionSettings {
        val from = visible.indexOf(id)
        val to = from + direction
        if (from < 0 || to !in visible.indices || direction != -1 && direction != 1) return this
        // Swap only the two visible slots. A disconnected disk between them keeps its place.
        val next = (order + visible).distinct().toMutableList()
        val a = next.indexOf(id)
        val b = next.indexOf(visible[to])
        next[a] = visible[to]
        next[b] = id
        return copy(order = next)
    }

    fun withView(id: String, view: SectionView) = copy(views = views + (id to view))

    fun toggleThumbnails(id: String): SectionSettings = when {
        id == FAVORITES_SECTION -> this
        id in thumbnails -> copy(thumbnails = thumbnails - id)
        else -> copy(thumbnails = thumbnails + id)
    }

    fun without(id: String) = copy(order = order - id, views = views - id, thumbnails = thumbnails - id)

    internal fun encodeViews() = views.mapTo(mutableSetOf()) { (id, value) -> "${value.name}:$id" }

    companion object {
        internal fun decodeViews(values: Set<String>) = buildMap {
            for (value in values) {
                val id = value.substringAfter(':', "")
                val view = SectionView.entries.find { it.name == value.substringBefore(':') }
                if (id.isNotBlank() && view != null) put(id, view)
            }
        }
    }
}
