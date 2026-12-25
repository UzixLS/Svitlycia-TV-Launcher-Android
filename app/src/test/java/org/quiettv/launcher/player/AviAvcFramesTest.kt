package org.quiettv.launcher.player

import org.junit.Assert.assertEquals
import org.junit.Test

class AviAvcFramesTest {
    @Test fun delayedReferencesAreDisplaySlots() {
        val order = AviAvcFrames()
        val slots = (0L..6L).map { it * 40_000L }
        slots.forEach(order::queue)
        assertEquals(slots, listOf(0, 3, 2, 4, 1, 6, 5).map { order.output(slots[it]) })
    }

    @Test fun monotonicFlushSkippedInputsAndForeignTime() {
        val order = AviAvcFrames()
        listOf(0L, 10L, 20L).forEach(order::queue)
        assertEquals(10L, order.output(10L))
        assertEquals(20L, order.output(20L))
        order.queue(30L)
        order.reset()
        order.queue(100L)
        assertEquals(100L, order.output(100L))
        order.queue(200L)
        assertEquals(199L, order.output(199L))
        order.queue(900L)
        assertEquals(900L, order.output(900L))
    }

    @Test fun lossDoesNotCarryAnUnboundedClockOffset() {
        val order = AviAvcFrames()
        (0L..22L).forEach(order::queue)
        assertEquals(0L, order.output(0L))
        assertEquals(20L, order.output(20L))
        assertEquals(21L, order.output(21L))
    }
}
