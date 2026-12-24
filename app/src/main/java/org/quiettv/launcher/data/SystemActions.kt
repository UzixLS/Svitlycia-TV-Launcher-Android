package org.quiettv.launcher.data

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.service.notification.NotificationListenerService
import kotlinx.coroutines.flow.MutableStateFlow

fun openSystemSettings(context: Context): Boolean =
    context.tryOpen(Intent(Settings.ACTION_SETTINGS))

fun openNotifications(context: Context): Boolean =
    context.tryOpen(Intent("com.android.tv.NOTIFICATIONS_PANEL"))

fun openNotificationAccess(context: Context): Boolean {
    if (Build.VERSION.SDK_INT >= 30) {
        val detail = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
            .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, listenerId(context).flattenToString())
        if (context.tryOpen(detail)) return true
    }
    return context.tryOpen(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
}

internal fun listenerId(context: Context) = ComponentName(context, SessionListener::class.java)

fun notificationAccess(context: Context): Boolean = try {
    val component = listenerId(context)
    if (Build.VERSION.SDK_INT >= 27) {
        context.getSystemService(NotificationManager::class.java)
            ?.isNotificationListenerAccessGranted(component) == true
    } else {
        Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
            ?.split(':')?.any { ComponentName.unflattenFromString(it) == component } == true
    }
} catch (_: SecurityException) {
    false
}

/** A media-session permission bridge only. No notification contents are processed or stored. */
class SessionListener : NotificationListenerService() {
    internal companion object {
        val connected = MutableStateFlow(false)
    }

    override fun onListenerConnected() {
        connected.value = true
    }

    override fun onListenerDisconnected() {
        connected.value = false
    }

    override fun onDestroy() {
        connected.value = false
        super.onDestroy()
    }
}
