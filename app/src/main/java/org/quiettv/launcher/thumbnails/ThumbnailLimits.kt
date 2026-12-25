package org.quiettv.launcher.thumbnails

/** Maximum compressed image and decoded size. Reject bogus dimensions before allocating. */
internal const val MAX_IMAGE = 8 * 1024 * 1024
internal const val LONG_EDGE = 480
internal const val MAX_PROBE = 3L * 1024 * 1024

internal fun previewBudget(bytes: Long): Long = if (bytes <= 0L) 0L else minOf(MAX_PROBE, bytes - ((bytes - 1) / 4 + 1))

internal fun thumbnailSample(width: Int, height: Int): Int? {
    if (width !in 1..32_768 || height !in 1..32_768 || width.toLong() * height > 130_000_000L) return null
    var sample = 1
    while (maxOf(width, height) >= sample * LONG_EDGE * 2) sample *= 2
    return sample
}

internal fun imageFrame(width: Int, height: Int): Pair<Int, Int> {
    if (width <= 0 || height <= 0) return LONG_EDGE to LONG_EDGE
    val scale = LONG_EDGE.toDouble() / maxOf(width, height).coerceAtLeast(LONG_EDGE)
    return (width * scale).toInt().coerceAtLeast(1) to (height * scale).toInt().coerceAtLeast(1)
}
