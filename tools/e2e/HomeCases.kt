package org.quiettv.launcher.e2e

import android.view.KeyEvent.KEYCODE_BACK as BACK
import android.view.KeyEvent.KEYCODE_BUTTON_1 as SHORTCUT
import android.view.KeyEvent.KEYCODE_DPAD_CENTER as OK
import android.view.KeyEvent.KEYCODE_DPAD_DOWN as DOWN
import android.view.KeyEvent.KEYCODE_DPAD_LEFT as LEFT
import android.view.KeyEvent.KEYCODE_DPAD_RIGHT as RIGHT
import android.view.KeyEvent.KEYCODE_DPAD_UP as UP
import android.view.KeyEvent.KEYCODE_MENU as MENU
import android.view.KeyEvent.KEYCODE_PAGE_DOWN as PAGE_DOWN
import android.view.ViewConfiguration
import org.quiettv.launcher.R
import org.quiettv.launcher.data.NowPlaying
import org.quiettv.launcher.data.VolumeStatus
import org.quiettv.launcher.favorites.Favorites
import org.quiettv.launcher.home.NOTIFY
import org.quiettv.launcher.home.PIN
import org.quiettv.launcher.home.Program
import org.quiettv.launcher.home.SETTINGS
import org.quiettv.launcher.home.SectionRow
import org.quiettv.launcher.home.favoriteKey
import org.quiettv.launcher.home.moreKey
import org.quiettv.launcher.home.recentKey
import org.quiettv.launcher.prefs.FAVORITES_SECTION
import org.quiettv.launcher.prefs.Mode
import org.quiettv.launcher.prefs.PreferenceStore
import org.quiettv.launcher.prefs.Preferences
import org.quiettv.launcher.prefs.RECENT_SECTION
import org.quiettv.launcher.prefs.SectionSettings
import org.quiettv.launcher.prefs.SectionView
import org.quiettv.launcher.recent.RecentHistory

internal val homeCases: Map<String, suspend Driver.() -> Unit> = mapOf(
    "home_list" to { folders(SectionView.LIST) },
    "home_tiles" to { folders(SectionView.TILES) },
    "home_strip" to { folders(SectionView.STRIP) },
    "home_compact" to { folders(SectionView.COMPACT) },
    "home_refresh" to { refresh() },
    "home_context" to { contextActions() },
    "home_history" to { history() },
    "home_favorites" to { favorites() },
    "home_settings" to { settings() },
    "home_apps" to { applications() },
    "home_open_with" to { openWith() },
    "home_feeds" to { feeds() },
)

internal suspend fun Driver.focus(expected: String) {
    until("home focus $expected") {
        key == expected && menu == null && panel == null && model.player == null && Scene.browsing && Scene.catalogFocus
    }
}

/** A matching navigation key alone would also pass for a focused tile drawn off screen. */
internal suspend fun Driver.painted(expected: String) {
    focus(expected)
    until("visible selection $expected") {
        val frame = nav.frame
        key == expected && frame.fraction == 1f && HomePaint.matches(frame.startedAtNanos, expected)
    }
}

private suspend fun Driver.selected(id: String) {
    until("option focused: $id") { option?.id == id }
}

internal suspend fun Driver.contextMenu() {
    hold(OK, ViewConfiguration.getLongPressTimeout().toLong() + 180)
    selected("info")
    check(model.player == null)
}

