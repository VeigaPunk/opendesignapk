package com.opdapk.nav

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.opdapk.core.data.LocalAppGraph
import com.opdapk.core.model.DesignRoute
import com.opdapk.core.model.LibraryRoute
import com.opdapk.core.model.OpdJson
import com.opdapk.core.model.PipelineRoute
import com.opdapk.core.model.ShellArea
import com.opdapk.core.model.StudioRoute
import com.opdapk.core.model.ClipRequest
import com.opdapk.core.model.obj
import com.opdapk.core.model.string
import com.opdapk.core.network.UriUploadSource
import com.opdapk.feature.design.designGraph
import com.opdapk.feature.library.libraryGraph
import com.opdapk.feature.pipeline.pipelineGraph
import com.opdapk.feature.studio.studioGraph
import com.opdapk.licenses.LicensesScreen
import com.opdapk.onboarding.OnboardingScreen
import com.opdapk.onboarding.PairingScreen
import com.opdapk.settings.SettingsScreen
import com.opdapk.shell.OpdShell
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement

/**
 * The single navigation graph. The shell frame stays in place while destinations change, so a
 * rotation or an area switch never throws away the navigation state.
 */
@Composable
fun AppNavHost(launch: LaunchRequest?, onLaunchHandled: () -> Unit) {
    val graph = LocalAppGraph.current
    val nav = rememberNavController()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val connection by graph.gateway.state.collectAsStateWithLifecycle()
    val area = nav.currentArea()

    LaunchedEffect(launch) {
        val request = launch ?: return@LaunchedEffect
        onLaunchHandled()
        when (request) {
            is LaunchRequest.PairWith -> nav.navigate(
                PairingRoute(
                    url = request.link.url,
                    code = request.link.code,
                    fingerprint = request.link.fingerprint,
                    scan = request.link.code.isNullOrBlank(),
                ),
            ) { launchSingleTop = true }

            is LaunchRequest.SharedLink -> {
                val api = graph.gateway.api
                if (api == null) {
                    snackbar.showSnackbar("Pair a gateway before sending links.")
                } else {
                    scope.launch {
                        runCatching {
                            api.odPost("/clip", OpdJson.encodeToJsonElement(ClipRequest(url = request.url, title = request.title)))
                        }.onSuccess { body: JsonElement ->
                            val projectId = (body as? JsonObject)?.obj("project")?.string("id")
                            snackbar.showSnackbar("Clipped into Design")
                            nav.navigate(DesignRoute(projectId)) { launchSingleTop = true }
                        }.onFailure { error ->
                            snackbar.showSnackbar(error.message ?: "That link could not be clipped.")
                        }
                    }
                }
            }

            is LaunchRequest.SharedMedia -> {
                val api = graph.gateway.api
                if (api == null) {
                    snackbar.showSnackbar("Pair a gateway before sharing media.")
                } else {
                    scope.launch {
                        var uploaded = 0
                        var lastError: String? = null
                        request.uris.forEach { uri ->
                            val source = runCatching { UriUploadSource.from(context, uri) }.getOrNull()
                            if (source == null) {
                                lastError = "That file could not be read."
                            } else {
                                graph.jobs.upload(source).fold(
                                    onSuccess = { uploaded++ },
                                    onFailure = { lastError = it.message },
                                )
                            }
                        }
                        snackbar.showSnackbar(
                            when {
                                uploaded > 0 && lastError == null -> "$uploaded added to Library"
                                uploaded > 0 -> "$uploaded added to Library · ${lastError}"
                                else -> lastError ?: "Nothing was uploaded."
                            },
                        )
                        if (uploaded > 0) nav.navigate(LibraryRoute()) { launchSingleTop = true }
                    }
                }
            }
        }
    }

    OpdShell(
        area = area,
        connection = connection.state,
        connectionMessage = connection.error,
        snackbar = snackbar,
        onAreaSelected = { target -> nav.navigateToArea(target) },
        onOpenSettings = { nav.navigate(SettingsAppRoute) { launchSingleTop = true } },
        onRetry = {
            if (connection.pairing == null) {
                nav.navigate(OnboardingRoute) { launchSingleTop = true }
            } else {
                scope.launch { graph.gateway.refresh() }
            }
        },
    ) { padding ->
        NavHost(
            navController = nav,
            startDestination = StartRoute,
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            composable<StartRoute> {
                StartGate(
                    ready = connection.loaded,
                    paired = connection.pairing != null,
                    onUnpaired = {
                        nav.navigate(OnboardingRoute) {
                            popUpTo(StartRoute) { inclusive = true }
                        }
                    },
                    onPaired = {
                        nav.navigate(StudioRoute()) {
                            popUpTo(StartRoute) { inclusive = true }
                        }
                    },
                )
            }

            composable<OnboardingRoute> {
                OnboardingScreen(
                    onScan = { nav.navigate(PairingRoute(scan = true)) { launchSingleTop = true } },
                    onManual = { nav.navigate(PairingRoute()) { launchSingleTop = true } },
                )
            }

            composable<PairingRoute> { entry ->
                val route = entry.toRoute<PairingRoute>()
                PairingScreen(
                    initialUrl = route.url,
                    initialCode = route.code,
                    initialFingerprint = route.fingerprint,
                    startWithScanner = route.scan,
                    onPaired = {
                        nav.navigate(StudioRoute()) {
                            popUpTo(nav.graph.findStartDestination().id) { inclusive = true }
                            launchSingleTop = true
                        }
                    },
                    onBack = { nav.popBackStack() },
                )
            }

            studioGraph(nav)
            designGraph(nav)
            pipelineGraph(nav)
            libraryGraph(nav)

            composable<SettingsAppRoute> {
                SettingsScreen(
                    onBack = { nav.popBackStack() },
                    onOpenLicences = { nav.navigate(LicensesRoute) { launchSingleTop = true } },
                    onPairAgain = { nav.navigate(PairingRoute()) { launchSingleTop = true } },
                )
            }

            composable<LicensesRoute> {
                LicensesScreen(onBack = { nav.popBackStack() })
            }
        }
    }
}

