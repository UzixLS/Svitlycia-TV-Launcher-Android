package org.quiettv.launcher.player

import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind

internal const val RESUME_TTL_MS = 24 * 60 * 60 * 1000L
internal const val LONG_AUDIO_MS = 30 * 60 * 1000L
internal const val HOLD_MS = 400L
internal const val SEEK_REPEAT_MS = 240L

internal data class Bookmark(
    val position: Long,
    val savedAt: Long,
    val size: Long,
    val modified: Long,
    val duration: Long,
) {
    fun canResume(kind: Kind, now: Long, size: Long, modified: Long, duration: Long): Boolean =
        resumable(kind, duration) && position in 1 until duration &&
            this.size == size && this.modified == modified && this.duration == duration &&
            now - savedAt in 0 until RESUME_TTL_MS
}

internal fun resumable(kind: Kind, duration: Long): Boolean =
    kind == Kind.VIDEO || (kind == Kind.AUDIO && duration > LONG_AUDIO_MS)

/** A single press can be a track change or a seek, never both. */
internal data class Press(
    val code: Int,
    val direction: Int,
    val startedAt: Long,
    val skipOnTap: Boolean,
    val deviceId: Int = 0,
    val itemIndex: Int = 0,
) {
    fun isHold(now: Long) = now - startedAt >= HOLD_MS
    fun seekStep(now: Long): Long {
        // A 5 s hold travels about as far as the original stepped curve.
        val ramp = 5_600L - HOLD_MS
        val elapsed = (now - startedAt - HOLD_MS).coerceIn(0L, ramp)
        return direction * (10_000L + 110_000L * elapsed * elapsed / (ramp * ramp))
    }

    fun skipsOnRelease(now: Long): Boolean = skipOnTap && !isHold(now)
}

internal fun seekPosition(current: Long, step: Long, duration: Long): Long =
    (current + step).coerceIn(0L, (duration - 1).coerceAtLeast(0L))

/** Keep a single preview position while the decoder is still seeking to an earlier one. */
internal class PendingSeek {
    var target: Long? = null
        private set

    fun move(current: Long, step: Long, duration: Long, defer: Boolean): Long {
        val next = seekPosition(target ?: current, step, duration)
        target = next.takeIf { defer }
        return next
    }

    fun constrain(duration: Long) {
        if (duration > 0) target = target?.coerceAtMost(duration - 1)
    }

    fun take(): Long? = target.also { target = null }
}

internal fun nextAfterEnd(kind: Kind, current: Int, count: Int, playAll: Boolean = false): Int? =
    (current + 1).takeIf { current in 0 until count && it < count && kind.inQueue(playAll) }

private fun Kind.inQueue(playAll: Boolean) = this == Kind.AUDIO || playAll && this == Kind.VIDEO

/** A sequence never crosses into a different media type or a live source. */
internal fun queueNeighbour(
    queue: List<Entry>, index: Int, direction: Int, playAll: Boolean,
): Int? {
    val current = queue.getOrNull(index) ?: return null
    if (current.isLiveChannel()) return null
    val target = when (direction) {
        1 -> nextAfterEnd(current.kind, index, queue.size, playAll)
        -1 -> (index - 1).takeIf { index > 0 && current.kind.inQueue(playAll) }
        else -> null
    } ?: return null
    return target.takeIf { queue[it].kind == current.kind && !queue[it].isLiveChannel() }
}

internal fun clock(ms: Long): String {
    val total = ms.coerceAtLeast(0L) / 1000
    val hours = total / 3600
    val minutes = (total % 3600) / 60
    val seconds = (total % 60).toString().padStart(2, '0')
    return if (hours > 0) "$hours:${minutes.toString().padStart(2, '0')}:$seconds" else "$minutes:$seconds"
}
