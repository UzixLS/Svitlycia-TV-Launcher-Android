package org.quiettv.launcher.player

/**
 * Media3 supplies Annex B configuration (SPS plus PPS) and converts samples to
 * start codes. Inspect only the declared AVC SPS, never search arbitrary data.
 * The native extension is ordered after platform decoders, so it only wins
 * when the platform does not advertise full support for this profile.
 */
internal object High10Avc {
    const val CODEC = 13

    fun accepts(mime: String?, init: List<ByteArray>): Boolean {
        if (mime != "video/avc" || init.size !in 1..8) return false
        var total = 0
        for (part in init) {
            if (part.size !in 4..65536 || part.size > 65536 - total || prefix(part) < 0) return false
            total += part.size
        }
        val sps = init.first()
        val at = prefix(sps)
        if (at + 4 >= sps.size || sps[at].toInt() and 0x9f != 7) return false
        // High 10 and High 4:4:4 Predictive. Unsupported pixel layouts are
        // rejected by the decoder before rendering.
        return when (sps[at + 1].toInt() and 255) {
            110, 244 -> true
            else -> false
        }
    }

    private fun prefix(data: ByteArray): Int = when {
        data[0] != 0.toByte() || data[1] != 0.toByte() -> -1
        data[2] == 1.toByte() -> 3
        data[2] == 0.toByte() && data[3] == 1.toByte() -> 4
        else -> -1
    }
}
