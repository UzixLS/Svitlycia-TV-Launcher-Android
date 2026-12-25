package org.quiettv.launcher.iptv

import java.io.Closeable
import java.net.URI
import org.junit.Assert.*
import org.junit.Test

class IptvPlainTest {
    private val uri = URI("http://media.example.org/tv")
    private fun reply(headers: String, data: String = "") = IptvPlain.response(
        uri, ("HTTP/1.1 200 OK\r\n" + headers + "\r\n\r\n" + data).byteInputStream(), Closeable { },
    )

    @Test fun parseFixedLengthChunkedAndEofResponsesAndPreservePeekedBytes() {
        val chunked = reply("Transfer-Encoding: chunked", "4\r\n#EXT\r\n3\r\nM3U\r\n0\r\n\r\n")
        assertTrue(chunked.playlist())
        assertEquals("#EXTM3U", String(chunked.bytes(7)))
        assertEquals("TEST", String(reply("Content-Length: 4", "TESTmore").bytes(4)))
        assertEquals("TEST", String(reply("Connection: close", "TEST").bytes(4)))
    }

    @Test fun rejectAmbiguousBadTruncatedAndOversizeReplies() {
        for (field in listOf(
            "content-length: 4\r\nContent-Length: 4", "Content-Length: -1", "Transfer-Encoding: gzip",
            "Content-Length: 5\r\nTransfer-Encoding: chunked", "Content-Encoding: br", "Bad field: bad",
        )) assertThrows(IptvException::class.java) { reply(field) }
        assertThrows(IptvException::class.java) { reply("Content-Length: 4", "abc").bytes(4) }
        assertThrows(IptvException::class.java) { reply("Transfer-Encoding: chunked", "zzz\r\n").bytes(4) }
        assertThrows(IptvException::class.java) { reply("Content-Length: 20", "a").bytes(8) }
        assertThrows(IptvException::class.java) { reply("Connection: close", "123456").bytes(5) }
    }

    @Test fun cancellationClosesCurrentAndRejectsFutureWork() {
        val operation = IptvOperation(requireNotNull(IptvPolicy.start(uri.toString())))
        var calls = 0
        operation.own(Closeable { calls++ })
        operation.close()
        operation.close()
        assertEquals(1, calls)
        assertThrows(IptvException::class.java) { operation.own(Closeable { calls++ }) }
        assertEquals(2, calls)
    }
}