private suspend fun Driver.folders(view: SectionView) {
    val films = List(2_000) { film("Series/Season/$it") }
    val season = folder("Series/Season", *films.toTypedArray())
    val series = folder("Series", season)
    val second = film("Second")
    val third = film("Third")
    val more = moreKey(DISK)
    val another = film("Other")
    val other = disk(listOf(another), SECOND_DISK)
    load(listOf(disk(listOf(series, second, third)), other), driveFirst(view, limit = 2))
    painted(series.at())
    val row = nav.structure.row(key) as SectionRow.Files
    check(row.columns == when (view) {
        SectionView.LIST -> 1
        SectionView.TILES, SectionView.STRIP -> 3
        SectionView.COMPACT -> 6
    })
    val strip = view == SectionView.STRIP || view == SectionView.COMPACT
    check((row.strip == DISK) == strip && row.compact == (view == SectionView.COMPACT))
    check(more in nav.structure.nav && third.at() !in nav.structure.nav)
    val next = if (view == SectionView.LIST) DOWN else RIGHT
    val previous = if (view == SectionView.LIST) UP else LEFT

    tap(OK)
    painted(season.at())
    tap(OK)
    painted(films.first().at())
    check(nav.structure.file(key)?.parents == listOf(series.id, season.id))
    check(nav.structure.file(films.last().at())?.siblingIndex == films.lastIndex)
    var beforeRelease = ""
    hold(next, 1_300) { beforeRelease = key }
    val index = checkNotNull(nav.structure.file(key)).siblingIndex
    check(index in 3 until films.lastIndex)
    metric("catalog_items", films.size.toLong())
    metric("hold_steps", index.toLong())
    painted(films[index].at())
    check(key == beforeRelease) { "late_step_after_release" }
    if (strip) check((nav.frame.offsets[DISK] ?: 0) > 0)
    tap(previous)
    painted(films[index - 1].at())

    // Test both ways to collapse, including a key crossing a row boundary in the grid.
    tap(BACK)
    painted(season.at())
    tap(previous)
    until("parent close cell") { nav.structure.file(key)?.close == true }
    check(nav.structure.file(key)?.entry?.id == series.id)
    tap(OK)
    painted(series.at())
    check(season.at() !in nav.structure.nav && third.at() !in nav.structure.nav)
    tap(next)
    painted(second.at())
    tap(next)
    focus(more)
    tap(OK)
    painted(third.at())
    check(more !in nav.structure.nav)
    tap(BACK)
    focus(more)
    check(third.at() !in nav.structure.nav)
    tap(OK)
    painted(third.at())
    tap(DOWN)
    painted(another.at(SECOND_DISK))
    check(more in nav.structure.nav && third.at() !in nav.structure.nav)
    home()
    painted(series.at())
    tap(OK)
    painted(season.at())
    home()
    painted(series.at())
    check(season.at() !in nav.structure.nav)
}

private suspend fun Driver.refresh() {
    val films = List(2_000) { film("Item-$it", "Same title") }
    val other = disk(listOf(film("A"), film("B")), SECOND_DISK)
    load(listOf(disk(films), other), driveFirst(SectionView.LIST, limit = 3))
    painted(films.first().at())
    tap(DOWN)
    tap(DOWN)
    painted(films[2].at())

    // The chosen file survives but moves beyond the preview. Then the next sibling takes its place.
    val extra = List(120) { film("Insert-$it") }
    val updated = disk(extra + films)
    model.fixtureVolumes(listOf(updated, other))
    until("revealed after insertion") { nav.structure.file(key)?.siblingIndex == 122 }
    painted(films[2].at())
    val removed = disk(updated.entries.filterNot { it.id == films[2].id })
    model.fixtureVolumes(listOf(removed, other))
    painted(films[3].at())
    check(films[2].at() !in nav.structure.nav)
    val page = nav.pageSize
    tap(PAGE_DOWN)
    painted(films[3 + page].at())

    // Disconnect a neighbouring drive, restore it, then replace the selected drive.
    model.fixtureVolumes(listOf(removed))
    until("neighbour detached") { other.entries.first().at(SECOND_DISK) !in nav.structure.nav }
    painted(films[3 + page].at())
    model.fixtureVolumes(listOf(removed, other))
    until("neighbour reattached") { other.entries.first().at(SECOND_DISK) in nav.structure.nav }
    painted(films[3 + page].at())
    model.fixtureVolumes(listOf(other))
    painted(other.entries.first().at(SECOND_DISK))
    check(nav.frame.cells.none { it.cell.row.sectionId == DISK })
    tap(DOWN)
    painted(other.entries.last().at(SECOND_DISK))
    val scanning = removed.copy(status = VolumeStatus.SCANNING, entries = emptyList())
    model.fixtureVolumes(listOf(scanning, other))
    until("drive scanning") { "status:$DISK" in nav.structure.nav }
    painted(other.entries.last().at(SECOND_DISK))
    tap(UP)
    tap(UP)
    focus("status:$DISK")
    val replacement = film("New", "Same title")
    model.fixtureVolumes(listOf(disk(listOf(replacement)), other))
    painted(replacement.at())
    check(films[3 + page].at() !in nav.structure.nav)
}

