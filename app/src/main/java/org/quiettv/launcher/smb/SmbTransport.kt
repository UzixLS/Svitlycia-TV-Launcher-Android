package org.quiettv.launcher.smb

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.mserref.NtStatus
import com.hierynomus.msfscc.fileinformation.FileIdBothDirectoryInformation
import com.hierynomus.mssmb2.SMB2CreateDisposition.FILE_OPEN
import com.hierynomus.mssmb2.SMB2CreateOptions.FILE_OPEN_REPARSE_POINT
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.protocol.commons.socket.ProxySocketFactory
import com.hierynomus.protocol.transport.TransportException
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.session.SMB2GuestSigningRequiredException
import com.hierynomus.smbj.share.DiskShare
import java.io.Closeable
import java.io.EOFException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.EnumSet
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import javax.net.SocketFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

/** One connection per operation or open file. Credentials and SMB sessions are never pooled. */
internal object SmbTransport {
    suspend fun check(location: SmbLocation) = runInterruptible(Dispatchers.IO) {
        directory(location, "") { it.iterator().hasNext() }
    }

    /** Caller runs on the IO dispatcher. Only this directory is enumerated. */
    internal fun visit(location: SmbLocation, path: String, accept: (FileIdBothDirectoryInformation) -> Unit) =
        directory(location, path) { rows ->
            for (row in rows) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                accept(row)
            }
        }

    private fun directory(
        location: SmbLocation, path: String, block: (Iterable<FileIdBothDirectoryInformation>) -> Unit,
    ) = sanitized {
        val target = location.remote(path)
        Link(location.username.isEmpty()).use { link ->
            val share = link.connect(location)
            val dir = share.openDirectory(
                target, EnumSet.of(AccessMask.FILE_LIST_DIRECTORY, AccessMask.FILE_READ_ATTRIBUTES),
                null, SMB2ShareAccess.ALL, FILE_OPEN, EnumSet.of(FILE_OPEN_REPARSE_POINT),
            )
            try {
                if (dir.path.orEmpty() != target) invalid()
                block(dir)
            } finally {
                try { dir.closeNoWait() } catch (_: Exception) { }
            }
        }
    }

    /** Blocking. The media loader owns this file and must close it even on cancellation. */
    @Throws(SmbException::class)
    fun open(location: SmbLocation, path: String, byteLimit: ((Long) -> Long)? = null): SmbFile = sanitized {
        if (path.isEmpty()) invalid()
        val target = location.remote(path)
        val link = Link(location.username.isEmpty())
        var opened = false
        try {
            val share = link.connect(location)
            val file = share.openFile(
                target, EnumSet.of(AccessMask.FILE_READ_DATA, AccessMask.FILE_READ_ATTRIBUTES),
                null, SMB2ShareAccess.ALL, FILE_OPEN, EnumSet.of(FILE_OPEN_REPARSE_POINT),
            )
            if (file.path != target) invalid()
            val length = file.length
            if (length < 0L) throw SmbException(SmbError.IO)
            val allowance = byteLimit?.let { SmbReadAllowance(it(length)) }
            val remote = SmbReader(length, link) { buffer, position, offset, count ->
                file.read(buffer, position, offset, allowance?.request(count) ?: count)
            }
            opened = true
            remote
        } finally {
            if (!opened) link.close()
        }
    }

    /** Bound connect time and retain the socket even if SMB negotiation fails before registration. */
    private class SingleSocket : ProxySocketFactory(5_000), Closeable {
        private var socket: Socket? = null

        override fun createSocket(address: String, port: Int): Socket {
            if (socket != null) invalid()
            val channel = Socket(Proxy.NO_PROXY)
            socket = channel
            channel.connect(InetSocketAddress(address, port), 5_000)
            channel.tcpNoDelay = true
            return channel
        }

        override fun close() {
            socket?.close()
        }
    }

    // SMBJ 0.15 defaults to SMB 2.0.2 / 2.1 / 3.0 / 3.0.2 / 3.1.1.
    // Bound outstanding requests rather than timing out an idle, paused film.
    internal fun config(guest: Boolean, socket: SocketFactory): SmbConfig =
        SmbConfig.builder()
            .withMultiProtocolNegotiate(false)
            .withDfsEnabled(false)
            .withDirectoryLeasingEnabled(false)
            .withSocketFactory(socket)
            .withSigningRequired(!guest)
            .withReadBufferSize(READ_SIZE)
            .withTimeout(10, TimeUnit.SECONDS)
            .build()

    private class Link(guest: Boolean) : Closeable {
        private val socket = SingleSocket()
        private val client = SMBClient(config(guest, socket))

        fun connect(location: SmbLocation): DiskShare {
            val connection = client.connect(location.host, location.port)
            val guest = location.username.isEmpty()
            val auth = if (guest) AuthenticationContext.guest() else {
                AuthenticationContext(location.username, location.password, location.domain.ifEmpty { null })
            }
            val session = try {
                connection.authenticate(auth)
            } finally {
                // AuthenticationContext copies the caller's password in SMBJ 0.15.
                auth.password.fill('\u0000')
            }
            if (!guest && (session.isGuest || session.isAnonymous)) throw SmbException(SmbError.AUTH)
            return session.connectShare(location.share) as? DiskShare ?: throw SmbException(SmbError.NOT_FOUND)
        }

        override fun close() {
            // The one-shot client's forced disconnect releases every non-durable
            // handle, even if a pending request cannot get a response from the NAS.
            try {
                client.close()
            } catch (_: Exception) {
                // Also close an unregistered/partially connected socket below.
            } finally {
                try { socket.close() } catch (_: Exception) { }
            }
        }
    }
}

