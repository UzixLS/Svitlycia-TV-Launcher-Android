package org.quiettv.launcher.home

import org.quiettv.launcher.channels.AppChannel
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.NowPlaying
import org.quiettv.launcher.data.TvApp
import org.quiettv.launcher.data.Volume
import org.quiettv.launcher.data.VolumeStatus
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.favorites.FavoriteItem
import org.quiettv.launcher.favorites.FavoriteState
import org.quiettv.launcher.prefs.FAVORITES_SECTION
import org.quiettv.launcher.prefs.RECENT_SECTION
import org.quiettv.launcher.prefs.MAX_SECTION_LIMIT
import org.quiettv.launcher.prefs.SectionSettings
import org.quiettv.launcher.prefs.SectionView

private const val COMPACT_SLOTS = 6
private val SectionView.horizontal get() = this == SectionView.STRIP || this == SectionView.COMPACT

internal fun moreKey(id: String) = "more:$id"
fun favoriteKey(id: String) = "favorite:$id"
fun recentKey(id: String) = "recent:$id"

/** Separate navigation identity, with the original artwork shared across sections. */
class RecentTile(val item: FavoriteItem, val artwork: CatalogTile?) : CatalogTile {
    override val key = recentKey(item.id)
    override val title get() = item.title
}

private fun FavoriteItem.recentArtwork(
    drives: Map<String, Volume>, feeds: Map<String, AppChannel>, sources: Map<String, TvApp>,
): CatalogTile? {
    if (state != FavoriteState.READY) return null
    if (channel != null && card != null) {
        val source = feeds[channel] ?: return null
        if (source.cards.none { it === card || it == card }) return null
        return Program(channel, card, sources[card.sourcePackage])
    }
    val disk = volume ?: return null
    val drive = drives[disk] ?: return null
    val file = entry ?: return null
    if (file.kind == Kind.FOLDER || file.kind == Kind.OTHER || drive.status != VolumeStatus.READY) return null
    // A user may hide an original but keep a shortcut. Never read a hidden
    // target for a cover, even during a refresh between the two snapshots.
    val available = drive.visibleSiblings(parents)
    if (available.isEmpty() || available !== siblings && available.none { it === file }) return null
    return Item(disk, file, emptyList(), emptyList())
}

// The action occupies a normal cell, including the first slot of a new row when
// the last row is full. It is never a media entry, an app or a program.
internal class SectionWindow(val id: String, count: Int, limit: Int?) {
    val visible = limit?.takeIf { it in 1 until count } ?: count
    val clipped = visible < count
    val slots = visible + if (clipped) 1 else 0
    fun moreAt(end: Int) = if (clipped && end == slots) moreKey(id) else null
    inline fun fades(target: MutableMap<String, Float>, key: (Int) -> String) {
        if (!clipped) return
        for (i in 0 until minOf(3, visible)) {
            target[key(visible - 1 - i)] = .48f + .17f * i
        }
    }

    inline fun rows(width: Int, add: (from: Int, end: Int, more: String?, last: Boolean) -> Unit) {
        for (offset in 0 until slots step width.coerceAtLeast(1)) {
            val end = minOf(slots, offset + width)
            add(offset, minOf(end, visible), moreAt(end), end == slots)
        }
    }

    fun favoriteWidth(view: SectionView): Int = when (view) {
        SectionView.LIST -> 1
        SectionView.TILES -> 3
        SectionView.STRIP, SectionView.COMPACT -> slots
    }
}

private fun keysWithMore(keys: List<String>, more: String?) = if (more == null) keys else keys + more

/** Keys belong to content, never to its current row or grid column. */
const val NOTIFY = "notifications"
const val SETTINGS = "settings"
const val PIN = "add"
const val ACCESS = "access"

