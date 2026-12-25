package org.quiettv.launcher.iptv

import android.content.Context
import org.quiettv.launcher.backup.ProfileSlots
import java.io.DataInputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.BitSet
import java.util.zip.CRC32
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One encrypted, immutable candidate per profile. The published store is never touched here. */
internal class IptvCheckpoint(
    private val pending: Pending,
    private val folder: () -> File,
    private val wallTime: () -> Long = System::currentTimeMillis,
    private val ticks: () -> Long = System::nanoTime,
) {
    internal interface Pending {
        fun load(id: String): IptvSnapshot?
        fun save(snapshot: IptvSnapshot)
        fun remove(id: String)
    }

    constructor(context: Context) : this(
        object : Pending {
            private val store = IptvStore(context.applicationContext, pending = true)
            override fun load(id: String) = store.load(id)
            override fun save(snapshot: IptvSnapshot) { store.save(snapshot) }
            override fun remove(id: String) { store.remove(id) }
        },
        { File(context.applicationContext.noBackupFilesDir, "iptv-progress" + ProfileSlots.active(context.applicationContext)) },
    )

    // One shared service per process. A cancelled pass must never overwrite a replacement's cursor.
    private val owners = mutableMapOf<String, Any>()

    suspend fun start(snapshot: IptvSnapshot): IptvPass = io {
        if (!snapshot.hideUnavailable || snapshot.channels.size !in 1..MAX_CHANNELS ||
            snapshot.lastSuccessMs !in 0L until Long.MAX_VALUE
        ) invalidIptv()
        val candidate = snapshot.copy(
            hidden = emptySet(),
            verified = false,
            lastSuccessMs = maxOf(wallTime(), snapshot.lastSuccessMs + 1L),
        )
        val file = file(snapshot.id)
        val state = PassCursor(candidate.lastSuccessMs, candidate.channels.size)
        synchronized(owners) {
            owners.remove(snapshot.id)
            // If stopped between the two independent atomic writes, no previous bitmap may
            // be associated with the new channel order. A missing cursor restarts phase one.
            Files.deleteIfExists(file.toPath())
            pending.save(candidate)
            state.write(file)
            pass(candidate, state, file)
        }
    }

    suspend fun resume(saved: IptvSnapshot): IptvPass? = io {
        if (!saved.hideUnavailable) return@io null
        synchronized(owners) {
            val candidate = pending.load(saved.id) ?: return@synchronized null
            if (candidate.id != saved.id || candidate.url != saved.url ||
                !candidate.hideUnavailable || candidate.lastSuccessMs <= saved.lastSuccessMs ||
                candidate.channels.size !in 1..MAX_CHANNELS
            ) return@synchronized null
            val file = file(saved.id)
            val state = PassCursor.read(file, candidate.lastSuccessMs, candidate.channels.size)
                ?: PassCursor(candidate.lastSuccessMs, candidate.channels.size).also { it.write(file) }
            pass(candidate.copy(label = saved.label, intervalHours = saved.intervalHours, hidden = emptySet()), state, file)
        }
    }

    suspend fun remove(id: String) = io {
        synchronized(owners) {
            owners.remove(id)
            pending.remove(id)
            Files.deleteIfExists(file(id).toPath())
            Unit
        }
    }

    private fun file(id: String) = File(folder(), iptvId("progress", id) + ".state")

    private fun pass(candidate: IptvSnapshot, state: PassCursor, file: File): IptvPass {
        val token = Any()
        owners[candidate.id] = token
        return IptvPass(candidate, state, ticks) {
            synchronized(owners) {
                if (owners[candidate.id] !== token) throw CancellationException()
                state.write(file)
            }
        }
    }

    private companion object {
        const val MAX_CHANNELS = 20_000
    }
}

