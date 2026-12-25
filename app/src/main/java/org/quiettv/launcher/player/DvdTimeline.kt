package org.quiettv.launcher.player

/**
 * One logical clock for an individual, sequential DVD VOB. The PS duration
 * reader can interpret a return to zero as a complete 33-bit clock wrap.
 * Verify a real DVD navigation sector before overriding such an estimate.
 */
internal class DvdTimeline private constructor(private val first: Nav) {
    companion object {
        const val PREFIX = 512 * 1024
        const val HEADER = 1063
        private const val SECTOR = 2048L
        private const val DAY_US = 86_400_000_000L

        // A backward jump in SCR can look like a 33-bit wrap or a very short
        // positive duration. Allow generous margin above DVD's physical data rate.
        // Confirm a full pair of DVD navigation headers before changing any clock.
        fun suspect(length: Long, durationUs: Long) =
            length in SECTOR..(2L shl 30) && length % SECTOR == 0L &&
                (durationUs > DAY_US || length >= (4L shl 20) && durationUs in 1 until length / 2)

        fun detect(prefix: ByteArray, length: Long, durationUs: Long): DvdTimeline? {
            if (!suspect(length, durationUs)) return null
            val bytes = minOf(prefix.size, PREFIX, length.coerceAtMost(PREFIX.toLong()).toInt())
            for (p in 0..(bytes - HEADER) step SECTOR.toInt()) {
                val nav = parse(prefix, p, p.toLong()) ?: continue
                return DvdTimeline(nav)
            }
            return null
        }

        private fun parse(data: ByteArray, offset: Int, position: Long): Nav? {
            if (offset < 0 || data.size - offset < HEADER) return null
            fun byte(i: Int) = data[offset + i].toInt() and 255
            fun word(i: Int) = byte(i) * 256 + byte(i + 1)
            fun dword(i: Int) = word(i) * 65536L + word(i + 2)
            // MPEG-2 pack + system header, then private_stream_2 PCI and DSI.
            if (dword(0) != 0x1baL || byte(4) and 0xc4 != 0x44 || dword(14) != 0x1bbL ||
                dword(38) != 0x1bfL || word(42) != 0x3d4 || byte(44) != 0 ||
                dword(1024) != 0x1bfL || word(1028) != 0x3fa || byte(1030) != 1) return null
            val block = dword(45)
            val start = dword(57)
            val end = dword(61)
            val scr = dword(1031)
            val extent = dword(1039)
            val vob = word(1055)
            if (block != dword(1035) || vob == 0 || byte(1058) == 0 ||
                extent !in 1..4095L || end - start !in 1..180_000L ||
                start - scr !in 0..180_000L) return null
            return Nav(position + (extent + 1) * SECTOR, block, block + extent + 1, scr, start, end, vob)
        }
    }

    private data class Nav(
        val next: Long, val block: Long, val nextBlock: Long, val scr: Long, val start: Long, val end: Long, val vob: Int,
    )

    private class Clock(var applied: Long, var high: Long)
    private var nav = first
    private var shiftTicks = 0L
    private val streams = mutableMapOf<Int, Clock>()
    var nextPosition = first.next
        private set

    fun reset() {
        nav = first
        shiftTicks = 0
        streams.clear()
        nextPosition = first.next
    }

    fun observe(position: Long, header: ByteArray) {
        if (position != nextPosition) return
        val current = parse(header, 0, position)
        if (current == null || current.block != nav.nextBlock) {
            // Broken links or non-linear angle data cannot establish a reset.
            nextPosition = Long.MAX_VALUE
            return
        }
        val step = nav.end - current.start
        if (current.vob != nav.vob && current.scr < 90_000L && nav.scr > current.scr + 180_000L &&
            step > 180_000L && shiftTicks + step < 86_400L * 90_000L) {
            shiftTicks += step
        }
        nav = current
        nextPosition = current.next
    }

    fun timeUs(streamId: Int, rawUs: Long): Long {
        if (rawUs !in -DAY_US..DAY_US) return rawUs
        val offset = shiftTicks * 1_000_000L / 90_000L
        val clock = streams.getOrPut(streamId) { Clock(offset, rawUs) }
        // Audio and video may emit their previous buffered sample AFTER the
        // new NAV. Apply the same shift to each only once its own clock rolls.
        if (clock.applied < offset && clock.high - rawUs > 2_000_000L) {
            clock.applied = offset
            clock.high = rawUs
        }
        clock.high = maxOf(clock.high, rawUs)
        return rawUs + clock.applied
    }
}