sealed class SectionRow(
    val keys: List<String>,
    val columns: Int = 1,
    val strip: String? = null,
) {
    // A heading participates in layout but never in D-pad focus.
    open val lazyKey: String get() = keys.first()

    data object Header : SectionRow(listOf(NOTIFY, SETTINGS))
    class Media(val session: NowPlaying) : SectionRow(buildList {
        if (session.previous != null) add("prev")
        if (session.toggle != null) add("play")
        if (session.next != null) add("next")
    }) {
        override val lazyKey = "media"
    }
    class Favorites(
        val items: List<FavoriteItem>, val first: Boolean, val view: SectionView = SectionView.TILES,
        more: String? = null, val offset: Int = 0,
    ) : SectionRow(
        if (items.isEmpty() && more == null) listOf(PIN) else keysWithMore(items.map { favoriteKey(it.id) }, more),
        when (view) {
            SectionView.STRIP -> 3
            SectionView.COMPACT -> COMPACT_SLOTS
            else -> if (more != null) items.size + 1 else items.size.coerceAtLeast(1)
        },
        FAVORITES_SECTION.takeIf { view.horizontal && items.isNotEmpty() },
    ) {
        override val lazyKey get() = if (strip == null) super.lazyKey else "favorites-heading"
    }

    sealed class Heading(val id: String) : SectionRow(emptyList())
    data object RecentHeading : Heading(RECENT_SECTION) {
        override val lazyKey = "heading:$RECENT_SECTION"
    }
    class ChannelHeading(id: String, val title: String) : Heading(id) {
        override val lazyKey = "heading:$id"
    }

    class Drive(val volume: Volume) : Heading(volume.id) {
        override val lazyKey = "drive:${volume.id}"
    }

    class Message(val status: VolumeStatus, val id: String) :
        SectionRow(listOf(if (status == VolumeStatus.NO_ACCESS && id.isEmpty()) ACCESS else "status:$id"))

    sealed class Content(
        tiles: List<CatalogTile>, val first: Boolean, val last: Boolean, columns: Int, strip: String?,
        val compact: Boolean, val thumbnails: Boolean, more: String?,
    ) : SectionRow(keysWithMore(if (tiles.size == 1) listOf(tiles[0].key) else tiles.map { it.key }, more),
        columns, strip) {
        abstract val items: List<CatalogTile>

        // Full-HD design units. Picture and caption are independent of load state.
        internal val pictureHeight get() = when {
            !thumbnails -> 76
            compact && this is Cards -> 288
            compact && this is Recent -> 192
            compact -> 140
            else -> 192
        }
        internal val captionHeight get() = if (compact && this is Cards) 80 else 120
    }

    class Files(
        override val items: List<Item>, first: Boolean, last: Boolean,
        columns: Int, strip: String? = null, compact: Boolean = false, thumbnails: Boolean = false,
        val id: String = items.first().volume, more: String? = null,
    ) : Content(items, first, last, columns, strip, compact, thumbnails, more)

    class Cards(
        val id: String, override val items: List<Program>, val offset: Int, last: Boolean,
        columns: Int, strip: String?, compact: Boolean = false, thumbnails: Boolean = false,
        more: String? = null,
    ) : Content(items, offset == 0, last, columns, strip, compact, thumbnails, more)

    class Recent(
        override val items: List<RecentTile>, val offset: Int, last: Boolean,
        columns: Int, strip: String?, compact: Boolean, thumbnails: Boolean, more: String?,
    ) : Content(items, offset == 0, last, columns, strip, compact, thumbnails, more)

    val sectionId: String? get() = when (this) {
        is Favorites -> FAVORITES_SECTION
        is Recent -> RECENT_SECTION
        is Files -> id
        is Cards -> id
        is Heading -> id
        is Message -> id.ifEmpty { null }
        Header, is Media -> null
    }
}

sealed interface BackTarget {
    data class Collapse(val folder: Item) : BackTarget
    data class DriveStart(val key: String) : BackTarget
    data object Top : BackTarget
    data object AtStart : BackTarget
}

