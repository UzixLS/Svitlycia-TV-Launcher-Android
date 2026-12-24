package org.quiettv.launcher.data

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate

/** Protected system broadcasts are hints only. Always re-read the authoritative state. */
internal fun Context.systemEvents(filter: IntentFilter): Flow<Unit> = callbackFlow {
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            trySend(Unit)
        }
    }
    ContextCompat.registerReceiver(this@systemEvents, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
    trySend(Unit)
    awaitClose { unregisterReceiver(receiver) }
}.conflate()
