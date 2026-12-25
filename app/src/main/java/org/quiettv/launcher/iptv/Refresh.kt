package org.quiettv.launcher.iptv

internal enum class ChannelCheck { OFF, INCOMPLETE, VERIFIED }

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
    val verified: Boolean = false,
    val pending: Boolean = false,
) {
    val loaded: Int get() = count + hiddenCount
    val check: ChannelCheck get() = when {
        !hideUnavailable -> ChannelCheck.OFF
        verified && lastSuccessMs > 0 && loaded > 0 -> ChannelCheck.VERIFIED
        else -> ChannelCheck.INCOMPLETE
    }
    val previous: Boolean
        get() = lastSuccessMs > 0 && (busy || pending || error != null || check == ChannelCheck.INCOMPLETE)
}

internal fun IptvSnapshot.reference(candidate: IptvSnapshot?, busy: Boolean, state: RefreshProgress): IptvRef {
    val display = if (channels.isEmpty()) candidate ?: this else this
    return IptvRef(id, label, intervalHours, hideUnavailable, lastSuccessMs, busy, state.error,
        display.channels.size - display.hidden.size, display.hidden.size, state.phase, state.checked, state.total,
        IptvPreset.find(this), verified = display === this && verified, pending = candidate != null)
}

internal data class RefreshProgress(
    val phase: Int = 0, val checked: Int = 0, val total: Int = 0, val error: IptvError? = null,
)

internal fun isDue(hours: Int, lastSuccessMs: Long, nowMs: Long): Boolean =
    hours > 0 && (lastSuccessMs <= 0L || nowMs < lastSuccessMs || nowMs - lastSuccessMs >= hours * 3_600_000L)
