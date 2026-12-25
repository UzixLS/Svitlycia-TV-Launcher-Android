package org.quiettv.launcher.player

import android.content.Context
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.SeekMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

internal data class TailCandidate(val declaredUs: Long, val position: Long)

internal fun tailCandidate(size: Long, durationUs: Long, timeUs: Long, offset: Long): TailCandidate? {
    if (durationUs <= 0 || timeUs !in 0L until durationUs || offset <= 0 || offset >= size) return null
    if (durationUs - timeUs < 25_000_000L || size - offset > 6L * 1024 * 1024) return null
    return TailCandidate(durationUs, offset)
}

/** A longer selected audio track can extend beyond the video. Never shorten an unidentified track. */
internal fun selectedDuration(
    declaredMs: Long, ends: TrackEnds?, hasAudio: Boolean, audioId: String?,
): Long {
    if (ends == null || declaredMs <= 0L || ends.videoMs <= 0L) return declaredMs
    val sound = if (!hasAudio) 0L else ends.audioMs[audioId?.removePrefix("0:") ?: return declaredMs] ?: return declaredMs
    val actual = maxOf(ends.videoMs, sound)
    return if (declaredMs - actual >= 10_000L) actual else declaredMs
}

/**
 * The extractor supplies a cheap hint. Disk work starts on a separate IO coroutine only after
 * READY, for an unusually large time gap near the final cue. Neither startup, D-pad events
 * nor the decoder thread wait for a result. Cancelling a movie abandons its pending reading.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class MovieLength(
    private val context: Context,
    private val uri: Uri,
    private val size: Long,
) {
    @Volatile private var candidate: TailCandidate? = null
    @Volatile var ends: TrackEnds? = null
        private set
    private var job: Job? = null
    val inspecting get() = job?.isActive == true

    fun notice(map: SeekMap) {
        if (!map.isSeekable || map.durationUs <= 0L) return
        val last = map.getSeekPoints(map.durationUs).first
        if (tailCandidate(size, map.durationUs, last.timeUs, last.position) == null) return
        val point = map.getSeekPoints((map.durationUs - 60_000_000L).coerceAtLeast(0L)).first
        candidate = tailCandidate(size, map.durationUs, point.timeUs, point.position)
    }

    fun afterReady() {
        val hint = candidate ?: return
        if (job != null) return
        job = CoroutineScope(Dispatchers.IO).launch {
            val result = runInterruptible {
                inspectInput(context, uri) { channel ->
                    if (channel.size() != size) return@inspectInput null
                    PacketEnds.inspect(channel, hint.declaredUs, hint.position) { !isActive }
                }
            }
            if (isActive) ends = result
        }
    }

    fun cancel() { job?.cancel() }
}
