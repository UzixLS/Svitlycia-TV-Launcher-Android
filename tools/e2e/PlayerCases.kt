package org.quiettv.launcher.e2e

import android.os.SystemClock
import android.view.KeyEvent.KEYCODE_BACK
import android.view.KeyEvent.KEYCODE_DPAD_CENTER
import android.view.KeyEvent.KEYCODE_DPAD_DOWN
import android.view.KeyEvent.KEYCODE_DPAD_LEFT
import android.view.KeyEvent.KEYCODE_DPAD_RIGHT
import android.view.KeyEvent.KEYCODE_DPAD_UP
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlin.math.abs
import kotlinx.coroutines.delay
import org.quiettv.launcher.data.Volume
import org.quiettv.launcher.data.VolumeStatus
import org.quiettv.launcher.home.Item
import org.quiettv.launcher.player.Playback
import org.quiettv.launcher.prefs.Preferences
import org.quiettv.launcher.prefs.SectionSettings

private const val MEDIA_SECTION = "smb:" + MediaFixtures.SHARE

/** Load only the disk. Playback, pausing, seeking and track changes must come from the remote. */
private suspend fun Driver.openMedia(vararg names: String): String {
    val entries = names.map { MediaFixtures.entry(activity, it) }
    val disk = Volume(MEDIA_SECTION, "Test media", VolumeStatus.READY, entries)
    load(listOf(disk), Preferences(language = "en", sections = SectionSettings(listOf(disk.id))))
    val first = Item.keyOf(disk.id, entries.first().id)
    until("player_focus") { key == first }
    tap(KEYCODE_DPAD_CENTER)
    return first
}

