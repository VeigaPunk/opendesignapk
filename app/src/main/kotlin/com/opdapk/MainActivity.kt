package com.opdapk

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.core.splashscreen.SplashScreen
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.opdapk.core.data.LocalAppGraph
import com.opdapk.core.data.settings.Settings
import com.opdapk.core.data.settings.ThemeMode
import com.opdapk.core.designsystem.theme.OpdTheme
import com.opdapk.core.voice.LocalVoice
import com.opdapk.nav.AppNavHost
import com.opdapk.nav.LaunchRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    /** What the user arrived with, consumed once by the navigation graph. */
    private val launch = MutableStateFlow<LaunchRequest?>(null)

    /**
     * True once the launch intent has been read. A configuration change recreates the activity with
     * the same intent still attached, and replaying it would reopen the screen the user already
     * acted on (a pairing link would land on the pairing form again, over a paired app). The flag
     * is saved in the instance state, because the recreated activity starts with a fresh field.
     */
    private var launchConsumed = false

    /** The stored look, collected before the first frame so a light theme never starts dark. */
    private val themeSettings = MutableStateFlow(Settings())

    private var settingsRead = false

    private companion object {
        const val SPLASH_LIMIT_MILLIS = 1_500L
        const val STATE_LAUNCH_CONSUMED = "opdapk.launchConsumed"
    }

    private val graph: com.opdapk.core.data.AppGraph
        get() = (application as OpdApplication).graph

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        holdSplash(splash)
        enableEdgeToEdge()
        launchConsumed = savedInstanceState?.getBoolean(STATE_LAUNCH_CONSUMED) == true
        if (!launchConsumed) {
            launchConsumed = true
            launch.value = LaunchRequest.from(intent)
        }

        setContent {
            val settings by themeSettings.collectAsStateWithLifecycle()
            val systemDark = isSystemInDarkTheme()
            val dark = when (settings.themeMode) {
                ThemeMode.SYSTEM -> systemDark
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }
            SideEffect {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark },
                    navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark },
                )
            }
            OpdTheme(darkTheme = dark, dynamicColor = settings.dynamicColor, mono = settings.codeFont) {
                CompositionLocalProvider(LocalAppGraph provides graph, LocalVoice provides (application as OpdApplication).voice) {
                    val request by launch.collectAsStateWithLifecycle()
                    AppNavHost(launch = request, onLaunchHandled = { launch.value = null })
                }
            }
        }
    }

    /**
     * Keeps the splash up until the theme and the stored pairing are known, so the first frame is
     * already the right colours and the right screen. A storage read that never answers must not
     * keep the app closed, so the splash also lets go after [SPLASH_LIMIT_MILLIS].
     */
    private fun holdSplash(splash: SplashScreen) {
        val startedAt = SystemClock.uptimeMillis()
        splash.setKeepOnScreenCondition {
            val ready = settingsRead && graph.gateway.state.value.loaded
            !ready && SystemClock.uptimeMillis() - startedAt < SPLASH_LIMIT_MILLIS
        }
        lifecycleScope.launch {
            graph.settings.settings.collect { settings ->
                themeSettings.value = settings
                settingsRead = true
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_LAUNCH_CONSUMED, launchConsumed)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        launchConsumed = true
        launch.value = LaunchRequest.from(intent)
    }
}
