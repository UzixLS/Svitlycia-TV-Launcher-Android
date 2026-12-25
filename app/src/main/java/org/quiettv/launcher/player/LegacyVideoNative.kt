package org.quiettv.launcher.player

import androidx.annotation.Keep
import java.nio.ByteBuffer

/** Linked into quietvp6. The loader and frame lifetime primitives are shared with Vp6Native. */
@Keep
internal object LegacyVideoNative {
    @JvmStatic external fun open(codec: Int, width: Int, height: Int, extra: ByteArray): Long
    @JvmStatic external fun close(handle: Long)
    @JvmStatic external fun send(
        handle: Long, data: ByteBuffer?, offset: Int, size: Int, timeUs: Long, key: Boolean,
    ): Boolean

    /** Zero means more input needed, -1 failure, -2 end of stream. Other values are tagged AVFrame handles. */
    @JvmStatic external fun receive(handle: Long, info: LongArray): Long
}