class Sections(
    internal val favorites: List<FavoriteItem>,
    now: NowPlaying?,
    volumes: List<Volume>,
    expanded: Map<String, List<String>>,
    columns: Int,
    access: Access,
    val settings: SectionSettings = SectionSettings(),
    grid: Boolean = columns > 1,
    channels: List<AppChannel> = emptyList(),
    sources: Map<String, TvApp> = emptyMap(),
    fullSection: String? = null,
    val recent: List<FavoriteItem> = emptyList(),
    previous: Sections? = null,
) {
    // Only immutable file data and row-local positions survive. Headings, playback
    // callbacks and global offsets always belong to the new snapshot.
    private class FileWindow(
        val entries: List<Entry>, val open: List<String>,
        val limit: Int?, val items: List<Item>,
        val view: SectionView, val columns: Int, val thumbnails: Boolean,
        val rows: List<SectionRow.Files>, val positions: Map<String, Cell>?,
    )
    private val windows = HashMap<String, FileWindow>()
    private val blocks = mutableListOf<Navigation.Block>()
    private val programs = mutableMapOf<String, List<Program>>()
    private val reveals = mutableMapOf<String, String>()
    private val fades = mutableMapOf<String, Float>()
    internal fun revealTarget(key: String) = reveals[key]
    internal fun opacity(key: String, active: String) = if (key == active) 1f else fades[key] ?: 1f
    val rows = buildList {
        add(SectionRow.Header)
        now?.let { SectionRow.Media(it) }?.takeIf { it.keys.isNotEmpty() }?.let { add(it) }
        val drives = volumes.associateBy { it.id }
        val feeds = channels.filter { it.key.startsWith("channel:") && it.cards.isNotEmpty() }.associateBy { it.key }
        var needsPermission = access != Access.FULL
        val history = listOfNotNull(RECENT_SECTION.takeIf { recent.isNotEmpty() })
        for (id in settings.ordered(drives.keys.toList() + feeds.keys + history)) {
            val view = settings.view(id, grid)
            val limit = settings.limits[id]?.takeIf {
                it in 1..MAX_SECTION_LIMIT && id != fullSection && expanded[id].isNullOrEmpty()
            }
            if (id == FAVORITES_SECTION) {
                val window = SectionWindow(id, favorites.size, limit)
                if (favorites.isEmpty()) add(SectionRow.Favorites(emptyList(), true, view))
                if (window.clipped) {
                    reveals[moreKey(id)] = favoriteKey(favorites[window.visible].id)
                    window.fades(fades) { favoriteKey(favorites[it].id) }
                }
                window.rows(window.favoriteWidth(view)) { from, end, more, _ ->
                    add(SectionRow.Favorites(favorites.subList(from, end), from == 0, view, more, from))
                }
                continue
            }
            val compact = view == SectionView.COMPACT
            val thumbnails = id in settings.thumbnails
            if (id == RECENT_SECTION) {
                val window = SectionWindow(id, recent.size, limit)
                val items = recent.subList(0, window.visible).map {
                    RecentTile(it, it.recentArtwork(drives, feeds, sources))
                }
                if (window.clipped) {
                    reveals[moreKey(id)] = recentKey(recent[window.visible].id)
                    window.fades(fades) { items[it].key }
                }
                add(SectionRow.RecentHeading)
                val count = when (view) {
                    SectionView.LIST -> 1
                    SectionView.TILES -> columns.coerceIn(2, 4)
                    SectionView.STRIP -> 3
                    SectionView.COMPACT -> COMPACT_SLOTS
                }
                window.rows(if (view.horizontal) window.slots else count) { from, end, more, last ->
                    add(SectionRow.Recent(items.subList(from, end), from, last,
                        count, id.takeIf { view.horizontal }, compact, thumbnails, more))
                }
                continue
            }
            val channel = feeds[id]
            if (channel != null) {
                val cards = channel.cards.distinctBy { it.key }
                val window = SectionWindow(id, cards.size, limit)
                val items = cards.subList(0, window.visible).map { Program(id, it, sources[it.sourcePackage]) }
                if (window.clipped) {
                    reveals[moreKey(id)] = Program(id, cards[window.visible], null).key
                    window.fades(fades) { items[it].key }
                }
                programs[id] = items
                add(SectionRow.ChannelHeading(id, channel.title))
                val count = when (view) {
                    SectionView.LIST -> 1
                    SectionView.TILES -> columns.coerceIn(2, 4)
                    SectionView.STRIP -> 3
                    SectionView.COMPACT -> COMPACT_SLOTS
                }
                val strip = view.horizontal
                val size = if (strip) window.slots else count
                window.rows(size) { from, end, more, last ->
                    add(SectionRow.Cards(id, items.subList(from, end), from, last,
                        count, id.takeIf { strip }, compact, thumbnails, more))
                }
                continue
            }
            val drive = drives.getValue(id)
            if (!id.isNetworkSection() && !id.isPlaylist()) {
                if (needsPermission) {
                    add(SectionRow.Message(VolumeStatus.NO_ACCESS, ""))
                    needsPermission = false
                }
                if (drive.status == VolumeStatus.NO_ACCESS && access != Access.FULL) continue
            }
            add(SectionRow.Drive(drive))
            if (drive.status != VolumeStatus.READY || drive.entries.isEmpty()) {
                val status = if (drive.status == VolumeStatus.READY) VolumeStatus.EMPTY else drive.status
                add(SectionRow.Message(status, drive.id))
                continue
            }
            val open = expanded[id].orEmpty()
            val prior = previous?.windows?.get(id)
            val old = prior?.takeIf {
                it.entries === drive.entries && it.open == open && it.limit == limit
            }
            val items = old?.items ?: Catalog.items(drive, open, limit ?: Int.MAX_VALUE)
            val window = SectionWindow(id, maxOf(items.size, drive.entries.size), limit)
            if (window.clipped) {
                reveals[moreKey(id)] = Item.keyOf(id, drive.entries[window.visible].id)
                window.fades(fades) { items[it].key }
            }
            // Bound lookup cost independently of the number of connected sources.
            val index = items.size >= 128 && blocks.size < 8
            val files = old?.takeIf {
                it.view == view && it.columns == columns && it.thumbnails == thumbnails &&
                    (it.positions != null) == index
            } ?: run {
                val rows = buildList<SectionRow.Files> {
                    if (view.horizontal) {
                        // At least three slots let the selected folder, Close and the first child coexist.
                        val slots = if (compact) COMPACT_SLOTS else columns.coerceAtLeast(3)
                        add(SectionRow.Files(items, true, true, slots, id, compact, thumbnails, id, window.moreAt(window.slots)))
                    } else {
                        val count = if (view == SectionView.LIST) 1 else columns.coerceAtLeast(2)
                        window.rows(count) { from, end, more, last ->
                            add(SectionRow.Files(items.subList(from, end), from == 0, last, count,
                                thumbnails = thumbnails, id = id, more = more))
                        }
                    }
                }
                // A playlist refresh can replace every record without moving a single channel.
                // Reuse only key coordinates, never the old entries or their sibling lists.
                val positions = if (!index) null else prior?.positions?.takeIf {
                    prior.rows.size == rows.size && rows.indices.all { i -> rows[i].keys == prior.rows[i].keys }
                } ?: buildMap<String, Cell>(window.slots) {
                    rows.forEachIndexed { y, row -> row.keys.forEachIndexed { x, key -> put(key, Cell(y, x)) } }
                }
                FileWindow(drive.entries, open, limit, items, view, columns, thumbnails, rows, positions)
            }
            windows[id] = files
            files.positions?.let { blocks.add(Navigation.Block(size, files.rows.size, it)) }
            addAll(files.rows)
        }
    }
    val start = rows.first { it !is SectionRow.Media && it !== SectionRow.Header && it.keys.isNotEmpty() }.keys.first()
    val nav = Navigation(rows.map { it.keys }, blocks)
    val strips = rows.filter { it.strip != null }.associateBy { it.strip!! }

    /** A full window needs a Back step only while its root would still be clipped. */
    internal val expandedLimit = fullSection?.takeIf { id ->
        val limit = settings.limits[id]?.takeIf { it in 1..MAX_SECTION_LIMIT } ?: return@takeIf false
        val count = when (id) {
            FAVORITES_SECTION -> favorites.size
            RECENT_SECTION -> recent.size
            else -> programs[id]?.size ?: volumes.singleOrNull { it.id == id }?.entries?.size ?: 0
        }
        count > limit
    }

    fun row(key: String) = nav.locate(key)?.let { rows[it.row] }

    fun favorite(key: String): FavoriteItem? {
        val cell = nav.locate(key) ?: return null
        return (rows[cell.row] as? SectionRow.Favorites)?.items?.getOrNull(cell.col)
    }

    fun recent(key: String): FavoriteItem? {
        val cell = nav.locate(key) ?: return null
        return (rows[cell.row] as? SectionRow.Recent)?.items?.getOrNull(cell.col)?.item
    }

    internal fun recentAt(id: String, fallback: Int): String {
        if (recent.isEmpty()) return start
        val key = recentKey(id)
        if (key in nav || recent.any { it.id == id }) return key
        return recentKey(recent[fallback.coerceIn(recent.indices)].id)
    }

    /** Keep an identity after reordering, or its nearest successor after removal. */
    internal fun favoriteAt(id: String, fallback: Int): String {
        val key = favoriteKey(id)
        if (key in nav || favorites.any { it.id == id }) return key
        return if (favorites.isEmpty()) PIN else favoriteKey(favorites[fallback.coerceIn(favorites.indices)].id)
    }

    fun program(key: String): Program? {
        val cell = nav.locate(key) ?: return null
        return (rows[cell.row] as? SectionRow.Cards)?.items?.getOrNull(cell.col)
    }

    fun programKey(id: String, index: Int): String? =
        programs[id]?.let { it[index.coerceIn(it.indices)].key }

    fun file(key: String): Item? {
        val cell = nav.locate(key) ?: return null
        return (rows[cell.row] as? SectionRow.Files)?.items?.getOrNull(cell.col)
    }

    /** A root target is resolved from the drive's own siblings, never from an expanded child. */
    fun back(active: String): BackTarget {
        if (active == start) return BackTarget.AtStart
        if (active in reveals) {
            val id = row(active)?.sectionId
            return BackTarget.DriveStart(rows.first { it.sectionId == id && it.keys.isNotEmpty() }.keys.first())
        }
        if (row(active) is SectionRow.Recent) {
            val first = recentKey(recent.first().id)
            return if (active == first) BackTarget.Top else BackTarget.DriveStart(first)
        }
        val card = program(active)
        if (card != null) {
            val first = programKey(card.channel, 0) ?: return BackTarget.Top
            return if (active == first) BackTarget.Top else BackTarget.DriveStart(first)
        }
        val selected = file(active) ?: return BackTarget.Top
        val parentId = selected.parents.lastOrNull()
        if (parentId != null) {
            val parent = file(Item.keyOf(selected.volume, parentId)) ?: return BackTarget.Top
            return BackTarget.Collapse(parent)
        }
        val key = Item.keyOf(selected.volume, selected.siblings.first().id)
        return if (active == key) BackTarget.Top else BackTarget.DriveStart(key)
    }
}
