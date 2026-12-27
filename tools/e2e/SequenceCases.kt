package org.quiettv.launcher.e2e

import android.view.KeyEvent.KEYCODE_BACK as BACK
import android.view.KeyEvent.KEYCODE_DPAD_CENTER as OK
import android.view.KeyEvent.KEYCODE_DPAD_DOWN as DOWN
import android.view.KeyEvent.KEYCODE_MENU as MENU
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.Volume
import org.quiettv.launcher.data.VolumeStatus
import org.quiettv.launcher.favorites.Favorites
import org.quiettv.launcher.home.Item
import org.quiettv.launcher.home.PIN
import org.quiettv.launcher.home.favoriteKey
import org.quiettv.launcher.home.moreKey
import org.quiettv.launcher.network.NetworkOptions
import org.quiettv.launcher.prefs.Preferences
import org.quiettv.launcher.prefs.SectionSettings
import org.quiettv.launcher.prefs.SectionView
import org.quiettv.launcher.recent.RecentHistory

private suspend fun Driver.playInOrder(tree: Boolean = false, type: String? = null) {
    contextMenu()
    choose(if (tree) "sequence_tree" else "sequence")
    if (type != null) {
        until("sequence type menu") {
            choices.any { it.id == "sequence_video" } && choices.any { it.id == "sequence_audio" }
        }
        choose("sequence_$type")
    }
}

private fun Driver.checkOrder(vararg expected: Entry) {
    val active = checkNotNull(model.player)
    check(active.playAll && active.items.drop(active.startIndex).map { it.id } == expected.map { it.id })
}

/** Match both the selected ID and output from the corresponding encoded source. */
@androidx.annotation.OptIn(UnstableApi::class)
private suspend fun Driver.decoded(id: String, width: Int? = null): Long {
    var buffers = 0L
    until("sequence decoded " + id.substringAfterLast('/'), 15_000) {
        val session = MediaFixtures.session ?: return@until false
        val player = session.engine ?: return@until false
        if (model.player?.playAll != true || session.current.id != id || !player.isPlaying) return@until false
        check(!session.failed && player.volume == 0f)
        buffers = player.audioBuffers().toLong()
        val picture = when (width) {
            null -> player.videoFormat == null && player.currentPosition > 100
            else -> player.videoFormat?.width == width && player.videoFrames() >= 3 &&
                (width == 160 || MediaFixtures.lastFrame(width) >= 80)
        }
        buffers > 0 && player.audioFormat?.sampleMimeType == MimeTypes.AUDIO_AAC && picture
    }
    return buffers
}

private suspend fun Driver.returnedTo(origin: String, favorite: Boolean = false) {
    until("sequence closed", 15_000) {
        model.player == null && MediaFixtures.session?.engine == null && MediaFixtures.handles.get() == 0
    }
    // An ended player and an unchanged navigation key can both precede focus returning to Home.
    if (!Scene.browsing) metric("composition_pending", 1)
    if (!Scene.catalogFocus) metric("focus_pending", 1)
    if (favorite) focus(origin) else painted(origin)
}

private fun Driver.completedClips() {
    // PTS comes from the actual output callbacks, independently of navigation and queue state.
    metric("part_two_ms", MediaFixtures.lastFrame(192))
    metric("part_ten_ms", MediaFixtures.lastFrame(224))
    check(MediaFixtures.lastFrame(192) in 2_500..3_050 && MediaFixtures.lastFrame(224) in 3_500..4_050)
}

/** The profile and lazy folder traversal are real. Only directory rows and file bytes are local. */
internal suspend fun Driver.networkSequence(recursive: Boolean) {
    val volume = "smb:" + MediaFixtures.SHARE
    val origin = Item.keyOf(volume, "$volume/Series")
    val a = "part2.mp4" to MediaFixtures.entry(activity, "part2.mp4").size
    val b = "part10.mp4" to MediaFixtures.entry(activity, "part10.mp4").size
    val first = if (recursive) "Series/Disc 2" else "Series"
    val second = if (recursive) "Series/Disc 10" else "Series"
    Share.sequence = buildMap {
        put("", listOf("Series" to null))
        if (recursive) {
            put("Series", listOf("Disc 10" to null, "Disc 2" to null))
            put(first, listOf(a))
            put(second, listOf(b))
        } else {
            put("Series", listOf(b, "Unopened" to null, a))
        }
    }
    Share.port = 18445
    Share.online = true
    load(emptyList(), Preferences(language = "en", sections = SectionSettings(order = listOf(volume))))
    model.network.save(NetworkOptions(MediaFixtures.SHARE, "Episodes",
        "smb://127.0.0.1:${Share.port}/MEDIA", "", true), charArrayOf(), test = true)
    until("closed network folder") { nav.structure.file(origin)?.entry?.status == VolumeStatus.SCANNING }
    home()
    painted(origin)
    check(Share.listed.all { it.isEmpty() })
    if (!recursive) emptyDirectory(origin)
    playInOrder(tree = recursive, type = if (recursive) "video" else null)
    decoded("$volume/$first/${a.first}", 192)
    check(first in Share.listed && (!recursive || second !in Share.listed))
    decoded("$volume/$second/${b.first}", 224)
    if (recursive) {
        val frame = CompletableDeferred<Boolean>()
        Scene.nextHomeFrame = frame
        val focused = withTimeout(15_000) { frame.await() }
        metric("frame_focus", if (focused) 1 else 0)
        check(focused && model.player == null && key == origin && menu == null && panel == null)
    } else returnedTo(origin)
    completedClips()
    val folders = Share.listed.filter { it.isNotEmpty() }.distinct()
    check(folders == listOf("Series", first, second).distinct())
    metric("folders_read", folders.size.toLong())
    check(nav.structure.file(origin)?.expanded == false)
    if (recursive) cancelDuringNextFolder(origin, second)
}