/** A quiet gate while the stored pairing is read; it never flashes a wrong screen. */
@Composable
private fun StartGate(
    ready: Boolean,
    paired: Boolean,
    onUnpaired: () -> Unit,
    onPaired: () -> Unit,
) {
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (!ready) {
                Text("OPD Studio", style = MaterialTheme.typography.titleMedium)
            }
        }
    }
    LaunchedEffect(ready, paired) {
        if (!ready) return@LaunchedEffect
        if (paired) onPaired() else onUnpaired()
    }
}

@Composable
private fun NavHostController.currentArea(): ShellArea? {
    val entry by currentBackStackEntryAsState()
    val destination = entry?.destination ?: return null
    return when {
        destination.hasRoute<StudioRoute>() -> ShellArea.STUDIO
        destination.hasRoute<DesignRoute>() -> ShellArea.DESIGN
        destination.hasRoute<PipelineRoute>() -> ShellArea.PIPELINE
        destination.hasRoute<LibraryRoute>() -> ShellArea.LIBRARY
        else -> null
    }
}

private fun NavHostController.navigateToArea(area: ShellArea) {
    val options = androidx.navigation.NavOptions.Builder()
        .setPopUpTo(graph.findStartDestination().id, inclusive = false, saveState = true)
        .setLaunchSingleTop(true)
        .setRestoreState(true)
        .build()
    when (area) {
        ShellArea.STUDIO -> navigate(StudioRoute(), options)
        ShellArea.DESIGN -> navigate(DesignRoute(), options)
        ShellArea.PIPELINE -> navigate(PipelineRoute(), options)
        ShellArea.LIBRARY -> navigate(LibraryRoute(), options)
    }
}
