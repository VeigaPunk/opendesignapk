package com.opdcode

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.window.ComposeUIViewController
import com.opdapk.core.designsystem.theme.OpdTheme
import com.opdcode.data.ThemeMode
import com.opdcode.ui.CoderApp
import com.opdcode.ui.common.LocalGraph
import kotlinx.coroutines.flow.MutableStateFlow
import opd.phone.NoticeBoard
import platform.UIKit.UIUserInterfaceStyle
import platform.UIKit.UIViewController

/** The app as the Swift side sees it. */
object Main {
    /** The project a notice asked for, until the app has opened it. */
    private val requested = MutableStateFlow<String?>(null)
    private lateinit var graph: AppGraph

    /** Call while the app is starting. */
    fun start() {
        opd.jvm.pageScheme = "opdcode"
        opd.phone.start()
        graph = AppGraph(opd.phone.app)
        NoticeBoard.listen { requested.value = it }
    }

    /** Whether a screen of the app can be seen. */
    fun visible(now: Boolean) {
        graph.runs.appVisible = now
    }

    fun screen(): UIViewController = ComposeUIViewController {
        val settings by graph.settings.settings.collectAsState()
        val dark = when (settings.theme) {
            ThemeMode.DARK -> true
            ThemeMode.LIGHT -> false
            ThemeMode.SYSTEM -> isSystemInDarkTheme()
        }
        SideEffect {
            // The status bar and the system's own sheets follow the app.
            opd.phone.window?.overrideUserInterfaceStyle = when (settings.theme) {
                ThemeMode.DARK -> UIUserInterfaceStyle.UIUserInterfaceStyleDark
                ThemeMode.LIGHT -> UIUserInterfaceStyle.UIUserInterfaceStyleLight
                ThemeMode.SYSTEM -> UIUserInterfaceStyle.UIUserInterfaceStyleUnspecified
            }
        }
        OpdTheme(darkTheme = dark, mono = settings.mono) {
            CompositionLocalProvider(LocalGraph provides graph) {
                val project by requested.collectAsState()
                CoderApp(project, onRequestHandled = { requested.value = null })
            }
        }
    }
}
