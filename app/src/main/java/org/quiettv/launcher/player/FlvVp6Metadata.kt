package org.quiettv.launcher.player

import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import kotlin.math.roundToLong

/** Only the AMF0 duration and paired keyframes arrays matter. No script is evaluated. */
internal class FlvVp6Metadata private constructor(private val data: ByteBuffer) {
    var durationUs = 0L
        private set
    private var times = LongArray(0)
    private var positions = LongArray(0)
    private var budget = 4096

    fun estimate(targetUs: Long): Long? {
        if (times.isEmpty() || times.size != positions.size) return null
        val match = times.binarySearch(targetUs)
        return positions.getOrNull(if (match >= 0) match else -match - 2)
    }

    private fun byte() = data.get().toInt() and 255
    private fun short() = data.short.toInt() and 65535
    private fun skip(size: Int) {
        require(size in 0..data.remaining())
        data.position(data.position() + size)
    }

    private fun name(): String {
        val n = short()
        if (n > 32) {
            skip(n)
            return "?"
        }
        return String(ByteArray(n).also { data.get(it) }, Charsets.US_ASCII)
    }

    private fun numbers(time: Boolean): LongArray {
        val count = data.int
        require(count in 1..65536 && count <= data.remaining() / 9)
        var last = -1L
        return LongArray(count) {
            require(byte() == 0)
            val value = data.double
            require(value.isFinite() && value >= 0 && value <= if (time) 4_294_968.0 else 9.0e15)
            val converted = if (time) (value * 1_000_000).roundToLong() else value.toLong()
            require(converted > last)
            last = converted
            converted
        }
    }

    private fun value(type: Int, level: Int, key: String) {
        require(level <= 8 && --budget >= 0)
        when (type) {
            0 -> {
                val n = data.double
                if (level == 1 && key == "duration" && n > 0 && n <= 4_294_968) {
                    durationUs = (n * 1_000_000).roundToLong()
                }
            }
            1 -> skip(1)
            2 -> skip(short())
            3, 8 -> {
                if (type == 8) skip(4) // ECMA array length is advisory.
                while (true) {
                    val child = name()
                    val childType = byte()
                    if (child.isEmpty() && childType == 9) break
                    val path = if (level == 0 || level == 1 && key == "keyframes") child else ""
                    value(childType, level + 1, path)
                }
            }
            5, 6 -> Unit
            7 -> skip(2)
            10 -> when {
                level == 2 && key == "times" -> times = numbers(true)
                level == 2 && key == "filepositions" -> positions = numbers(false)
                else -> {
                    val count = data.int
                    require(count in 0..budget)
                    repeat(count) { value(byte(), level + 1, "") }
                }
            }
            11 -> skip(10)
            12 -> skip(data.int)
            else -> throw IllegalArgumentException()
        }
    }

    companion object {
        fun read(bytes: ByteArray, length: Int): FlvVp6Metadata? {
            if (length !in 1..bytes.size) return null
            val script = FlvVp6Metadata(ByteBuffer.wrap(bytes, 0, length))
            return try {
                with(script) {
                    if (byte() != 2 || name() != "onMetaData") return null
                    value(byte(), 0, "")
                }
                script
            } catch (_: BufferUnderflowException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    }
}
