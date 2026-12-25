package org.quiettv.launcher.iptv

// Unknown query fields can select the channel itself. Keep their order and original encoding.
private val transient = setOf(
    "token", "access_token", "auth_token", "authtoken", "signature", "sig", "expires", "expiry",
    "hdnts", "hdnea", "wstime", "wssecret", "x-amz-signature", "x-amz-date", "x-amz-expires",
)

private fun stationId(station: IptvChannel): String {
    val query = station.url.substringAfter('?', "")
    val address = if (query.isEmpty()) station.url else {
        val fields = query.split('&').filterNot {
            '=' in it && it.substringBefore('=').lowercase() in transient
        }
        station.url.substringBefore('?') + if (fields.isEmpty()) "" else "?" + fields.joinToString("&")
    }
    return iptvId("station", address, station.group, station.title)
}

/**
 * Use the same durable identity when a CDN rotates a signed query. Ambiguous stations keep
 * their exact stream keys. Count even temporarily unavailable rows before filtering.
 */
internal fun stationIds(channels: List<IptvChannel>): List<String> {
    val normalized = channels.map(::stationId)
    val counts = normalized.groupingBy { it }.eachCount()
    return normalized.mapIndexed { i, key -> if (counts[key] == 1) key else channels[i].key }
}