private suspend fun Driver.contextActions() {
    val first = folder("One", film("One/A")).copy(title = "Duplicate")
    val second = folder("Two", film("Two/B")).copy(title = "Duplicate")
    val tail = film("End")
    val drive = disk(listOf(first, second, tail))
    val link = checkNotNull(Favorites.entry(drive, second))
    load(listOf(drive))
    focus(PIN)
    tap(DOWN)
    painted(first.at())
    tap(DOWN)
    painted(second.at())
    contextMenu()
    check(choices.none { it.id == "open_with" })
    choose("info")
    selected("back")
    tap(BACK)
    selected("info")
    choose("pin")
    painted(second.at())
    check(model.prefs.favorites == listOf(link.id))
    check(PreferenceStore(activity).read().favoriteLinks[link.id] == link)
    home()
    focus(favoriteKey(link.id))
    tap(OK)
    painted(second.children.single().at())
    tap(BACK)
    focus(favoriteKey(link.id))

    tap(DOWN)
    painted(first.at())
    tap(DOWN)
    painted(second.at())
    contextMenu()
    choose("hide")
    selected("cancel")
    tap(BACK)
    selected("hide")
    check(model.prefs.hidden.isEmpty())
    choose("hide")
    selected("cancel")
    choose("hide")
    painted(tail.at())
    check(second.at() !in nav.structure.nav && first.at() in nav.structure.nav)
    check(model.prefs.hidden.keys == setOf(link.id))

    // A favorite can temporarily reveal a hidden path. Back must hide it again.
    home()
    focus(favoriteKey(link.id))
    tap(OK)
    painted(second.children.single().at())
    tap(BACK)
    focus(favoriteKey(link.id))
    until("hidden folder no longer exposed") { second.at() !in nav.structure.nav }
    contextMenu()
    check(choices.none { it.id == "hide" })
    choose("pin")
    focus(PIN)
    check(model.prefs.favorites.isEmpty())
    tap(MENU)
    choose("SETTINGS")
    choose("HIDDEN")
    choose(link.id)
    selected("back")
    home()
    check(model.prefs.hidden.isEmpty())
    tap(DOWN)
    tap(DOWN)
    painted(second.at())
}

private suspend fun Driver.history() {
    val file = film("Series/Season/Clip")
    val child = folder("Series/Season", file)
    val root = folder("Series", child)
    val drive = disk(listOf(root))
    val rootId = checkNotNull(Favorites.entry(drive, root)).id
    val childId = checkNotNull(Favorites.entry(drive, child)).id
    val order = SectionSettings(order = listOf(RECENT_SECTION, DISK))
    load(listOf(drive), Preferences(language = "en", showRecent = true, sections = order))
    painted(root.at())
    tap(OK)
    painted(child.at())
    tap(OK)
    painted(file.at())
    until("history reflects explicit openings") { model.recent.map { it.id } == listOf(childId, rootId) }
    check(RecentHistory(activity).links() == model.recent)
    home()
    painted(recentKey(childId))
    tap(OK)
    painted(file.at())
    tap(BACK)
    painted(recentKey(childId))
    check(model.recent.map { it.id } == listOf(childId, rootId))

    // Opening the same folder from the menu should return to that menu and selection.
    tap(MENU)
    choose("RECENT")
    choose(rootId)
    painted(child.at())
    tap(BACK)
    selected(rootId)
    check(menu == "RECENT")
    contextMenu()
    choose("remove")
    selected(childId)
    check(RecentHistory(activity).links().map { it.id } == listOf(childId))
    tap(BACK)
    selected("RECENT")
    tap(BACK)
    painted(recentKey(childId))
    contextMenu()
    choose("remove")
    painted(root.at())
    check(model.recent.isEmpty() && RecentHistory(activity).links().isEmpty())
    check(recentKey(childId) !in nav.structure.nav)
}

