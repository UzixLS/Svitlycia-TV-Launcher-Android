package org.quiettv.launcher.player

import org.junit.Assert.*
import org.junit.Test

class SparkKeyTest {
    @Test fun requiresKeyTagAndSorensonPictureHeader() {
        val frame = byteArrayOf(0, 0x12, 0, 0, 0x80.toByte(), 0, 0)
        assertTrue(sparkKey(frame, 1, 6))
        assertTrue(sparkKey(frame.copyOf().apply { set(4, 0x84.toByte()) }, 1, 6))
        assertFalse(sparkKey(frame.copyOf().apply { set(1, 0x22) }, 1, 6))
        assertFalse(sparkKey(frame.copyOf().apply { set(4, 0x88.toByte()) }, 1, 6))
        assertFalse(sparkKey(frame, 1, 5))
        assertFalse(sparkKey(frame, 2, 6))
    }
}
