package org.quiettv.launcher.thumbnails

import java.net.Inet6Address
import java.net.InetAddress
import java.net.UnknownHostException
import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class HttpsAddressesTest {
    private val host = "images.example.org"
    private fun v4(a: Int, b: Int, c: Int = 0, d: Int = 1): InetAddress =
        InetAddress.getByAddress(byteArrayOf(a.toByte(), b.toByte(), c.toByte(), d.toByte()))
    private fun v6(vararg prefix: Int): InetAddress {
        val bytes = ByteArray(16)
        bytes[15] = 1
        prefix.forEachIndexed { index, value -> bytes[index] = value.toByte() }
        return Inet6Address.getByAddress(null, bytes, 0)
    }

    @Test fun denyPrivateSharedLinkLocalMulticastAndSpecialUseRanges() {
        for (ip in listOf(
            v4(0, 0), v4(10, 0), v4(100, 64), v4(100, 127), v4(127, 11),
            v4(169, 254), v4(172, 16), v4(172, 31), v4(192, 0, 0), v4(192, 0, 2), v4(192, 168),
            v4(198, 18), v4(198, 19), v4(198, 51, 100), v4(203, 0, 113), v4(224, 1), v4(255, 255),
            v6(0), v6(0xfe, 0x80), v6(0xfc), v6(0xfd), v6(0xff), v6(0x00, 0x64, 0xff, 0x9b),
            v6(0x20, 1, 0), v6(0x20, 1, 0x0d, 0xb8), v6(0x20, 2), v6(0x3f, 0xff, 0x0f),
        )) assertFalse(ip.hostAddress, HttpsAddresses.allowed(ip))
        for (ip in listOf(
            v4(100, 63), v4(100, 128), v4(172, 15), v4(172, 32),
            v6(0x20, 1, 0x48, 0x60), v6(0x26, 0x06, 0x47, 0x00),
        )) assertTrue(ip.hostAddress, HttpsAddresses.allowed(ip))
    }

    @Test fun noLookupForLocalNamesAndNoPrivateAddressFromMixedOrReboundAnswers() {
        val public = v4(93, 184, 216, 34)
        val local = v4(10, 10)
        var calls = 0
        val resolver = HttpsAddresses(Dns {
            when (++calls) {
                1 -> listOf(public)
                2 -> listOf(public, local)
                3 -> listOf(local)
                else -> emptyList()
            }
        })
        assertThrows(UnknownHostException::class.java) { resolver.lookup("printer.local") }
        assertEquals(0, calls)
        assertEquals(listOf(public), resolver.lookup(host))
        repeat(3) { assertThrows(UnknownHostException::class.java) { resolver.lookup(host) } }
        assertEquals(4, calls)
    }
}
