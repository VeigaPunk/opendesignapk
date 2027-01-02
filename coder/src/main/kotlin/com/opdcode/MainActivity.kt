package com.opdcode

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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.opdapk.core.designsystem.theme.OpdTheme
import com.opdapk.core.voice.LocalVoice
import com.opdcode.data.ThemeMode
import com.opdcode.ui.CoderApp
import com.opdcode.ui.common.LocalGraph
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {
    /** The project a notification asked for, until the app has opened it. */
    private val requested = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) requested.value = intent.getStringExtra(EXTRA_PROJECT)
        val graph = (application as CoderApplication).graph
        val voice = (application as CoderApplication).voice
        setContent {
            val settings by graph.settings.settings.collectAsState()
            val dark = when (settings.theme) {
                ThemeMode.DARK -> true
                ThemeMode.LIGHT -> false
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
            }
            SideEffect {
                val style = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            OpdTheme(darkTheme = dark, mono = settings.mono) {
                CompositionLocalProvider(LocalGraph provides graph, LocalVoice provides voice) {
                    val project by requested.collectAsState()
                    CoderApp(project, onRequestHandled = { requested.value = null })
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        (application as CoderApplication).graph.own.lookAgain()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        requested.value = intent.getStringExtra(EXTRA_PROJECT)
    }

    companion object {
        const val EXTRA_PROJECT = "com.opdcode.project"
    }
}
