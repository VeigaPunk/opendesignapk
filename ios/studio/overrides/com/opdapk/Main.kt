package com.opdapk

import android.net.Uri
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.window.ComposeUIViewController
import coil3.SingletonImageLoader
import com.opdapk.core.data.AppGraph
import com.opdapk.core.data.LocalAppGraph
import com.opdapk.core.data.connection.CloudConnection
import com.opdapk.core.data.settings.Settings
import com.opdapk.core.data.settings.ThemeMode
import com.opdapk.core.designsystem.theme.OpdTheme
import com.opdapk.core.network.GatewayClient
import com.opdapk.core.network.cloud.CloudEndpoints
import com.opdapk.core.network.cloud.CloudGateway
import com.opdapk.core.network.cloud.CloudStore
import com.opdapk.core.network.cloud.PhoneMediaInspector
import com.opdapk.nav.AppNavHost
import com.opdapk.nav.LaunchRequest
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import opd.phone.Awake
import platform.UIKit.UIUserInterfaceStyle
import platform.UIKit.UIViewController

/** The app as the Swift side sees it. */
object Main {
    /** What the person arrived with, until the app has dealt with it. */
    private val arrived = MutableStateFlow<LaunchRequest?>(null)

    /** The stored look; null until it has been read, so that a light theme never starts dark. */
    private val look = MutableStateFlow<Settings?>(null)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var graph: AppGraph

    /** Call while the app is starting. [pretendCloud] is for tests: an address on this device, or null for the real service. */
    fun start(pretendCloud: String?) {
        opd.jvm.pageScheme = "opdstudio"
        opd.phone.start()
        drawings()
        val context = opd.phone.app
        graph = AppGraph(context, createApi = { endpoint, token -> GatewayClient(endpoint, token) }, cloud = cloud(File(context.filesDir, "cloud"), pretendCloud))
        SingletonImageLoader.setSafe { pictures(it) { graph.currentClient } }
        scope.launch { graph.settings.settings.collect { look.value = it } }
        // iOS gives a few minutes at most; the task itself runs at the provider, and the app looks for it when it is opened again.
        val awake = Awake { }
        scope.launch { graph.ownWork.map { it > 0 }.distinctUntilChanged().collect { if (it) awake.start() else awake.stop() } }
    }

    private fun cloud(folder: File, pretend: String?): CloudConnection {
        val endpoints = pretend?.let(CloudEndpoints::loopback) ?: CloudEndpoints.Production
        val store = CloudStore(folder)
        val inspector = PhoneMediaInspector()
        return CloudConnection(endpoints.endpoint, store) { key, onKeyRejected -> CloudGateway(endpoints, store, key, inspector, onKeyRejected) }
    }

    /** A pairing link, or a file that was opened with the app. */
    fun open(address: String) {
        LaunchRequest.from(Uri.parse(address))?.let { arrived.value = it }
    }

    fun screen(): UIViewController = ComposeUIViewController {
        val stored by look.collectAsState()
        val settings = stored ?: return@ComposeUIViewController
        val dark = when (settings.themeMode) {
            ThemeMode.DARK -> true
            ThemeMode.LIGHT -> false
            ThemeMode.SYSTEM -> isSystemInDarkTheme()
        }
        SideEffect {
            // The status bar and the system's own sheets follow the app.
            opd.phone.window?.overrideUserInterfaceStyle = when (settings.themeMode) {
                ThemeMode.DARK -> UIUserInterfaceStyle.UIUserInterfaceStyleDark
                ThemeMode.LIGHT -> UIUserInterfaceStyle.UIUserInterfaceStyleLight
                ThemeMode.SYSTEM -> UIUserInterfaceStyle.UIUserInterfaceStyleUnspecified
            }
        }
        OpdTheme(darkTheme = dark, mono = settings.codeFont) {
            CompositionLocalProvider(LocalAppGraph provides graph) {
                val request by arrived.collectAsState()
                AppNavHost(launch = request, onLaunchHandled = { arrived.value = null })
            }
        }
    }
}
