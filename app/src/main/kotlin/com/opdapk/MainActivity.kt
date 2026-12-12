package com.opdapk

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.opdapk.core.data.LocalAppGraph
import com.opdapk.core.data.settings.Settings
import com.opdapk.core.data.settings.ThemeMode
import com.opdapk.core.designsystem.theme.OpdTheme
import com.opdapk.nav.AppNavHost
import com.opdapk.nav.LaunchRequest
import kotlinx.coroutines.flow.MutableStateFlow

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

    private companion object {
        const val STATE_LAUNCH_CONSUMED = "opdapk.launchConsumed"
    }

    private val graph: com.opdapk.core.data.AppGraph
        get() = (application as OpdApplication).graph

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        launchConsumed = savedInstanceState?.getBoolean(STATE_LAUNCH_CONSUMED) == true
        if (!launchConsumed) {
            launchConsumed = true
            launch.value = LaunchRequest.from(intent)
        }

        setContent {
            val settings by graph.settings.settings.collectAsStateWithLifecycle(Settings())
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
            OpdTheme(darkTheme = dark, dynamicColor = settings.dynamicColor) {
                CompositionLocalProvider(LocalAppGraph provides graph) {
                    val request by launch.collectAsStateWithLifecycle()
                    AppNavHost(launch = request, onLaunchHandled = { launch.value = null })
                }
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