/** Hold the response to the next directory until Back has already closed the session. */
private suspend fun Driver.cancelDuringNextFolder(origin: String, second: String) {
    val waiting = CountDownLatch(1)
    val resume = CountDownLatch(1)
    val finished = CountDownLatch(1)
    Share.beforeDirectory = { path ->
        if (path == second) {
            waiting.countDown()
            try {
                check(resume.await(15, TimeUnit.SECONDS))
            } finally {
                finished.countDown()
            }
        }
    }
    try {
        val presses = Scene.catalogPresses
        playInOrder(tree = true, type = "video")
        check(Scene.catalogPresses == presses + 1)
        metric("reopen_press", 1)
        until("waiting for next SMB folder", 15_000) {
            waiting.count == 0L && model.player != null && MediaFixtures.session?.awaitingQueue == true
        }
        val session = MediaFixtures.session
        tap(BACK)
        returnedTo(origin)
        resume.countDown()
        until("SMB read finished") { finished.count == 0L }
        repeat(5) {
            kotlinx.coroutines.delay(60)
            check(model.player == null && MediaFixtures.session === session && MediaFixtures.handles.get() == 0)
        }
        metric("cancelled_folder", 1)
    } finally {
        resume.countDown()
        Share.beforeDirectory = null
    }
}

private suspend fun Driver.emptyDirectory(origin: String) {
    val full = checkNotNull(Share.sequence)
    Share.sequence = full + ("Series" to emptyList<Pair<String, Long?>>())
    try {
        playInOrder()
        until("empty folder returns to command") {
            check(model.player == null && MediaFixtures.session == null)
            "Series" in Share.listed && option?.id == "sequence"
        }
        check(model.recent.isEmpty())
        tap(BACK)
        painted(origin)
    } finally {
        Share.sequence = full
    }
}

/** Hidden neighbours stay excluded, even when the last eligible movie is beyond More. */
internal suspend fun Driver.fileSequence() {
    val earlier = MediaFixtures.entry(activity, "ending.mp4")
    val a = MediaFixtures.entry(activity, "part2.mp4")
    val hidden = MediaFixtures.entry(activity, "tracks.mp4")
    val b = MediaFixtures.entry(activity, "part10.mp4")
    val source = disk(listOf(earlier, a, hidden, b))
    load(listOf(source), driveFirst(SectionView.LIST, limit = 2))
    painted(earlier.at())
    tap(DOWN)
    tap(DOWN)
    focus(moreKey(DISK))
    tap(OK)
    painted(hidden.at())
    contextMenu()
    choose("hide")
    until("hide confirmation") { option?.id == "cancel" }
    choose("hide")
    painted(b.at())
    check(model.prefs.hidden.keys == setOf(checkNotNull(Favorites.entry(source, hidden)).id))
    home()
    painted(earlier.at())
    tap(DOWN)
    painted(a.at())
    check(b.at() !in nav.structure.nav && moreKey(DISK) in nav.structure.nav)
    playInOrder()
    decoded(a.id, 192)
    checkOrder(a, b)
    val first = checkNotNull(Favorites.entry(source, a))
    val last = checkNotNull(Favorites.entry(source, b))
    until("first movie recorded") { model.recent == listOf(first) }
    decoded(b.id, 224)
    until("automatic movie recorded") { model.recent == listOf(last, first) }
    returnedTo(a.at())
    completedClips()
    val records = RecentHistory(activity).links()
    check(records == listOf(last, first))
    metric("recorded_movies", records.size.toLong())
    check(b.at() !in nav.structure.nav && moreKey(DISK) in nav.structure.nav)

    // Start from the older of two history entries. The reference order changes during playback.
    tap(MENU)
    choose("RECENT")
    until("recent last played") { option?.id == last.id }
    tap(DOWN)
    until("older recent movie") { option?.id == first.id }
    playInOrder()
    decoded(a.id, 192)
    checkOrder(a, b)
    until("history reordered") { model.recent == listOf(first, last) }
    tap(BACK)
    until("history focus preserved") {
        menu == "RECENT" && option?.id == first.id && model.player == null && MediaFixtures.handles.get() == 0
    }
}

