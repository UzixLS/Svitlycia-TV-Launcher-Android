package org.quiettv.launcher.player

import androidx.annotation.Keep

/** Valid only during a synchronous demux operation on the media loader. No native file or URL access. */
@Keep
internal fun interface LegacyInput {
    /** Positive byte count, -1 at the end of the source, -2 on failure. */
    fun readAt(position: Long, bytes: ByteArray, size: Int): Int
}

@Keep
internal object LegacyNative {
    val available: Boolean get() = Vp6Native.available

    @JvmStatic external fun open(input: LegacyInput, size: Long, kind: Int): Long
    @JvmStatic external fun info(handle: Long, stream: Int): LongArray?
    @JvmStatic external fun extra(handle: Long, stream: Int): ByteArray?
    @JvmStatic external fun read(handle: Long, buffer: ByteArray, meta: LongArray): Int
    @JvmStatic external fun seek(handle: Long, timeUs: Long, bytePosition: Long): Boolean
    @JvmStatic external fun close(handle: Long)
}
