package org.quiettv.launcher.e2e

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import androidx.compose.foundation.lazy.LazyListState
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import org.quiettv.launcher.channels.ChannelCard
import org.quiettv.launcher.channels.ChannelRows
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.TvApp
import org.quiettv.launcher.data.Volume
import org.quiettv.launcher.data.VolumeStatus
import org.quiettv.launcher.home.Item
import org.quiettv.launcher.prefs.Mode
import org.quiettv.launcher.prefs.Preferences
import org.quiettv.launcher.prefs.SectionSettings
import org.quiettv.launcher.prefs.SectionView

internal const val DISK = "usb:test-0001"
internal const val SECOND_DISK = "usb:test-0002"

/** Observe settled frames on the UI thread, without retaining catalogue snapshots. */
internal object HomePaint {
    private var frame = 0L
    private var key = ""
    var options: LazyListState? = null
    var picture: Pair<Int, Int>? = null
        private set
    fun record(time: Long, focused: String, image: Bitmap?) {
        frame = time
        key = focused
        picture = image?.let { it.width to it.height }
    }

    fun matches(time: Long, focused: String) = frame == time && key == focused
}

/** A TV listings source with no permission request, external package lookup or remote artwork. */
internal object FeedFixture {
    private const val OWNER = "org.quiettv.launcher.e2e"
    const val FEED = "channel:$OWNER:provider:library"
    private val first = MutableStateFlow(1)
    var enabled = false
    fun observe(): Flow<Int> = first
    fun removeFirst() { first.value = 2 }

    fun read() = ChannelRows { "Library" }.apply {
        channel(1L, OWNER, "TYPE_PREVIEW", "Highlights", "library")
        for (i in first.value..12) {
            val resource = if (i <= 6) "svitlycia_badge" else "svitlycia_banner"
            program(i.toLong(), 1L, OWNER, "Preview $i", "fixture://library/$i", 0L,
                poster = "android.resource://$OWNER/mipmap/$resource")
        }
    }.result()

    // Only the separate test APK may be launched, from favorites, shortcuts or the viewer picker.
    fun open(@Suppress("UNUSED_PARAMETER") card: ChannelCard): Boolean = error("Unexpected program launch")
}

internal fun disk(entries: List<Entry>, id: String = DISK) =
    Volume(id, "Test drive", VolumeStatus.READY, entries)

internal fun film(id: String, title: String = id.substringAfterLast('/')) =
    Entry("$id.mp4", title, Kind.VIDEO, size = 1234, modified = 12)

internal fun folder(id: String, vararg children: Entry) =
    Entry(id, id.substringAfterLast('/'), Kind.FOLDER, children = children.toList())

internal fun Entry.at(volume: String = DISK) = Item.keyOf(volume, id)

internal fun driveFirst(view: SectionView, limit: Int? = null) = Preferences(
    mode = Mode.DARK, language = "en",
    sections = SectionSettings(
        order = listOf(DISK, SECOND_DISK),
        views = mapOf(DISK to view),
        limits = if (limit == null) emptyMap() else mapOf(DISK to limit),
    ),
)

private const val PACKAGE = "org.quiettv.launcher.e2e.target"
internal val receiverId = ComponentName(PACKAGE, "$PACKAGE.SampleActivity").flattenToString()

internal fun Driver.addSampleApp() {
    val icon = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
    icon.eraseColor(0xff3e8b95.toInt())
    model.fixtureApps(listOf(TvApp(receiverId, "Fixture viewer", icon)))
}

/** Opening an app must actually resume the second APK, then return to the same launcher. */
internal suspend fun Driver.expectRecipient(operation: String, press: suspend () -> Unit) {
    val owner = activity
    var paused = false
    var resumed = false
    val observer = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_PAUSE) paused = true
        if (paused && event == Lifecycle.Event.ON_RESUME) resumed = true
    }
    var reply: String? = null
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            reply = intent.getStringExtra("operation")
        }
    }
    ContextCompat.registerReceiver(owner, receiver, IntentFilter("$PACKAGE.RESULT"),
        "$PACKAGE.RUN", null, ContextCompat.RECEIVER_EXPORTED)
    owner.lifecycle.addObserver(observer)
    try {
        press()
        until("signed test recipient: $operation") { reply != null }
        check(reply == operation)
        until("launcher resumed after $operation") {
            resumed && activity === owner && owner.hasWindowFocus() && model.player == null
        }
    } finally {
        owner.lifecycle.removeObserver(observer)
        owner.unregisterReceiver(receiver)
    }
}