/** USB catalogue identity, with the bytes supplied by the isolated media fixture. */
private suspend fun Driver.favorites() {
    val other = MediaFixtures.entry(activity, "seek.mp4").copy(title = "Duplicate")
    val clip = MediaFixtures.entry(activity, "tracks.mp4").copy(title = "Duplicate")
    val drive = disk(listOf(other, clip))
    val first = checkNotNull(Favorites.entry(drive, other))
    val second = checkNotNull(Favorites.entry(drive, clip))
    val original = listOf(first.id, second.id)
    val moved = original.reversed()
    val layout = SectionSettings(order = listOf(RECENT_SECTION, FAVORITES_SECTION, DISK),
        views = mapOf(DISK to SectionView.LIST, FAVORITES_SECTION to SectionView.TILES))
    load(listOf(drive), Preferences(language = "en", showRecent = true, sections = layout))
    focus(PIN)
    for (file in drive.entries) {
        tap(DOWN)
        painted(file.at())
        contextMenu()
        choose("pin")
        painted(file.at())
    }
    val store = PreferenceStore(activity)
    check(store.read().favorites == original && model.recent.isEmpty())
    home()
    focus(favoriteKey(first.id))
    tap(RIGHT)
    focus(favoriteKey(second.id))
    contextMenu()
    repeat(2) { attempt ->
        choose("move")
        selected(second.id)
        check(choices.map { it.id } == original && optionIndex == 1)
        tap(UP)
        until("favorite preview") {
            choices.map { it.id } == moved && optionIndex == 0 && option?.id == second.id
        }
        check(model.prefs.favorites == original && store.read().favorites == original)
        if (attempt == 0) {
            tap(BACK)
            selected("move")
            check(model.prefs.favorites == original && store.read().favorites == original)
        } else tap(OK)
    }
    focus(favoriteKey(second.id))
    until("favorite order saved") { nav.structure.favorites.map { it.id } == moved }
    check(model.prefs.favorites == moved && store.read().favorites == moved)
    check(nav.structure.favorite(key)?.entry == clip)

    // A favorite plays the chosen file. Its history tile must locate it without replaying it.
    tap(OK)
    until("favorite decoded and recorded", 15_000) {
        model.player?.items?.singleOrNull() == clip && MediaFixtures.frames >= 3 &&
            model.recent == listOf(second)
    }
    val previous = checkNotNull(MediaFixtures.session)
    tap(BACK)
    focus(favoriteKey(second.id))
    until("favorite playback released") { MediaFixtures.handles.get() == 0 }
    check(RecentHistory(activity).links() == listOf(second))
    home()
    painted(recentKey(second.id))
    tap(OK)
    painted(clip.at())
    check(nav.structure.file(key)?.entry == clip && MediaFixtures.session === previous)
    check(MediaFixtures.handles.get() == 0 && model.recent == listOf(second))
    tap(BACK)
    painted(recentKey(second.id))
    tap(OK)
    painted(clip.at())
    contextMenu()
    choose("hide")
    selected("cancel")
    choose("hide")
    painted(other.at())
    check(clip.at() !in nav.structure.nav && store.read().hidden.keys == setOf(second.id))
    check(nav.structure.recent(recentKey(second.id))?.entry == null)
    check(nav.structure.favorite(favoriteKey(second.id))?.entry == clip)
    check(store.read().favorites == moved && MediaFixtures.session === previous)
}

/** Menu.SIZE uses string resource IDs as choice keys and a separate index for the saved scale. */
internal suspend fun Driver.enlargeText() {
    val sizes = listOf(R.string.text_normal, R.string.text_large, R.string.text_xlarge)
    val before = model.prefs
    check(before.scale < sizes.lastIndex)
    choose("SIZE")
    until("current text size") {
        menu == "SIZE" && option?.id == sizes[before.scale].toString() && option?.tick == true
    }
    choose(R.string.text_xlarge.toString())
    until("large text saved and focus restored") {
        menu == "SETTINGS" && option?.id == "SIZE" && model.prefs.scale == sizes.lastIndex
    }
    check(PreferenceStore(activity).read() == before.copy(scale = sizes.lastIndex))
}

