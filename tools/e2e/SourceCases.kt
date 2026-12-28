package org.quiettv.launcher.e2e

import android.view.KeyEvent.*
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.delay
import org.quiettv.launcher.R
import org.quiettv.launcher.data.VolumeStatus
import org.quiettv.launcher.iptv.ChannelCheck
import org.quiettv.launcher.iptv.IptvRef
import org.quiettv.launcher.iptv.IptvStore
import org.quiettv.launcher.network.NetworkStore
import org.quiettv.launcher.smb.SmbCatalog
import org.quiettv.launcher.smb.SmbLocation

internal val sourceCases: Map<String, suspend Driver.() -> Unit> = mapOf(
    "smb_reconnect" to { reconnect() },
    "smb_wire" to { networkMovie() },
    "iptv_checks" to { playlists(play = false) },
    "iptv_live" to { playlists(play = true) },
    "backup_plain" to { archive(protected = false) },
    "backup_password" to { archive(protected = true) },
)

internal suspend fun Driver.settings(id: String) {
    tap(KEYCODE_MENU)
    choose("SETTINGS")
    choose(id)
}

private val local = InetAddress.getByName("127.0.0.1")

/** The unavailable server closes the real SMBJ negotiation. For recovery provide a
 * deterministic listing at the transport boundary; the result still passes through
 * SmbCatalog, NetworkCatalog, Android Keystore and real launcher navigation. */
internal object Share {
    @Volatile var wirePort = -1
    @Volatile var online = false
    @Volatile var port = -1
    val requests = AtomicInteger()
    @Volatile var sequence: Map<String, List<Pair<String, Long?>>>? = null
    val listed = CopyOnWriteArrayList<String>()
    @Volatile var beforeDirectory: ((String) -> Unit)? = null

    fun check(location: SmbLocation): Boolean {
        require(location.share == "MEDIA")
        if (wirePort > 0) {
            require(location.host == "10.0.2.2" && location.port == wirePort && location.username.isEmpty())
            return false // Never provide synthetic directory entries for the wire test.
        }
        require(location.host == "127.0.0.1" && location.port == port)
        return online
    }

    fun list(location: SmbLocation, path: String, catalog: SmbCatalog): Boolean {
        if (!check(location)) return false
        requests.incrementAndGet()
        sequence?.let { tree ->
            listed.add(path)
            beforeDirectory?.invoke(path)
            for ((name, size) in tree.getValue(path)) catalog.add(name, size == null, size ?: 0L, 300)
            return true
        }
        when (path) {
            "" -> catalog.add("Series", true, 0, 0)
            "Series" -> catalog.add("Episode.mp4", false, 500, 300)
            else -> error("Unexpected folder")
        }
        return true
    }
}

/** The Android emulator routes 10.0.2.2 to the host's loopback interface. */
private suspend fun Driver.networkMovie() {
    check(Share.wirePort > 0)
    settings("NETWORK")
    choose("add")
    choose("host")
    type("smb://10.0.2.2:${Share.wirePort}/MEDIA")
    choose("save")
    until("SMB2 guest share", 20_000) {
        model.volumes.singleOrNull()?.status == VolumeStatus.READY && model.network.folders.value.size == 1
    }
    check(NetworkStore(activity).verifiedIndex().size == 1)
    home()
    tap(KEYCODE_DPAD_DOWN)
    until("SMB2 remote movie") { nav.structure.file(key)?.entry?.title == "movie" }
    val entry = checkNotNull(nav.structure.file(key)).entry
    check(entry.size == activity.assets.openFd("seek.mp4").use { it.length })
    check(checkNotNull(entry.uri).authority != MediaFixtures.SHARE && Share.requests.get() == 0)
    seekMovie(paused = true, wire = true)
    check(MediaFixtures.wireBytes.get() > 0 && Share.requests.get() == 0)
    metric("smb_bytes", MediaFixtures.wireBytes.get())
}

