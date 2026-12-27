package org.quiettv.launcher.player

/** READY can precede the first frame or follow it. Failures before either leave the old mark intact. */
internal class RestartGate(val requested: Boolean, private val clear: () -> Unit) {
    private var ready = false
    private var frame = false
    var canWrite = !requested
        private set

    /** A new item starts at zero. Retrying before its first output must not restore an
     * older bookmark. Once playback has started, a retry resumes the new position. */
    fun forSequence(changed: Boolean): RestartGate = when {
        changed -> RestartGate(true, clear)
        requested && canWrite -> RestartGate(false, clear)
        else -> this
    }

    fun preparing() {
        ready = false
        frame = false
    }

    fun ready() {
        ready = true
        commit()
    }

    fun frame() {
        frame = true
        commit()
    }

    private fun commit() {
        if (ready && frame && !canWrite) {
            canWrite = true
            clear()
        }
    }
}
