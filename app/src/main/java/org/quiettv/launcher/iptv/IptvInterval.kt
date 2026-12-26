package org.quiettv.launcher.iptv

/** Declaration order is the menu order. Profiles and backups store hours, never ordinals. */
internal enum class IptvInterval(val hours: Int) {
    MANUAL(0), HOURLY(1), SIX_HOURS(6), TWELVE_HOURS(12), DAILY(24), THREE_DAYS(72), WEEKLY(168);

    companion object {
        fun fromHours(hours: Int) = entries.firstOrNull { it.hours == hours }
    }
}
