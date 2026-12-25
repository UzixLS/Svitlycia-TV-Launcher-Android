package org.quiettv.launcher.smb

import com.hierynomus.mssmb2.SMB2Dialect
import java.io.Closeable
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeoutException
import javax.net.SocketFactory
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tests never resolve a hostname, open a socket, or need a configured share. */
class SmbTransportTest {
    @Test fun clientUsesOnlySmb2And3AndDoesNotFollowDfs() {
        val authenticated = SmbTransport.config(false, SocketFactory.getDefault())
        assertEquals(
            setOf(
                SMB2Dialect.SMB_2_0_2, SMB2Dialect.SMB_2_1, SMB2Dialect.SMB_3_0,
                SMB2Dialect.SMB_3_0_2, SMB2Dialect.SMB_3_1_1,
            ),
            authenticated.supportedDialects,
        )
        assertFalse(authenticated.isUseMultiProtocolNegotiate)
        assertFalse(authenticated.isDfsEnabled)
        assertTrue(authenticated.isSigningRequired)
        assertTrue(authenticated.isSigningEnabled)
        assertEquals(10_000L, authenticated.readTimeout)
        assertEquals(10_000L, authenticated.transactTimeout)
        assertEquals(READ_SIZE, authenticated.readBufferSize)
        val guest = SmbTransport.config(true, SocketFactory.getDefault())
        assertFalse(guest.isSigningRequired)
        assertTrue(guest.isSigningEnabled)
    }

    @Test fun randomReadsLargerThanFourGiBUseBoundedReadAheadAndIndependentOffsets() {
        val calls = mutableListOf<Pair<Long, Int>>()
        var closed = 0
        val base = 5_000_000_000L
        val file = SmbReader(base + READ_SIZE * 3, Closeable { closed++ }) { buffer, position, offset, count ->
            calls.add(position to count)
            repeat(count) { buffer[offset + it] = (position + it).toByte() }
            count
        }
        val destination = ByteArray(9)
        assertEquals(4, file.readAt(base, destination, 2, 4))
        assertEquals(3, file.readAt(base + 7, destination, 6, 3))
        assertArrayEquals(byteArrayOf(0, 0, 0, 1, 2, 3, 7, 8, 9), destination)
        assertEquals(listOf(base to READ_SIZE), calls)
        val large = ByteArray(READ_SIZE * 2)
        assertEquals(READ_SIZE, file.readAt(1, large, 2, large.size - 2))
        assertEquals(1, large[2].toInt())
        assertEquals(3, file.readAt(file.size - 3, destination, 1, 6))
        assertEquals(-1, file.readAt(file.size, destination, 0, destination.size))
        assertEquals(0, file.readAt(file.size, destination, 1, 0))
        assertEquals(3, calls.size)
        file.close()
        file.close()
        assertEquals(1, closed)
        assertThrows(SmbException::class.java) { file.readAt(0, destination, 0, 1) }
    }

    @Test fun shortNetworkReadsNeverExposeUninitializedBytesOrMaskAnEarlyDisconnect() {
        val source = SmbReader(30, Closeable {}) { buffer, position, offset, _ ->
            if (position == 4L) -1 else {
                buffer.fill(42, offset, offset + 4)
                4
            }
        }
        val out = ByteArray(7)
        assertEquals(4, source.readAt(0, out, 1, 6))
        assertArrayEquals(byteArrayOf(0, 42, 42, 42, 42, 0, 0), out)
        assertEquals(1, source.readAt(3, out, 6, 1))
        assertEquals(SmbError.NETWORK, assertThrows(SmbException::class.java) {
            source.readAt(4, out, 0, 3)
        }.reason)
        assertThrows(SmbException::class.java) { source.readAt(-1, out, 0, 1) }
        assertThrows(SmbException::class.java) { source.readAt(0, out, 3, Int.MAX_VALUE) }
        assertThrows(SmbException::class.java) { source.readAt(0, out, Int.MAX_VALUE, 1) }
        source.close()
    }

    @Test fun neverExposeLibraryMessagesOrStackCauses() {
        assertEquals(SmbError.TIMEOUT, reasonFor(IOException(TimeoutException("sensitive"))))
        assertEquals(SmbError.NETWORK, reasonFor(UnknownHostException("server.invalid")))
        val file = SmbReader(8, Closeable {}) { _, _, _, _ ->
            throw SocketTimeoutException("private.account@server.invalid")
        }
        val error = assertThrows(SmbException::class.java) { file.readAt(0, ByteArray(4), 0, 4) }
        assertEquals(SmbError.TIMEOUT, error.reason)
        assertEquals("TIMEOUT", error.message)
        assertNull(error.cause)
        assertFalse(error.toString().contains("server.invalid"))
        assertThrows(CancellationException::class.java) { sanitized { throw CancellationException() } }
        file.close()
    }

    @Test fun smallRandomHeadersDoNotPullALargeStreamingWindowPerProbe() {
        val counts = mutableListOf<Int>()
        val source = SmbReader(8_000_000L, Closeable {}) { _, _, _, count ->
            counts.add(count)
            count
        }
        val header = ByteArray(12)
        source.readAt(0, header, 0, header.size)
        source.readAt(6_000_000L, header, 0, header.size)
        source.readAt(6_000_012L, header, 0, header.size)
        source.readAt(2_000_000L, header, 0, header.size)
        assertEquals(listOf(READ_SIZE, 8192, 8192), counts)
        source.close()
    }
}