internal const val READ_SIZE = 256 * 1024

internal fun reasonFor(error: Throwable): SmbError {
    var fallback = SmbError.IO
    var next: Throwable? = error
    repeat(8) {
        val cause = next ?: return fallback
        when (cause) {
            is SmbException -> return cause.reason
            is SocketTimeoutException, is TimeoutException -> return SmbError.TIMEOUT
            is SocketException, is UnknownHostException, is EOFException, is TransportException -> fallback = SmbError.NETWORK
            is SMB2GuestSigningRequiredException, is SecurityException -> return SmbError.AUTH
            is SMBApiException -> when (cause.status) {
                NtStatus.STATUS_ACCESS_DENIED, NtStatus.STATUS_LOGON_FAILURE, NtStatus.STATUS_LOGON_TYPE_NOT_GRANTED,
                NtStatus.STATUS_ACCOUNT_DISABLED, NtStatus.STATUS_PASSWORD_EXPIRED -> return SmbError.AUTH
                NtStatus.STATUS_BAD_NETWORK_NAME, NtStatus.STATUS_OBJECT_PATH_NOT_FOUND,
                NtStatus.STATUS_OBJECT_NAME_NOT_FOUND, NtStatus.STATUS_NO_SUCH_FILE, NtStatus.STATUS_NOT_FOUND,
                NtStatus.STATUS_NOT_A_DIRECTORY -> return SmbError.NOT_FOUND
                NtStatus.STATUS_TIMEOUT, NtStatus.STATUS_IO_TIMEOUT -> return SmbError.TIMEOUT
                NtStatus.STATUS_NETWORK_NAME_DELETED, NtStatus.STATUS_BAD_NETWORK_PATH,
                NtStatus.STATUS_NETWORK_SESSION_EXPIRED, NtStatus.STATUS_USER_SESSION_DELETED ->
                    return SmbError.NETWORK
                NtStatus.STATUS_OBJECT_NAME_INVALID -> return SmbError.INVALID
                else -> Unit
            }
        }
        next = cause.cause
    }
    return fallback
}

internal inline fun <T> sanitized(block: () -> T): T = try {
    block()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: InterruptedException) {
    throw CancellationException("SMB cancelled")
} catch (error: Exception) {
    throw SmbException(reasonFor(error))
}