private suspend fun <T> io(action: () -> T): T = withContext(Dispatchers.IO) {
    try {
        action()
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (error: IptvException) {
        throw error
    } catch (_: Exception) {
        throw IptvException(IptvError.STORAGE)
    }
}

/** During phase two, a set bit behind the cursor means "failed twice". A set bit ahead
 * means "still needs its retry". Clearing a recovered channel never changes the phase total. */
internal class IptvPass(
    val snapshot: IptvSnapshot,
    private val state: PassCursor,
    private val ticks: () -> Long,
    private val write: () -> Unit,
) {
    private val running = Mutex()

    suspend fun check(
        inspect: suspend (IptvChannel) -> Boolean,
        progress: (RefreshProgress) -> Unit,
    ): Set<String> = running.withLock {
        val channels = snapshot.channels
        var dirty = false
        var lastWrite = ticks()
        suspend fun checkpoint() {
            if (!dirty) return
            withContext(NonCancellable) { io(write) }
            lastWrite = ticks()
            dirty = false
        }
        try {
            currentCoroutineContext().ensureActive()
            progress(state.progress())
            while (true) {
                currentCoroutineContext().ensureActive()
                if (state.checked == state.total) {
                    if (state.phase == 2 || state.failures.isEmpty) break
                    state.phase = 2
                    state.next = 0
                    state.checked = 0
                    state.total = state.failures.cardinality()
                    dirty = true
                    checkpoint()
                    currentCoroutineContext().ensureActive()
                    progress(state.progress())
                    continue
                }
                val index = if (state.phase == 1) state.next else state.failures.nextSetBit(state.next)
                val success = inspect(channels[index])
                currentCoroutineContext().ensureActive()
                state.failures.set(index, !success)
                state.next = index + 1
                state.checked++
                dirty = true
                progress(state.progress())
                if (ticks() - lastWrite >= 5_000_000_000L) checkpoint()
            }
            checkpoint()
            currentCoroutineContext().ensureActive()
            val hidden = linkedSetOf<String>()
            var i = state.failures.nextSetBit(0)
            while (i >= 0) {
                hidden.add(channels[i].key)
                i = state.failures.nextSetBit(i + 1)
            }
            hidden
        } catch (failure: Exception) {
            // Cancellation is not a failed channel. Save only completed requests and preserve
            // the original failure if the disk is unavailable during shutdown.
            if (failure !is IptvException || failure.reason != IptvError.STORAGE) {
                try { checkpoint() } catch (_: Exception) { }
            }
            throw failure
        }
    }
}

/** No names, identifiers, URLs or media. At 20,000 channels the whole record is 2,533 bytes.
 * CRC detects torn/corrupt counters. Only the encrypted candidate can supply channel data. */
internal class PassCursor(
    private val stamp: Long,
    private val count: Int,
    var phase: Int = 1,
    var next: Int = 0,
    var checked: Int = 0,
    var total: Int = count,
    val failures: BitSet = BitSet(count),
) {
    fun progress() = RefreshProgress(phase, checked, total)

    fun write(file: File) {
        val buffer = ByteBuffer.allocate(size(count))
        buffer.putInt(VERSION).putLong(stamp).putInt(count).put(phase.toByte())
            .putInt(next).putInt(checked).putInt(total).put(failures.toByteArray())
        val bytes = buffer.array()
        buffer.putInt(bytes.size - 4, checksum(bytes))
        val parent = file.parentFile ?: throw IOException()
        if (!parent.isDirectory && !parent.mkdirs()) throw IOException()
        val temp = File.createTempFile("pass-", ".tmp", parent)
        try {
            temp.outputStream().use { out ->
                out.write(bytes)
                out.fd.sync()
            }
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temp.delete()
        }
    }

    companion object {
        private const val VERSION = 1
        private fun size(count: Int) = 33 + (count + 7) / 8
        private fun checksum(bytes: ByteArray) = CRC32().apply { update(bytes, 0, bytes.size - 4) }.value.toInt()

        fun read(file: File, stamp: Long, count: Int): PassCursor? {
            val bytes = ByteArray(size(count))
            try {
                file.inputStream().use { input ->
                    if (input.channel.size() != bytes.size.toLong()) return null
                    DataInputStream(input).readFully(bytes)
                }
            } catch (_: FileNotFoundException) {
                if (!file.exists()) return null
                throw IOException()
            }
            val buffer = ByteBuffer.wrap(bytes)
            if (buffer.getInt(bytes.size - 4) != checksum(bytes) || buffer.int != VERSION ||
                buffer.long != stamp || buffer.int != count
            ) return null
            val phase = buffer.get().toInt()
            val next = buffer.int
            val checked = buffer.int
            val total = buffer.int
            if (phase !in 1..2 || next !in 0..count || total !in 1..count || checked !in 0..total) return null
            val failures = BitSet.valueOf(bytes.copyOfRange(buffer.position(), bytes.size - 4))
            if (failures.length() > count) return null
            if (phase == 1) {
                if (next != checked || total != count || failures.length() > next) return null
            } else if (checked > next || failures.get(0, next).cardinality() > checked ||
                failures.get(next, count).cardinality() != total - checked
            ) return null
            return PassCursor(stamp, count, phase, next, checked, total, failures)
        }
    }
}