private suspend fun Driver.settings() {
    val items = List(12) { film("Clip-$it") }
    load(listOf(disk(items)), driveFirst(SectionView.LIST))
    painted(items.first().at())
    tap(UP)
    focus(NOTIFY)
    tap(RIGHT)
    focus(SETTINGS)
    tap(OK)
    selected("APPS")
    choose("SETTINGS")
    enlargeText()
    choose("THEME")
    choose("LIGHT")
    selected("THEME")
    check(model.prefs.mode == Mode.LIGHT)
    choose("LANGUAGE")
    choose("languk")
    selected("LANGUAGE")
    check(model.prefs.language == "uk")
    choose("LANGUAGE")
    selected("languk")
    tap(UP)
    selected("langru")
    tap(BACK)
    selected("LANGUAGE")
    check(model.prefs.language == "uk")
    choose("SECTIONS")
    choose(DISK)
    choose("limit")
    selected("all")
    tap(DOWN)
    selected("count")
    tap(RIGHT)
    tap(OK)
    selected("limit")
    check(model.prefs.sections.limits[DISK] == 7)
    choose("COMPACT")
    selected(DISK)
    tap(BACK)
    selected("SECTIONS")
    val saved = PreferenceStore(activity).read()
    check(saved == model.prefs && saved.sections.views[DISK] == SectionView.COMPACT)
    hold(DOWN, 1_800)
    selected("ABOUT")
    val before = settingsWindow()
    check(before.first > 0)
    tap(OK)
    selected("github")
    tap(BACK)
    selected("ABOUT")
    check(settingsWindow() == before) { "settings_viewport_shift" }
    home()
    painted(items.first().at())
    check((nav.structure.row(key) as SectionRow.Files).compact)
    check(items[6].at() in nav.structure.nav && items[7].at() !in nav.structure.nav)
    check(moreKey(DISK) in nav.structure.nav)
}

private suspend fun Driver.settingsWindow(): Pair<Int, Int> {
    until("last settings row fully visible") {
        val list = HomePaint.options ?: return@until false
        val viewport = list.layoutInfo
        menu == "SETTINGS" && !list.isScrollInProgress && viewport.visibleItemsInfo.any {
            it.key == "ABOUT" && it.offset >= viewport.viewportStartOffset &&
                it.offset + it.size <= viewport.viewportEndOffset
        }
    }
    val list = checkNotNull(HomePaint.options)
    return list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset
}

private suspend fun Driver.feeds() {
    val feed = FeedFixture.FEED
    FeedFixture.enabled = true
    val layout = SectionSettings(order = listOf(feed), views = mapOf(feed to SectionView.COMPACT),
        thumbnails = setOf(feed))
    load(emptyList(), Preferences(language = "en", sections = layout))
    focus(PIN)
    tap(MENU)
    choose("SETTINGS")
    choose("CHANNELS")
    choose(feed)
    until("channel enabled") { option?.id == feed && option?.tick == true }
    home()
    fun card(number: Int) = Program.keyOf(feed, "$feed:card:$number")
    painted(card(1))
    until("square poster drawn") { HomePaint.picture?.let { it.first == it.second } == true }
    check(model.thumbnails.peek(checkNotNull(nav.structure.program(card(7))), true) == null)
    repeat(6) { tap(RIGHT) }
    painted(card(7))
    until("wide poster drawn") { HomePaint.picture?.let { it.first > it.second } == true }
    val program = checkNotNull(nav.structure.program(key))
    val cached = checkNotNull(model.thumbnails.peek(program, true))
    tap(MENU)
    selected("APPS")
    check(model.thumbnails.peek(program, true) === cached)
    tap(BACK)
    painted(card(7))
    FeedFixture.removeFirst()
    until("feed updated") { nav.structure.program(card(1)) == null && nav.structure.program(card(2)) != null }
    painted(card(7))
    check(model.thumbnails.peek(checkNotNull(nav.structure.program(key)), true) === cached)

    val commands = mutableListOf<String>()
    model.fixturePlaying(NowPlaying("Test", "Session", true,
        previous = { commands.add("previous") },
        toggle = {
            commands.add("pause")
            model.fixturePlaying(model.playing?.copy(playing = false))
        },
        next = { commands.add("next") }))
    until("media controls") { "prev" in nav.structure.nav }
    tap(UP)
    focus("prev")
    tap(OK)
    tap(RIGHT)
    focus("play")
    tap(OK)
    until("paused widget") { (nav.structure.row(key) as? SectionRow.Media)?.session?.playing == false }
    tap(RIGHT)
    focus("next")
    tap(OK)
    check(commands == listOf("previous", "pause", "next"))
    tap(DOWN)
    painted(card(7))
    model.fixturePlaying(null)
    until("media controls removed") { "play" !in nav.structure.nav }
    painted(card(7))
    FeedFixture.enabled = false
    model.feeds.refresh()
    focus(PIN)
    check(card(7) !in nav.structure.nav && model.selectedChannels.isEmpty())
}

