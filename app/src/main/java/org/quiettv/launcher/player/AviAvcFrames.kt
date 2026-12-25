package org.quiettv.launcher.player

/**
 * AVI chunks have decode-order time slots, not the presentation timestamps
 * used by other AVC containers. Some decoders return a permutation of these
 * slots in display order, possibly with several delayed references (B-pyramid).
 * Only use slots submitted in the same codec epoch. Discard gaps at the first
 * picture after a flush, on skipped input, or when the codec supplies its own
 * clock. No elementary stream or sample queue is modified.
 */
internal class AviAvcFrames {
    private val slots = ArrayDeque<Long>()
    private val pending = ArrayDeque<Long>()
    private var started = false

    fun reset() {
        slots.clear()
        pending.clear()
        started = false
    }

    fun queue(pts: Long) {
        if (slots.size >= 64 || slots.lastOrNull()?.let { pts <= it } == true) reset()
        if (pts < 0) return
        slots.addLast(pts)
        pending.addLast(pts)
    }

    fun output(pts: Long): Long {
        val idx = pending.indexOf(pts)
        if (idx < 0) {
            reset()
            return pts
        }
        // AVC allows up to 16 reference pictures. A gap growing beyond this
        // window is missing output, not a reorder that can be reconciled.
        if (!started || idx > 16 || pts - pending.first() > 900_000L) {
            repeat(idx) {
                pending.removeFirst()
                slots.removeFirst()
            }
            started = true
            pending.removeFirst()
            slots.removeFirst()
            return pts
        }
        pending.removeAt(idx)
        return slots.removeFirst()
    }
}
