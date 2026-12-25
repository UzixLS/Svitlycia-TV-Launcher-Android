package org.quiettv.launcher.home

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import org.quiettv.launcher.R
import org.quiettv.launcher.ShortcutService

@Composable
internal fun GlobalShortcutPanel(done: () -> Unit) {
    val owner = LocalActivity.current ?: return
    var active by remember { mutableStateOf(false) }
    LifecycleResumeEffect(owner) {
        val manager = owner.getSystemService(AccessibilityManager::class.java)
        active = manager?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            ?.any { it.resolveInfo.serviceInfo.name == ShortcutService::class.java.name } == true
        onPauseOrDispose { }
    }
    val unavailable = stringResource(R.string.unavailable)
    val status = stringResource(if (active) R.string.enabled else R.string.disabled)
    Options(
        title = stringResource(R.string.global_shortcuts),
        options = listOf(
            Choice("settings", stringResource(R.string.global_open), status, next = true) {
                try {
                    owner.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                } catch (_: RuntimeException) {
                    Toast.makeText(owner, unavailable, Toast.LENGTH_SHORT).show()
                }
            },
            Choice("back", stringResource(R.string.go_back), apply = done),
        ),
        help = stringResource(R.string.global_explanation),
        initial = "back",
    )
}
