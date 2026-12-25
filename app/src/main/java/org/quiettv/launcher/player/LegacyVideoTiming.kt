package org.quiettv.launcher.player

import java.util.PriorityQueue

/** Private MIME names are assigned only by the packetizing extractor. */
internal fun legacyVideoCodec(mime: String?): Int = when (mime) {
    "video/x-qt-wmv1" -> 1
    "video/x-qt-wmv2" -> 2
    "video/x-qt-wmv3" -> 3
    "video/x-qt-vc1" -> 4
    "video/x-qt-msmpeg4v1" -> 5
    "video/x-qt-msmpeg4v2" -> 6
    "video/x-qt-msmpeg4v3" -> 7
    "video/x-qt-vp6" -> 8
    "video/x-qt-flv1" -> 9
    "video/x-qt-mpeg1video" -> 10
    "video/x-qt-mpeg2video" -> 11
    "video/x-qt-mpeg4" -> 12
    else -> 0
}

/**
 * Each input is a picture, not an arbitrary container fragment. libavcodec
 * returns pictures in presentation order. Keep timestamp slots pending until
 * a picture actually emerges, including pictures delayed until draining.
 * This handles both true reordered PTS and monotone, DTS-only ASF timelines.
 */
internal class LegacyVideoTiming {
    private val pending = PriorityQueue<Long>()
    private var last = Long.MIN_VALUE

    fun push(timeUs: Long) {
        check(pending.size < 32) { "Too many packets without a picture" }
        if (timeUs > Long.MIN_VALUE + 1) pending.add(timeUs)
    }

    fun pop(best: Long): Long {
        val time = pending.poll() ?: best
        check(time > Long.MIN_VALUE + 1) { "Missing video timestamp" }
        last = maxOf(last, time)
        return last
    }
}