/** An unsuccessful second movie must neither enter history nor move the retry back to the first. */
internal suspend fun Driver.sequenceRetry() {
    val a = MediaFixtures.entry(activity, "part2.mp4")
    val missing = MediaFixtures.entry(activity, "missing.mp4")
    val source = disk(listOf(a, missing))
    val first = checkNotNull(Favorites.entry(source, a))
    val second = checkNotNull(Favorites.entry(source, missing))
    val failures = MediaFixtures.missingOpens.get()
    MediaFixtures.restored = false
    model.fixtureVolumes(listOf(source))
    until("retry catalogue") { a.at() in nav.structure.nav }
    home()
    focus(PIN)
    tap(DOWN)
    painted(a.at())
    playInOrder()
    decoded(a.id, 192)
    checkOrder(a, missing)
    until("second movie failed", 15_000) {
        val session = MediaFixtures.session
        session?.current?.id == missing.id && session.failed && MediaFixtures.errorVisible &&
            MediaFixtures.missingOpens.get() > failures
    }
    check(model.recent.firstOrNull() == first && second !in model.recent)
    metric("second_missing", (MediaFixtures.missingOpens.get() - failures).toLong())
    val before = MediaFixtures.frames
    MediaFixtures.restored = true
    tap(OK)
    decoded(missing.id, 160)
    until("retry recorded") {
        MediaFixtures.frames - before >= 3 && !MediaFixtures.errorVisible && model.recent.take(2) == listOf(second, first)
    }
    metric("retried_movie_frames", (MediaFixtures.frames - before).toLong())
    tap(BACK)
    returnedTo(a.at())
}

private suspend fun Driver.audioPair(first: Entry, second: Entry) {
    metric("first_audio_buffers", decoded(first.id))
    checkOrder(first, second)
    metric("next_audio_buffers", decoded(second.id))
    tap(BACK)
}

/** Files in the current folder precede descendants, even when folders are listed first. */
internal suspend fun Driver.treeSequence() {
    fun file(parent: String, name: String) = MediaFixtures.entry(activity, name).copy(id = "$parent/$name")
    val a = file("Series", "part2.mp4")
    val b = file("Series/Disc 2/Bonus", "part10.mp4")
    val last = file("Series/Disc 10", "ending.mp4")
    val song = file("Series", "short.m4a")
    val next = file("Series/Disc 2", "next.m4a")
    val root = folder("Series",
        folder("Series/Disc 2", folder("Series/Disc 2/Bonus", b), next),
        folder("Series/Disc 10", last), a, file("Series", "wide.png"), song)
    val source = disk(listOf(root))
    val favorite = favoriteKey(checkNotNull(Favorites.entry(source, root)).id)
    load(listOf(source))
    focus(PIN)
    tap(DOWN)
    painted(root.at())
    contextMenu()
    choose("pin")
    painted(root.at())
    playInOrder(tree = true, type = "video")
    decoded(a.id, 192)
    checkOrder(a, b, last)
    decoded(b.id, 224)
    decoded(last.id, 160)
    completedClips()
    tap(BACK)
    returnedTo(root.at())
    home()
    focus(favorite)
    playInOrder(tree = true, type = "audio")
    audioPair(song, next)
    returnedTo(favorite, favorite = true)
    staleSelection(source, favorite)
}

/** Changing the contents under the same drive and folder IDs is as significant as detaching it. */
private suspend fun Driver.staleSelection(source: Volume, favorite: String) {
    val previous = MediaFixtures.session
    val history = model.recent
    val root = source.entries.single()
    val replacement = root.copy(children = root.children.map {
        if (it.kind == Kind.VIDEO) it.copy(modified = it.modified + 1) else it
    })
    val changed = source.copy(entries = listOf(replacement))
    for (next in listOf(listOf(changed), emptyList<Volume>())) {
        contextMenu()
        choose("sequence_tree")
        until("choose type before drive change") { option?.id == "sequence_video" }
        model.fixtureVolumes(next)
        until("drive changed during type selection") {
            model.volumes == next && nav.structure.favorite(favorite)?.entry == next.singleOrNull()?.entries?.single()
        }
        tap(OK)
        until("stale plan rejected") {
            check(model.player == null && MediaFixtures.session === previous)
            option?.id == "sequence_tree"
        }
        tap(BACK)
        focus(favorite)
        check(model.recent == history && MediaFixtures.handles.get() == 0)
        model.fixtureVolumes(listOf(source))
        until("original drive restored") { nav.structure.favorite(favorite)?.entry == root }
    }
}

internal suspend fun Driver.audioSequence() {
    val photo = MediaFixtures.entry(activity, "wide.png")
    val prior = MediaFixtures.entry(activity, "long.m4a")
    val song = MediaFixtures.entry(activity, "short.m4a")
    val next = MediaFixtures.entry(activity, "next.m4a")
    load(listOf(disk(listOf(photo, prior, song, next))), driveFirst(SectionView.LIST))
    painted(photo.at())
    contextMenu()
    check(choices.none { it.id.startsWith("sequence") })
    tap(BACK)
    painted(photo.at())
    tap(DOWN)
    painted(prior.at())
    tap(DOWN)
    painted(song.at())
    playInOrder()
    audioPair(song, next)
    returnedTo(song.at())
}
