package org.quiettv.launcher

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.view.ContextThemeWrapper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.LocalActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import org.quiettv.launcher.home.*
import java.util.Locale

class MainActivity : ComponentActivity() {
    private val model by viewModels<HomeModel>()
    private var launchIntent by mutableStateOf(Intent())
    private val ask = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        // onResume observes the resulting grant once, including partial image selection.
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        launchIntent = intent
        WindowCompat.setDecorFitsSystemWindows(window, false)
        immersive()
        setContent {
            val original = LocalConfiguration.current
            val language = model.prefs.language
            val config = remember(original, language) {
                Configuration(original).apply {
                    if (language.isNotEmpty()) setLocale(Locale.forLanguageTag(language))
                }
            }
            // Keep the Activity in the wrapper chain for result launchers, back dispatch and players.
            val local = remember(config) {
                ContextThemeWrapper(this@MainActivity, R.style.QuietTheme).apply {
                    applyOverrideConfiguration(config)
                }
            }
            CompositionLocalProvider(
                LocalActivity provides this@MainActivity,
                LocalConfiguration provides config,
                LocalContext provides local,
            ) {
                QuietHome(
                    model,
                    onPermission = { ask.launch(requiredMediaPermissions()) },
                    testingMuted = BuildConfig.SILENT_DEVICE_TEST,
                    isHome = launchIntent.hasCategory(Intent.CATEGORY_HOME),
                    exit = { finish() },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        model.resume()
    }

    override fun onPause() {
        model.pause()
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        launchIntent = intent
        if (intent.hasCategory(Intent.CATEGORY_HOME)) model.home()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        ShortcutService.quietTvFocused = hasFocus
        if (hasFocus) immersive()
    }

    private fun immersive() {
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }
}