private suspend fun Driver.reconnect() {
    ServerSocket(0, 4, local).use { socket ->
        Share.port = socket.localPort
        val failures = AtomicInteger()
        thread(isDaemon = true) {
            while (!socket.isClosed) {
                val peer = runCatching { socket.accept() }.getOrNull() ?: break
                peer.use { failures.incrementAndGet() }
            }
        }
        settings("NETWORK")
        choose("add")
        choose("host")
        type("smb://127.0.0.1:${Share.port}/MEDIA")
        choose("save")
        until("SMB failure offers offline save", 16_000) { choices.any { it.id == "offline" } }
        check(failures.get() > 0 && model.network.folders.value.isEmpty())
        choose("offline")
        until("saved offline source", 16_000) {
            model.volumes.singleOrNull()?.status == VolumeStatus.ERROR
        }
        check(NetworkStore(activity).verifiedIndex().size == 1)
        home()
        tap(KEYCODE_DPAD_DOWN)
        until("offline share focused") { key.startsWith("status:smb:") }
        Share.online = true
        tap(KEYCODE_DPAD_CENTER)
        until("online root") { nav.structure.file(key)?.entry?.title == "Series" }
        tap(KEYCODE_DPAD_CENTER)
        until("network directory opened") { nav.structure.file(key)?.entry?.title == "Episode" }
        check(Share.requests.get() >= 2)
        tap(KEYCODE_BACK)
        until("network focus restored") { nav.structure.file(key)?.entry?.title == "Series" }
        settings("NETWORK")
        choose(model.network.folders.value.single().id)
        choose("remove")
        until("delete confirmation") { option?.id == "cancel" }
        choose("remove")
        until("section removed") { model.network.folders.value.isEmpty() && model.volumes.isEmpty() }
        home()
    }
}

/** Real HTTP on the device loopback only. No DNS, server account or public streams. */
internal object Stations {
    // The test copy publishes the ref actually composed on DETAIL, on Main.
    var detail: IptvRef? = null
    @Volatile var port = -1
    @Volatile var outage = false
    @Volatile var recover = false
    val visits = CopyOnWriteArrayList<String>()
    private val playlist = """#EXTM3U
#EXTINF:-1 group-title="Lab",Always
/live.m3u8
#EXTINF:-1 group-title="Lab",Returns
/retry.ts
#EXTINF:-1 group-title="Lab",Offline
/missing.ts
"""
    private val manifest = """#EXTM3U
#EXT-X-TARGETDURATION:5
#EXT-X-MEDIA-SEQUENCE:0
#EXTINF:4.04,
part.ts
#EXT-X-ENDLIST
"""

    fun serve(segment: ByteArray): Closeable {
        val socket = ServerSocket(0, 6, local)
        port = socket.localPort
        thread(isDaemon = true) {
            while (!socket.isClosed) {
                val peer = runCatching { socket.accept() }.getOrNull() ?: break
                runCatching {
                    peer.use {
                        it.soTimeout = 2_000
                        val input = it.getInputStream().bufferedReader()
                        val path = input.readLine().substringAfter("GET ").substringBefore(' ')
                        while (!input.readLine().isNullOrEmpty()) Unit
                        visits.add(path)
                        val body = when (path) {
                            "/list.m3u" -> if (!outage) playlist.toByteArray() else null
                            "/live.m3u8" -> manifest.toByteArray()
                            "/part.ts" -> segment
                            "/retry.ts" -> if (visits.count { p -> p == path } > 1) segment else null
                            "/missing.ts" -> if (recover) segment else null
                            else -> null
                        }
                        val status = if (body == null) "503 Unavailable" else "200 OK"
                        val header = "HTTP/1.1 $status\r\nContent-Length: ${body?.size ?: 0}\r\nConnection: close\r\n\r\n"
                        val output = it.getOutputStream()
                        output.write(header.toByteArray())
                        if (body != null) output.write(body)
                    }
                }
            }
        }
        return socket
    }
}

