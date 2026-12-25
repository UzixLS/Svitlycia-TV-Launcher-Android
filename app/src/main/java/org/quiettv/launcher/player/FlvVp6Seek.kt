package org.quiettv.launcher.player

import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import java.nio.ByteBuffer
import java.util.TreeMap
import kotlin.math.roundToLong

internal fun ByteArray.flvByte(at: Int) = this[at].toInt() and 255
internal fun ByteArray.flv24(at: Int) = (flvByte(at) shl 16) or (flvByte(at + 1) shl 8) or flvByte(at + 2)
internal fun ByteArray.flv32(at: Int) = (flvByte(at) shl 24) or flv24(at + 1)
internal fun ByteArray.flvTimeUs(at: Int) = ((flvByte(at + 7).toLong() shl 24) or flv24(at + 4).toLong()) * 1000

internal fun PositionedInput.fillFlv(buffer: ByteArray, start: Long, length: Int): Boolean {
    if (start < 0 || start > size() - length) return false
    val slice = ByteBuffer.wrap(buffer, 0, length)
    while (slice.hasRemaining()) {
        if (Thread.currentThread().isInterrupted || read(slice, start + slice.position()) <= 0) return false
    }
    return true
}

/** Read the final PreviousTagSize links only when the script supplied no usable duration. */
internal fun flvEndUs(input: PositionedInput): Long? {
    var end = input.size()
    val scratch = ByteArray(11)
    repeat(8) {
        if (!input.fillFlv(scratch, end - 4, 4)) return null
        val size = scratch.flv32(0)
        if (size !in 11..0x100000a) return null
        end -= 4L + size
        if (end < 13 || !input.fillFlv(scratch, end, 11) ||
            scratch.flv24(1) != size - 11 || scratch.flv24(8) != 0) return null
        val type = scratch.flvByte(0)
        val time = scratch.flvTimeUs(0)
        if ((type == 8 || type == 9) && time > 0) return time + 40_000L
    }
    return null
}

/**
 * SeekMap is called on the playback thread and never performs IO. The extractor thread can
 * refine a distant seek using one independent read-only descriptor. Script offsets are hints
 * only. Each key requires codec-level validation and a matching PreviousTagSize.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class FlvVp6Seek(
    private val duration: Long, private val length: Long, private val metadata: FlvVp6Metadata?,
    private val avc: FlvAvcTags? = null,
    private val spark: Boolean = false,
) : SeekMap {
    private val flags = when {
        spark -> SPARK_FLAGS
        avc != null -> AVC_FLAGS
        else -> VIDEO_FLAGS
    }
    private val keys = TreeMap<Long, Long>().apply { put(0L, 0L) }

    override fun isSeekable() = duration > 0L && length > 13L
    override fun getDurationUs() = duration

    @Synchronized
    fun remember(timeUs: Long, position: Long) {
        if (timeUs in 1 until duration && position in 13 until length && keys.size < 32768) {
            keys.putIfAbsent(timeUs, position)
        }
    }

    @Synchronized
    fun known(timeUs: Long): SeekPoint {
        val entry = requireNotNull(keys.floorEntry(timeUs.coerceAtLeast(0)))
        return SeekPoint(entry.key, entry.value)
    }

    override fun getSeekPoints(timeUs: Long) = SeekMap.SeekPoints(known(timeUs))

    fun refine(targetUs: Long, input: PositionedInput): Long {
        val known = known(targetUs)
        if (!isSeekable || input.size() != length || targetUs - known.timeUs <= CLOSE_US) return known.position
        var low = known
        var high = synchronized(this) {
            keys.higherEntry(targetUs)?.let { SeekPoint(it.key, it.value) } ?: SeekPoint(duration, length)
        }
        val scratch = ByteArray(minOf(length, WINDOW.toLong()).toInt())
        var previous = -1L
        repeat(12) { iteration ->
            if (high.position <= low.position || high.timeUs <= low.timeUs) return known(targetUs).position
            val hint = if (iteration == 0) metadata?.estimate(targetUs) else null
            val fraction = ((targetUs - low.timeUs).toDouble() / (high.timeUs - low.timeUs)).coerceIn(0.0, 1.0)
            val guess = hint?.takeIf { it in low.position until high.position } ?:
                low.position + ((high.position - low.position) * fraction).roundToLong()
            val start = (guess - scratch.size * 3 / 4).coerceIn(0L, length - scratch.size)
            if (previous == start || !input.fillFlv(scratch, start, scratch.size)) return known(targetUs).position
            previous = start
            // A candidate must fit completely in the window. An arbitrary payload match
            // cannot be accepted from the three-byte tag ID and frame flags alone.
            var index = 0
            while (index <= scratch.size - 24) {
                val at = index++
                if (scratch[at].toInt() != 9 || scratch.flvByte(at + 11) !in flags ||
                    scratch.flv24(at + 8) != 0 || start + at < 13) continue
                val count = scratch.flv24(at + 1)
                val tail = at + 11 + count
                if (count < 4 || tail > scratch.size - 4 || scratch.flv32(tail) != 11 + count) continue
                if (tail + 15 <= scratch.size &&
                    (scratch.flvByte(tail + 4) !in TAG_TYPES || scratch.flv24(tail + 12) != 0)) continue
                val us = if (avc == null) scratch.flvTimeUs(at) else avc.timestamp(scratch, at, count) ?: continue
                val position = start + at
                if (us <= 0L || us >= duration) continue
                val key = when {
                    spark -> sparkKey(scratch, at + 11, count)
                    avc != null -> avc.isKey(scratch, at + 11, count)
                    else -> scratch.flvByte(at + 11) == 0x14 && count >= 10 &&
                        vp6Dimensions(scratch, at + 11, count) != null
                }
                if (key) remember(us, position)
                if (us <= targetUs && us > low.timeUs && position > low.position) low = SeekPoint(us, position)
                if (us > targetUs && us < high.timeUs && position < high.position) high = SeekPoint(us, position)
                index = tail + 4
            }
            val best = known(targetUs)
            if (targetUs - best.timeUs <= CLOSE_US || start <= best.position && start + scratch.size >= high.position) {
                return best.position
            }
            // The target may be in a very long GOP. Walk back by one overlapping window.
            if (low.position in start until start + scratch.size && high.position <= start + scratch.size) {
                high = SeekPoint(targetUs, start + scratch.size / 8)
                low = best
            }
        }
        return known(targetUs).position
    }

    private companion object {
        const val CLOSE_US = 1_500_000L
        const val WINDOW = 192 * 1024
        val VIDEO_FLAGS = setOf(0x14, 0x24)
        val AVC_FLAGS = setOf(0x17, 0x27)
        val SPARK_FLAGS = setOf(0x12, 0x22)
        val TAG_TYPES = setOf(8, 9, 18)
    }
}

/** FLV1 tag flag, 17-bit picture start code and five-bit Sorenson version. */
internal fun sparkKey(bytes: ByteArray, start: Int, length: Int): Boolean =
    start >= 0 && length >= 6 && start <= bytes.size - length && bytes.flvByte(start) == 0x12 &&
        bytes.flvByte(start + 1) == 0 && bytes.flvByte(start + 2) == 0 &&
        bytes.flvByte(start + 3) and 0xf8 == 0x80
