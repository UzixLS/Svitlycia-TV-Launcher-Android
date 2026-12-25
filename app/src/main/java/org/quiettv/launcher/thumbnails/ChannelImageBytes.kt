package org.quiettv.launcher.thumbnails

import java.io.ByteArrayOutputStream
import java.io.InputStream

/** A bounded encoded raster. Decoding, dimension checks and sampling belong to the thumbnail decoder. */
internal object ChannelImageBytes {
    const val LIMIT = 3 * 1024 * 1024

    private val mimeTypes = setOf(
        "image/jpeg", "image/jpg", "image/pjpeg", "image/png", "image/webp", "image/gif",
        "image/bmp", "image/avif", "image/heif", "image/heic", "application/octet-stream",
        "binary/octet-stream",
    )
    private val brands = setOf("avif", "avis", "heic", "heix", "hevc", "hevx", "mif1", "msf1")

    fun accepts(type: String?) = type == null || type.substringBefore(';').trim().lowercase() in mimeTypes

    private fun raster(header: ByteArray): Boolean {
        fun byte(index: Int) = header[index].toInt() and 255
        fun tag(offset: Int, length: Int = 4) = String(header, offset, length, Charsets.US_ASCII)
        return byte(0) == 255 && byte(1) == 216 && byte(2) == 255 ||
            byte(0) == 137 && tag(1, 7) == "PNG\r\n\u001a\n" ||
            tag(0) == "RIFF" && tag(8) == "WEBP" ||
            tag(0, 6) == "GIF87a" || tag(0, 6) == "GIF89a" ||
            tag(0, 2) == "BM" || tag(4) == "ftyp" && tag(8) in brands
    }

    fun read(input: InputStream, expected: Long, active: () -> Boolean): ByteArray? {
        if (expected != -1L && expected !in 12L..LIMIT.toLong()) return null
        val header = ByteArray(12)
        var filled = 0
        while (filled < header.size) {
            if (!active()) return null
            val n = input.read(header, filled, header.size - filled)
            if (n <= 0) return null
            filled += n
        }
        if (!raster(header)) return null
        // Avoid a second full-size copy when Content-Length or the asset size is available.
        if (expected >= 0) {
            val result = header.copyOf(expected.toInt())
            while (filled < result.size) {
                if (!active()) return null
                val count = input.read(result, filled, minOf(16 * 1024, result.size - filled))
                if (count <= 0) return null
                filled += count
            }
            return if (active() && input.read() == -1) result else null
        }
        val output = ByteArrayOutputStream(16 * 1024)
        output.write(header)
        val buffer = ByteArray(16 * 1024)
        while (active()) {
            val count = input.read(buffer, 0, minOf(buffer.size, LIMIT - output.size() + 1))
            if (count < 0) return output.toByteArray()
            if (count == 0 || count > LIMIT - output.size()) return null
            output.write(buffer, 0, count)
        }
        return null
    }
}