private suspend fun Driver.playlists(play: Boolean) {
    val channels = model.iptv.playlists
    val strings = activity.createConfigurationContext(
        android.content.res.Configuration(activity.resources.configuration).apply { setLocale(java.util.Locale.ENGLISH) }
    )
    fun page(title: String, selected: String) = menu == "IPTV" && panel == title &&
        Scene.optionFocus && option?.id == selected
    fun editor(selected: String) = page(strings.getString(R.string.iptv_add), selected) &&
        choices.map { it.id } == listOf("name", "link", "interval", "hide", "save")
    fun details(ref: IptvRef) = page(ref.label, "refresh") &&
        choices.map { it.id } == listOf("refresh", "edit", "remove") &&
        Stations.detail == ref && channels.value.singleOrNull() == ref &&
        Scene.help.contains(strings.getString(R.string.iptv_counts, ref.loaded, ref.hiddenCount))

    Stations.serve(activity.assets.open("live.ts").use { it.readBytes() }).use {
        settings("IPTV")
        until("playlist list") { page(strings.getString(R.string.iptv_title), "add") }
        check(channels.value.isEmpty() && Stations.visits.isEmpty())
        choose("add")
        until("playlist editor") { editor("name") }
        choose("name")
        type("Local")
        until("playlist name committed") { editor("name") && option?.value == "Local" }
        choose("link")
        type("http://192.168.9.9:${Stations.port}/list.m3u")
        until("playlist link masked") { editor("link") && option?.value == "••••••" }
        choose("interval")
        until("playlist schedule") {
            page(strings.getString(R.string.iptv_interval), "24") && option?.tick == true &&
                choices.any { it.id == "0" }
        }
        choose("0")
        until("manual schedule selected") {
            editor("interval") && option?.value == strings.getString(R.string.iptv_manual)
        }
        choose("hide")
        until("channel filter enabled") { editor("hide") && option?.value == strings.getString(R.string.enabled) }
        choose("save")
        until("two-pass availability", 20_000) {
            channels.value.singleOrNull()?.let { ref -> !ref.busy && ref.check == ChannelCheck.VERIFIED } == true
        }
        val ref = channels.value.single()
        check(ref.label == "Local" && ref.loaded == 3 && ref.hiddenCount == 1 && ref.intervalHours == 0)
        until("saved playlist details") { details(ref) }
        check(Stations.visits == listOf("/list.m3u", "/live.m3u8", "/part.ts", "/retry.ts", "/missing.ts",
            "/retry.ts", "/missing.ts"))
        fun names() = model.volumes.singleOrNull()?.entries?.singleOrNull()?.children?.map { it.title }
        val available = listOf("Always", "Returns")
        until("hidden channel removed") { names() == available }
        if (!play) {
            Stations.outage = true
            choose("refresh")
            until("failed refresh") { channels.value.single().let { !it.busy && it.error != null } }
            val failed = channels.value.single()
            check(failed.id == ref.id && failed.hiddenCount == 1 && failed.lastSuccessMs == ref.lastSuccessMs)
            until("failed playlist details") {
                details(failed) && Scene.help.contains(strings.getString(R.string.iptv_network))
            }
            check(names() == available)
            Stations.outage = false
            Stations.recover = true
            choose("refresh")
            until("restored channel") { names() == available + "Offline" && !channels.value.single().busy }
            val restored = channels.value.single()
            check(restored.id == ref.id && restored.error == null && restored.check == ChannelCheck.VERIFIED &&
                restored.loaded == 3 && restored.hiddenCount == 0)
            until("restored playlist details") { details(restored) }
            check(IptvStore(activity).load(strict = true).single().hidden.isEmpty())
            choose("remove")
            until("playlist removal confirmation") {
                page(strings.getString(R.string.iptv_remove_title), "cancel") &&
                    choices.map { it.id } == listOf("cancel", "confirm") && Scene.help == ref.label
            }
            choose("confirm")
            until("cleared IPTV") { channels.value.isEmpty() && model.volumes.isEmpty() }
            until("playlist list after removal") {
                page(strings.getString(R.string.iptv_title), "add") && choices.none { it.id == ref.id }
            }
            home()
            return
        }
        home()
        tap(KEYCODE_DPAD_DOWN)
        until("playlist group") { nav.structure.file(key)?.entry?.title == "Lab" }
        tap(KEYCODE_DPAD_CENTER)
        until("first channel") { nav.structure.file(key)?.entry?.title == "Always" }
        tap(KEYCODE_DPAD_CENTER)
        suspend fun decoded(name: String, previous: Int) {
            until("live $name", 15_000) {
                val player = MediaFixtures.session
                player?.current?.title == name && player.engine?.isPlaying == true && player.live &&
                    MediaFixtures.frames >= previous + 2
            }
        }
        decoded("Always", 0)
        val before = MediaFixtures.frames
        tap(KEYCODE_DPAD_RIGHT)
        decoded("Returns", before)
        check(MediaFixtures.heldSteps.isEmpty())
        tap(KEYCODE_BACK)
        until("live back") { model.player == null && nav.structure.file(key)?.entry?.title == "Returns" }
        check(activity.getSharedPreferences("player_positions", 0).all.isEmpty())
    }
}
