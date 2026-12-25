package org.quiettv.launcher.player

import android.view.Surface
import androidx.annotation.Keep
import java.nio.ByteBuffer

/** Shared native module for the VP6F and legacy video adapters. Loaded lazily. */
@Keep
internal object Vp6Native {
    val available: Boolean by lazy {
        try {
            System.loadLibrary("quietvp6")
            true
        } catch (_: LinkageError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    @JvmStatic external fun create(crop: Int): Long
    @JvmStatic external fun flush(ctx: Long)
    @JvmStatic external fun destroy(ctx: Long)

    /** Returns an independently owned frame, zero for no output, or -1 on error.
     *  Preserve every bit of a valid handle, including the heap pointer tag on 64-bit Android. */
    @JvmStatic external fun decode(ctx: Long, data: ByteBuffer, offset: Int, size: Int, dimensions: IntArray): Long
    @JvmStatic external fun render(frame: Long, surface: Surface): Boolean
    @JvmStatic external fun release(frame: Long)
}
