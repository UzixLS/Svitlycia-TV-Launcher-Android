package org.quiettv.launcher.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class High10AvcTest {
    private fun sps(profile: Int) = byteArrayOf(0, 0, 0, 1, 0x67, profile.toByte(), 0, 41, 1)
    private val pps = byteArrayOf(0, 0, 1, 0x68, 0)
    private fun supports(vararg data: ByteArray) = High10Avc.accepts("video/avc", data.toList())

    @Test fun requiresExplicitHighBitDepthSpsWithoutTakingOrdinaryAvc() {
        assertTrue(supports(sps(110), pps))
        assertTrue(supports(sps(244).drop(1).toByteArray()))
        for (profile in listOf(66, 77, 88, 100)) assertFalse(supports(sps(profile), pps))
        assertFalse(High10Avc.accepts("video/hevc", listOf(sps(110))))
        assertFalse(supports(pps, sps(110)))
    }

    @Test fun rejectsLengthPrefixesTruncatedHeadersAndExcessData() {
        val test = sps(110)
        for (i in test.indices) assertFalse(supports(test.copyOf(i)))
        assertFalse(supports(test.copyOf().apply { set(3, 5) }))
        assertFalse(supports(test + ByteArray(65528)))
        assertFalse(supports(test, pps + ByteArray(65526)))
        assertFalse(supports(test, byteArrayOf()))
    }
}
