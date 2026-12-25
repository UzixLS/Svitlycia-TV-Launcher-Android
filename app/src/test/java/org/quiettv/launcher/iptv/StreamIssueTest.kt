package org.quiettv.launcher.iptv

import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import org.junit.Assert.*
import org.junit.Test

class StreamIssueTest {
    @Test fun diagnosticDoesNotPropagatePrivateProviderMessages() {
        val sensitive = "https://example.invalid/stream?key=private"
        val cases = listOf(
            SSLHandshakeException(sensitive) to StreamIssue.TLS,
            SocketTimeoutException(sensitive) to StreamIssue.TIMEOUT,
            UnknownHostException(sensitive) to StreamIssue.CONNECT,
            IptvException(IptvError.NETWORK, StreamIssue.HTTP) to StreamIssue.HTTP,
            IllegalArgumentException(sensitive) to null,
        )
        for ((failure, category) in cases) {
            val result = safeStreamFailure(failure)
            assertEquals(category, result.stream)
            assertNull(result.cause)
            assertFalse(result.toString().contains("private"))
        }
    }
}
