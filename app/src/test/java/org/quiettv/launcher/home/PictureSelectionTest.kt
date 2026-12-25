package org.quiettv.launcher.home

import org.junit.Assert.*
import org.junit.Test

class PictureSelectionTest {
    @Test fun rapidNavigationIgnoresResultsFromBothPreviousRequestsEvenAfterReturning() {
        val ui = PictureSelection<String>()
        val first = ui.request
        ui.focus(80_000)
        val second = ui.request
        ui.focus(0)
        val current = ui.request
        assertNotSame(first, current)
        ui.complete(first, "old A")
        ui.complete(second, "old B")
        assertNull(ui.image)
        assertTrue(ui.loading)
        ui.complete(current, "new A")
        assertEquals("new A", ui.image)
        assertFalse(ui.loading)
        assertFalse(ui.confirming)
        ui.focus(1)
        assertNull(ui.image)
        assertTrue(ui.loading)
    }

    @Test fun onlyAnExplicitChoiceCanOpenConfirmationAndBackKeepsTheSameImage() {
        val ui = PictureSelection<Any>()
        val image = Any()
        val request = ui.request
        ui.complete(request, image)
        assertFalse(ui.confirming)
        ui.open(0)
        assertTrue(ui.confirming)
        ui.cancel()
        assertFalse(ui.confirming)
        assertSame(request, ui.request)
        assertSame(image, ui.image)
        ui.open(1)
        assertNull(ui.image)
        assertTrue(ui.confirming)
        ui.cancel()
        ui.complete(ui.request, Any())
        assertFalse(ui.confirming)
    }

    @Test fun unreadablePicturesCanBeRetriedWithoutApplyingAnyPreviousImage() {
        val ui = PictureSelection<String>()
        ui.complete(ui.request, "old")
        ui.open(1)
        val failed = ui.request
        ui.complete(failed, null)
        assertFalse(ui.confirming)
        assertFalse(ui.loading)
        assertNull(ui.image)
        ui.open(1)
        assertTrue(ui.loading)
        assertNotSame(failed, ui.request)
        ui.complete(failed, "stale")
        assertNull(ui.image)
        ui.complete(ui.request, "retried")
        assertEquals("retried", ui.image)
        assertFalse(ui.confirming)
        ui.open(1)
        assertTrue(ui.confirming)
    }
}
