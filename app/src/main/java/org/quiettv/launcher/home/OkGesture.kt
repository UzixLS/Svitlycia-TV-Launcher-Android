package org.quiettv.launcher.home

/** A gesture retains ownership until key-up, even if a different panel gets focus. */
internal class OkGesture(
    private val timeoutMs: Long,
    private var onTap: (() -> Unit)?,
    private var onHold: (() -> Unit)?,
) {
    fun cancel() {
        onTap = null
        onHold = null
    }

    fun advance(elapsedMs: Long, released: Boolean = false) {
        if (elapsedMs < timeoutMs && !released) return
        val action = if (elapsedMs >= timeoutMs) onHold else onTap
        cancel()
        action?.invoke()
    }
}
