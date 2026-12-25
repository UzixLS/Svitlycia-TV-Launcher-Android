package org.quiettv.launcher.player

/** Confirmation belongs to a single explicit open, across preparation retries and buffering. */
internal class OpenGate {
    private var pending = false
    private var frame = false
    private var sound = false

    fun start(explicit: Boolean) {
        pending = explicit
        preparing()
    }

    fun preparing() {
        frame = false
        sound = false
    }

    fun rendered(video: Boolean) {
        if (video) frame = true else sound = true
    }

    /** Sound alone is sufficient only for an audio recording or audio-only broadcast. */
    fun consume(playing: Boolean, video: Boolean, audioOnly: Boolean): Boolean {
        if (!pending || !playing) return false
        val confirmed = if (video) frame else audioOnly && sound
        if (!confirmed) return false
        pending = false
        return true
    }
}