private suspend fun Driver.exitMedia(origin: String) {
    tap(KEYCODE_BACK)
    until("player_back") {
        model.player == null && key == origin && MediaFixtures.session?.engine == null &&
            MediaFixtures.handles.get() == 0
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
internal fun ExoPlayer.audioBuffers(): Int = audioDecoderCounters?.run {
    ensureUpdated()
    renderedOutputBufferCount
} ?: 0

@androidx.annotation.OptIn(UnstableApi::class)
internal fun ExoPlayer.videoFrames(): Int = videoDecoderCounters?.run {
    ensureUpdated()
    renderedOutputBufferCount
} ?: 0

private suspend fun Driver.running(video: Boolean = true, index: Int = 0): Playback {
    until("player_decode", 15_000) {
        val session = MediaFixtures.session
        val player = session?.engine
        session != null && session.index == index && !session.failed && player != null &&
            player.isPlaying && player.volume == 0f && player.audioFormat?.sampleMimeType == MimeTypes.AUDIO_AAC &&
            player.audioBuffers() > 0 && (!video || player.videoFrames() >= 3 && MediaFixtures.frames >= 3)
    }
    return checkNotNull(MediaFixtures.session)
}

private suspend fun Driver.pause(session: Playback) {
    tap(KEYCODE_DPAD_CENTER)
    until("player_paused") { session.engine?.playWhenReady == false && !session.playing }
}

internal suspend fun Driver.seekMovie(paused: Boolean, wire: Boolean = false) {
    val origin = if (wire) key.also { tap(KEYCODE_DPAD_CENTER) } else openMedia("seek.mp4")
    val session = running()
    val player = checkNotNull(session.engine)
    check(player.isCurrentMediaItemSeekable && player.duration in 1_199_000..1_201_000)
    if (paused) {
        pause(session)
        // Check the lower bound first, then an exact forward/backward correction.
        for ((keyCode, expected) in listOf(
            KEYCODE_DPAD_LEFT to 0L, KEYCODE_DPAD_RIGHT to 10_000L, KEYCODE_DPAD_LEFT to 0L,
        )) {
            tap(keyCode)
            until("seek_short") {
                player.playbackState == Player.STATE_READY && abs(player.currentPosition - expected) < 100 &&
                    abs(MediaFixtures.pts - expected) < 500
            }
            delay(450)
            check(!player.playWhenReady && abs(player.currentPosition - expected) < 100)
            check(MediaFixtures.input?.press == null && MediaFixtures.heldSteps.isEmpty())
        }
    }

    suspend fun motion(code: Int, duration: Long, repeated: Boolean) {
        val sign = if (code == KEYCODE_DPAD_RIGHT) 1 else -1
        val tag = if (sign > 0) "right" else "left"
        val from = player.currentPosition
        val rendered = player.videoFrames()
        MediaFixtures.beginHold()
        val began = SystemClock.uptimeMillis()
        var released = 0L
        var target = 0L
        var intermediate = 0
        var progressMoved = false
        var steps = emptyList<Long>()
        hold(code, duration, repeated) {
            // Never count frames delivered during the release gesture or its settling delay.
            released = SystemClock.uptimeMillis()
            target = session.position
            steps = MediaFixtures.heldSteps.toList()
            // A frame from the initial ten-second tap cannot prove that the hold continued.
            fun between(at: Long) = sign * (at - from) in 15_000..(sign * (target - from) - 3_000)
            progressMoved = MediaFixtures.progress.any(::between)
            val candidates = MediaFixtures.duringHold().count(::between)
            intermediate = minOf(candidates, (player.videoFrames() - rendered).coerceAtLeast(0))
        }
        val distance = sign * (target - from)
        metric("${tag}_frames", intermediate.toLong())
        metric("${tag}_held_ms", released - began)
        metric("${tag}_steps", steps.size.toLong())
        metric("${tag}_travel_ms", distance)

        check(MediaFixtures.input?.press == null) { "seek_still_held" }
        check(distance > 45_000 && target in 1 until player.duration - 1) { "seek_distance" }
        check(steps.size >= 4 && steps.all { sign * it > 0 } &&
            abs(steps.last()) >= abs(steps.first()) + 3_000) { "seek_acceleration" }
        check(progressMoved) { "seek_bar" }
        check(intermediate > 0) { "seek_intermediate_frame" }
        until("seek_last_frame", 12_000) {
            player.playbackState == Player.STATE_READY && abs(MediaFixtures.pts - target) < 1_500 &&
                abs(player.currentPosition - target) < 1_500 && MediaFixtures.progress.any { abs(it - target) < 1_500 }
        }
        metric("${tag}_settle_ms", SystemClock.uptimeMillis() - released)
        metric("${tag}_pts_error_ms", abs(MediaFixtures.pts - target))
        val settled = player.currentPosition
        val audio = player.audioBuffers()
        delay(570)
        check(!session.failed && player.playWhenReady == !paused && player.isPlaying == !paused)
        check(steps.size == MediaFixtures.heldSteps.size) { "seek_after_up" }
        if (paused) {
            check(abs(player.currentPosition - settled) < 100 && abs(MediaFixtures.pts - target) < 1_500)
        } else {
            check(player.currentPosition - settled in 100..2_500 && player.audioBuffers() > audio)
        }
    }

    motion(KEYCODE_DPAD_RIGHT, 3_150, true)
    motion(KEYCODE_DPAD_LEFT, 2_100, false)
    metric("delayed_reads", MediaFixtures.delayedReads.get().toLong())
    metric("buffering_deferrals", MediaFixtures.deferred.toLong())
    check(MediaFixtures.delayedReads.get() > 0 && MediaFixtures.deferred > 0) { "seek_buffering_not_exercised" }
    val saved = player.currentPosition
    exitMedia(origin)
    if (!paused) {
        tap(KEYCODE_DPAD_CENTER)
        val reopened = running()
        check(reopened !== session)
        until("seek_resume") {
            abs(MediaFixtures.pts - saved) < 2_500 &&
                abs(checkNotNull(reopened.engine).currentPosition - saved) < 2_500
        }
        exitMedia(origin)
    }
}

/** Only a completed video should lose its saved position. Do not start its neighbour. */
private suspend fun Driver.completion() {
    val clips = listOf("ending.mp4", "tracks.mp4").map { name ->
        MediaFixtures.entry(activity, name).copy(id = "$MEDIA_SECTION/$name")
    }
    val first = clips.first()
    val disk = Volume(MEDIA_SECTION, "Test media", VolumeStatus.READY, clips, sourceToken = "A".repeat(43))
    val origin = first.at(MEDIA_SECTION)
    val book = org.quiettv.launcher.player.PlaybackHistory.local(activity)
    load(listOf(disk), Preferences(language = "en", sections = SectionSettings(listOf(disk.id))))
    until("start at first movie") { key == origin }
    tap(KEYCODE_DPAD_CENTER)
    val initial = running()
    check(!book.hasPosition(first))
    tap(KEYCODE_DPAD_RIGHT)
    until("first interruption") { MediaFixtures.pts in 9_500..13_000 }
    pause(initial)
    val saved = checkNotNull(initial.engine).currentPosition
    exitMedia(origin)
    check(book.hasPosition(first))

    tap(KEYCODE_DPAD_CENTER)
    val resumed = running()
    until("resume after Back") { resumed !== initial && abs(MediaFixtures.pts - saved) < 1_500 }
    metric("resume_error_ms", abs(MediaFixtures.pts - saved))
    pause(resumed)
    exitMedia(origin)
    hold(KEYCODE_DPAD_CENTER, android.view.ViewConfiguration.getLongPressTimeout().toLong() + 180)
    until("watch from start option") { option?.id == "info" && choices.any { it.id == "start" } }
    check(book.hasPosition(first))
    choose("start")
    val replay = running()
    until("new opening frame") { replay !== resumed && MediaFixtures.pts in 0..2_500 && !book.hasPosition(first) }
    metric("restart_ms", MediaFixtures.pts)
    tap(KEYCODE_DPAD_RIGHT)
    until("last part") { MediaFixtures.pts in 9_500..14_000 }
    until("natural completion and return", 12_000) {
        model.player == null && replay.engine == null && key == origin && MediaFixtures.handles.get() == 0
    }
    check(MediaFixtures.pts in 14_500..15_100 && replay.current.id == first.id && !book.hasPosition(first))
    metric("ended_ms", MediaFixtures.pts)
}

private suspend fun Driver.chooseTrack() {
    val origin = openMedia("tracks.mp4")
    val session = running()
    val player = checkNotNull(session.engine)
    val input = checkNotNull(MediaFixtures.input)
    val choices = session.choices
    check(choices.size == 2 && choices.all { it.type == C.TRACK_TYPE_AUDIO && it.selectable })
    val old = choices.indexOfFirst { it.active }
    check(old in 0..1)
    val destination = 1 - old
    val previousLanguage = checkNotNull(player.audioFormat?.language)
    tap(KEYCODE_DPAD_UP)
    until("track_menu") { input.menuIndex == old }
    tap(if (destination == 1) KEYCODE_DPAD_DOWN else KEYCODE_DPAD_UP)
    until("track_focus") { input.menuIndex == destination }
    tap(KEYCODE_DPAD_CENTER)
    fun changed() = session.choices.getOrNull(destination)?.active == true &&
        player.audioFormat?.language?.let { it != previousLanguage } == true
    until("track_selected") { input.menuIndex == null && changed() && player.isPlaying }
    val before = player.audioBuffers()
    until("track_pcm") { player.audioBuffers() > before }
    val start = player.currentPosition
    tap(KEYCODE_DPAD_RIGHT)
    until("track_after_seek") {
        MediaFixtures.pts - start in 9_000..12_500 && player.isPlaying && changed()
    }
    tap(KEYCODE_DPAD_UP)
    until("track_reopen") { input.menuIndex == destination }
    tap(KEYCODE_BACK)
    until("track_close") { input.menuIndex == null && model.player != null }
    exitMedia(origin)
}

private suspend fun Driver.audioQueue() {
    val origin = openMedia("long.m4a", "short.m4a", "next.m4a")
    val session = running(video = false)
    val player = checkNotNull(session.engine)
    val start = player.currentPosition
    hold(KEYCODE_DPAD_RIGHT, 1_200)
    until("audio_hold") { player.currentPosition > start + 15_000 && player.isPlaying }
    check(session.index == 0 && MediaFixtures.input?.press == null)
    val forward = player.currentPosition
    hold(KEYCODE_DPAD_LEFT, 850, false)
    until("audio_rewind") { player.currentPosition < forward - 9_000 && player.isPlaying }
    check(session.index == 0)
    tap(KEYCODE_DPAD_RIGHT)
    running(video = false, index = 1)
    // The short track must end on its own and start the next file in this directory.
    running(video = false, index = 2)
    tap(KEYCODE_DPAD_LEFT)
    running(video = false, index = 1)
    exitMedia(origin)
}

private suspend fun Driver.photos() {
    val origin = openMedia("wide.png", "tall.png")
    val wide = Triple("wide.png", 320, 180)
    val tall = Triple("tall.png", 180, 320)
    until("photo_wide") { MediaFixtures.photo == wide }
    tap(KEYCODE_DPAD_RIGHT)
    until("photo_tall") { MediaFixtures.photo == tall }
    tap(KEYCODE_DPAD_LEFT)
    until("photo_previous") { MediaFixtures.photo == wide }
    exitMedia(origin)
}

private suspend fun Driver.missingFile() {
    val origin = openMedia("missing.mp4")
    until("player_missing", 12_000) {
        val session = MediaFixtures.session
        session?.failed == true && session.engine?.playerError != null &&
            MediaFixtures.missingOpens.get() > 0 && MediaFixtures.errorVisible
    }
    MediaFixtures.restored = true
    tap(KEYCODE_DPAD_CENTER)
    val recovered = running()
    check(recovered.engine?.playerError == null && !MediaFixtures.errorVisible)
    exitMedia(origin)
    sequenceRetry()
}

private suspend fun Driver.decoderFailure() {
    fun flag(name: String, on: Boolean) = metric("decoder_$name", if (on) 1L else 0L)
    val origin = openMedia("tracks.mp4")
    val session = running()
    val player = checkNotNull(session.engine)
    tap(KEYCODE_DPAD_RIGHT)
    until("decoder_prime") { MediaFixtures.pts in 9_000..15_000 && player.isPlaying }
    val first = MediaFixtures.pts
    until("decoder_moving") { MediaFixtures.pts > first + 100 && player.videoFrames() >= 3 }
    metric("decoder_frames_before", minOf(MediaFixtures.frames, player.videoFrames()).toLong())
    val language = checkNotNull(player.audioFormat?.language)
    MediaFixtures.armed = true
    until("decoder_error") { MediaFixtures.errors > 0 }
    flag("injected", MediaFixtures.faultConfirmed)
    flag("hardware", MediaFixtures.hardware)
    flag("software", MediaFixtures.software)
    flag("software_supported", MediaFixtures.softwareSupported)
    flag("fallback_expected", MediaFixtures.expectFallback)
    check(MediaFixtures.faultConfirmed && MediaFixtures.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED)
    check(MediaFixtures.hardware != MediaFixtures.software)
    check(MediaFixtures.errorPosition > 8_000)
    var manual = false
    if (!MediaFixtures.expectFallback) {
        // A software-only emulator must show the error and wait for an explicit retry.
        until("decoder_error_ui") { session.failed && MediaFixtures.errorVisible && player.playerError != null }
        delay(350)
        check(MediaFixtures.errorVisible && MediaFixtures.nextSoftware == null && !player.playWhenReady)
        tap(KEYCODE_DPAD_CENTER)
        manual = true
    }
    flag("manual_retry", manual)
    fun freshFrames() = minOf(MediaFixtures.frames - MediaFixtures.framesBeforeError, player.videoFrames())
    until(if (manual) "decoder_manual" else "decoder_fallback", 15_000) {
        player.isPlaying && player.playerError == null && !MediaFixtures.errorVisible &&
            MediaFixtures.nextSoftware != null && freshFrames() >= 3 &&
            abs(MediaFixtures.pts - MediaFixtures.errorPosition) < 2_500 &&
            abs(player.currentPosition - MediaFixtures.errorPosition) < 2_500 &&
            player.audioFormat?.language == language
    }
    flag("software_after", MediaFixtures.nextSoftware == true)
    flag("error_ui", MediaFixtures.errorShown)
    metric("decoder_frames_after", freshFrames().toLong())
    metric("decoder_resume_error_ms", abs(MediaFixtures.pts - MediaFixtures.errorPosition))
    val before = player.audioBuffers()
    until("decoder_audio") { player.audioBuffers() > before }
    metric("decoder_audio_buffers", (player.audioBuffers() - before).toLong())
    metric("decoder_errors", MediaFixtures.errors.toLong())
    check(MediaFixtures.nextSoftware == (MediaFixtures.software || MediaFixtures.expectFallback))
    check(!session.failed && MediaFixtures.errorShown == manual && MediaFixtures.errors == 1)
    exitMedia(origin)
}

internal val playerCases: Map<String, suspend Driver.() -> Unit> = mapOf(
    "player_seek" to { seekMovie(paused = true) },
    "player_playing" to { seekMovie(paused = false) },
    "player_tracks" to { chooseTrack() },
    "player_audio" to { audioQueue() },
    "player_photos" to { photos() },
    "player_error" to { missingFile() },
    "player_decoder" to { decoderFailure() },
    "player_completion" to { completion() },
    "player_folder_sequence" to { networkSequence(recursive = false) },
    "player_smb_sequence" to { networkSequence(recursive = true) },
    "player_tree_sequence" to { treeSequence() },
    "player_file_sequence" to { fileSequence() },
    "player_audio_sequence" to { audioSequence() },
    "player_software" to {
        MediaFixtures.softwareOnly = true
        decoderFailure()
        check(MediaFixtures.software)
    },
)