private suspend fun Driver.applications() {
    load(emptyList())
    addSampleApp()
    focus(PIN)
    tap(MENU)
    choose("APPS")
    selected(receiverId)
    check(choices.single().app?.id == receiverId)
    contextMenu()
    choose("pin")
    selected(receiverId)
    check(model.prefs.favorites == listOf(receiverId))
    tap(BACK)
    selected("APPS")
    tap(BACK)
    focus(favoriteKey(receiverId))
    expectRecipient("launch") { tap(OK) }
    focus(favoriteKey(receiverId))

    tap(MENU)
    choose("SETTINGS")
    choose("SHORTCUTS")
    choose("add")
    selected("cancel")
    tap(DOWN)
    selected("cancel")
    check(model.prefs.shortcuts.isEmpty())
    tap(SHORTCUT)
    choose("app:$receiverId")
    selected("button:$SHORTCUT")
    check(PreferenceStore(activity).shortcutMap() == mapOf(SHORTCUT to receiverId))
    home()
    expectRecipient("launch") { tap(SHORTCUT) }
    focus(favoriteKey(receiverId))
    tap(MENU)
    choose("SETTINGS")
    choose("SHORTCUTS")
    choose("button:$SHORTCUT")
    choose("remove")
    until("shortcut removed") {
        model.prefs.shortcuts.isEmpty() && choices.none { it.id == "button:$SHORTCUT" }
    }
    check(PreferenceStore(activity).shortcutMap().isEmpty())
    home()
    focus(favoriteKey(receiverId))
}

private suspend fun Driver.openWith() {
    val source = "smb:" + MediaFixtures.SHARE
    val clip = MediaFixtures.entry(activity, "tracks.mp4").copy(id = "$source/tracks.mp4")
    val drive = disk(listOf(clip), source).copy(sourceToken = "A".repeat(43))
    load(listOf(drive), Preferences(language = "en", sections = SectionSettings(order = listOf(source))))
    painted(clip.at(source))
    contextMenu()
    choose("open_with")
    selected(receiverId)
    check(choices.map { it.id } == listOf(receiverId, "cancel"))
    tap(BACK)
    selected("open_with")
    check(MediaFixtures.handles.get() == 0)
    choose("open_with")
    selected(receiverId)
    // An open chooser must not launch stale data if the source changes under it.
    val changed = clip.copy(modified = clip.modified + 1)
    model.fixtureVolumes(listOf(drive.copy(entries = listOf(changed))))
    until("file replaced under chooser") { nav.structure.file(key)?.entry == changed }
    tap(OK)
    selected("open_with")
    check(MediaFixtures.handles.get() == 0)
    tap(BACK)
    painted(changed.at(source))
    contextMenu()
    choose("open_with")
    selected(receiverId)
    expectRecipient("media") { tap(OK) }
    painted(changed.at(source))
    until("all shared handles released") { MediaFixtures.handles.get() == 0 }
    check(model.recent.isEmpty())
}
