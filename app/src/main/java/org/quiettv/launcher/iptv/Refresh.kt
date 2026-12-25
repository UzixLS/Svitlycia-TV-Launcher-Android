package org.quiettv.launcher.iptv

internal data class IptvRef(
    val id: String,
    val label: String,
    val intervalHours: Int,
    val hideUnavailable: Boolean,
    val lastSuccessMs: Long,
    val busy: Boolean,
    val error: IptvError?,
    val count: Int,
    val hiddenCount: Int = 0,
    val phase: Int = 0,
    val checked: Int = 0,
    val total: Int = 0,
    val presetId: IptvPreset? = null,
)

internal data class RefreshProgress(
    val phase: Int = 0, val checked: Int = 0, val total: Int = 0, val error: IptvError? = null,
)

internal fun isDue(hours: Int, lastSuccessMs: Long, nowMs: Long): Boolean =
    hours > 0 && (lastSuccessMs <= 0L || nowMs < lastSuccessMs || nowMs - lastSuccessMs >= hours * 3_600_000L)
