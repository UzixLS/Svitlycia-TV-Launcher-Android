package org.quiettv.launcher.player

import org.quiettv.launcher.data.Kind

internal const val RESUME_TTL_MS = 24 * 60 * 60 * 1000L
internal const val LONG_AUDIO_MS = 30 * 60 * 1000L
internal const val HOLD_MS = 400L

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
    fun seekStep(now: Long): Long = direction * when (now - startedAt) {
        in 0 until 1_500 -> 10_000L
        in 1_500 until 3_000 -> 30_000L
        in 3_000 until 5_000 -> 60_000L
        else -> 120_000L
    }

    fun skipsOnRelease(now: Long): Boolean = skipOnTap && !isHold(now)
}

internal fun seekPosition(current: Long, step: Long, duration: Long): Long =
    (current + step).coerceIn(0L, (duration - 1).coerceAtLeast(0L))

internal fun nextAfterEnd(kind: Kind, current: Int, count: Int): Int? =
    (current + 1).takeIf { kind == Kind.AUDIO && it < count }

internal fun clock(ms: Long): String {
    val total = ms.coerceAtLeast(0L) / 1000
    val hours = total / 3600
    val minutes = (total % 3600) / 60
    val seconds = (total % 60).toString().padStart(2, '0')
    return if (hours > 0) "$hours:${minutes.toString().padStart(2, '0')}:$seconds" else "$minutes:$seconds"
}
