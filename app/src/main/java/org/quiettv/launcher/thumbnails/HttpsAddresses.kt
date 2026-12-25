package org.quiettv.launcher.thumbnails

import java.net.Inet6Address
import java.net.InetAddress
import java.net.UnknownHostException
import okhttp3.Dns
import org.quiettv.launcher.channels.ChannelArtwork

/**
 * Supply OkHttp with resolved, checked addresses instead of checking a hostname and then
 * resolving it independently when connecting. Reject an entire mixed public/private answer.
 */
internal class HttpsAddresses(private val system: Dns = Dns.SYSTEM) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        if (!ChannelArtwork.publicName(hostname)) throw UnknownHostException()
        val addresses = try {
            system.lookup(hostname).toList()
        } catch (_: RuntimeException) {
            throw UnknownHostException()
        }
        if (addresses.isEmpty() || !addresses.all(::allowed)) throw UnknownHostException()
        return addresses
    }

    companion object {
        fun allowed(address: InetAddress): Boolean {
            if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
                address.isSiteLocalAddress || address.isMulticastAddress
            ) return false
            val bytes = address.address
            fun octet(i: Int) = bytes[i].toInt() and 255
            val a = octet(0)
            val b = octet(1)
            val c = octet(2)
            val d = octet(3)
            if (bytes.size == 4) {
                return when (a) {
                    0, 10, 127, in 224..255 -> false
                    100 -> b !in 64..127
                    169 -> b != 254
                    172 -> b !in 16..31
                    192 -> b != 168 && !(b == 0 && (c == 0 || c == 2)) &&
                        !(b == 31 && c == 196) && !(b == 52 && c == 193) &&
                        !(b == 88 && c == 99) && !(b == 175 && c == 48)
                    198 -> b !in 18..19 && !(b == 51 && c == 100)
                    203 -> !(b == 0 && c == 113)
                    else -> true
                }
            }
            // Global unicast only. Excludes mapped IPv4, ULA, link-local, NAT64 and scoped routes.
            if (address !is Inet6Address || address.scopeId != 0 || a !in 0x20..0x3f) return false
            if (a == 0x20 && b == 0x01 && (c < 2 || c == 0x0d && d == 0xb8)) return false
            if (a == 0x20 && b == 0x02) return false // 6to4
            if (a == 0x3f && b == 0xff && c < 0x10) return false // Documentation
            return !(a == 0x26 && b == 0x20 && c == 0 && d == 0x4f && octet(4) == 0x80 && octet(5) == 0)
        }
    }
}
