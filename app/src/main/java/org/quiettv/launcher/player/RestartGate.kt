package org.quiettv.launcher.player

/** READY can precede the first frame or follow it. Failures before either leave the old mark intact. */
internal class RestartGate(val requested: Boolean, private val clear: () -> Unit) {
    private var ready = false
    private var frame = false
    var canWrite = !requested
        private set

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
