package com.opdapk.nav

import androidx.compose.foundation.layout.Box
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessResumed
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
import com.opdapk.core.model.PipelineRoute
import com.opdapk.core.model.ShellArea
import com.opdapk.core.model.StudioRoute
import com.opdapk.core.network.UriUploadSource
import com.opdapk.feature.design.ClipRoute
import com.opdapk.feature.design.designGraph
import com.opdapk.feature.library.libraryGraph
import com.opdapk.feature.pipeline.pipelineGraph
import com.opdapk.feature.studio.studioGraph
import com.opdapk.licenses.LicensesScreen
import com.opdapk.onboarding.OnboardingScreen
import com.opdapk.onboarding.PairingScreen
import com.opdapk.settings.DevicesScreen
import com.opdapk.settings.SettingsScreen
import com.opdapk.shell.OpdShell
import com.opdapk.shell.showMessage
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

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
    // The jobs flow feeds the shell's badge and the Activity sheet; both collect it themselves so
    // an open sheet observes a job inserted while it is showing.
    val jobsFlow = remember(graph) { graph.jobs.state.map { it.jobs } }
    val area = nav.currentArea()
    // An outside request (deep link, share) decides the first screen; the start gate must not
    // replace what it opened while the stored pairing is still being read. The gate reads this
    // lazily, because its own effect can be launched in the same frame as the request's.
    val openedFromOutside = remember { mutableStateOf(false) }

    LaunchedEffect(launch) {
        val request = launch ?: return@LaunchedEffect
        onLaunchHandled()
        openedFromOutside.value = true
        when (request) {
            // A second link replaces the open form: launchSingleTop alone would keep the entry (and
            // its view model) alive with the previous code and fingerprint, so the new link could
            // never pair even though the screen still looked current.
            is LaunchRequest.PairWith -> nav.navigate(
                PairingRoute(
                    url = request.link.url,
                    code = request.link.code,
                    fingerprint = request.link.fingerprint,
                    scan = request.link.code.isNullOrBlank(),
                    fromLink = true,
                ),
            ) {
                popUpTo<PairingRoute> { inclusive = true }
                launchSingleTop = true
            }

            // A shared link opens Design's clip screen prefilled; nothing is sent until the user clips it.
            // The work runs in the screen's scope rather than in this effect: consuming the request
            // changes the effect's key, and its cancellation would otherwise drop the navigation (a
            // cold start still reading the pairing) or abandon an upload that had just started.
            is LaunchRequest.SharedLink -> scope.launch {
                val api = graph.gateway.awaitApi()
                if (api == null) {
                    snackbar.showMessage("Pair a gateway before sending links.")
                    nav.toOnboarding()
                } else {
                    nav.toDesign()
                    nav.navigate(ClipRoute(url = request.url, title = request.title)) { launchSingleTop = true }
                }
            }

            is LaunchRequest.SharedMedia -> scope.launch {
                val api = graph.gateway.awaitApi()
                if (api == null) {
                    snackbar.showMessage("Pair a gateway before sharing media.")
                    nav.toOnboarding()
                } else {
                    nav.toLibrary()
                    shareMedia(request, nav, snackbar, graph, context, api)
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
        onRetry = { scope.launch { graph.gateway.refresh() } },
        onPairAgain = { nav.toOnboarding() },
        jobs = jobsFlow,
        onCancelJob = { id ->
            scope.launch {
                runCatching { graph.jobs.cancelJob(id) }
                    .onFailure { error -> snackbar.showMessage(error.message ?: "That job could not be cancelled.") }
            }
        },
    ) { padding ->
        NavHost(
            navController = nav,
            startDestination = StartRoute::class,
            modifier = Modifier.fillMaxSize().padding(padding),
            enterTransition = {
                if (AppTransitions.isAreaSwitch(initialState, targetState)) {
                    AppTransitions.areaEnter()
                } else {
                    AppTransitions.overlayEnter()
                }
            },
            exitTransition = {
                if (AppTransitions.isAreaSwitch(initialState, targetState)) {
                    AppTransitions.areaExit()
                } else {
                    AppTransitions.overlayExit()
                }
            },
            popEnterTransition = { AppTransitions.overlayPopEnter() },
            popExitTransition = { AppTransitions.overlayPopExit() },
        ) {
            composable<StartRoute> {
                StartGate(
                    ready = connection.loaded,
                    paired = connection.pairing != null,
                    hold = { openedFromOutside.value },
                    onUnpaired = { nav.toOnboarding() },
                    onPaired = { nav.toStudio() },
                )
            }

            composable<OnboardingRoute> {
                OnboardingScreen(
                    onScan = { nav.navigate(PairingRoute(scan = true)) { launchSingleTop = true } },
                    onManual = { nav.navigate(PairingRoute()) { launchSingleTop = true } },
                )
            }

            composable<PairingRoute>(
                enterTransition = { AppTransitions.overlayEnter() },
                exitTransition = { AppTransitions.overlayExit() },
                popEnterTransition = { AppTransitions.overlayPopEnter() },
                popExitTransition = { AppTransitions.overlayPopExit() },
            ) { entry ->
                val route = entry.toRoute<PairingRoute>()
                PairingScreen(
                    initialUrl = route.url,
                    initialCode = route.code,
                    initialFingerprint = route.fingerprint,
                    startWithScanner = route.scan,
                    arrivedFromLink = route.fromLink,
                    onPaired = { nav.toStudio() },
                    onBack = dropUnlessResumed { nav.popBackStack() },
                )
            }

            studioGraph(nav)
            designGraph(nav)
            pipelineGraph(nav)
            libraryGraph(nav)

            composable<SettingsAppRoute>(
                enterTransition = { AppTransitions.overlayEnter() },
                exitTransition = { AppTransitions.overlayExit() },
                popEnterTransition = { AppTransitions.overlayPopEnter() },
                popExitTransition = { AppTransitions.overlayPopExit() },
            ) {
                SettingsScreen(
                    onBack = dropUnlessResumed { nav.popBackStack() },
                    onOpenLicences = { nav.navigate(LicensesRoute) { launchSingleTop = true } },
                    onPairAgain = { nav.toOnboarding() },
                    onPairDifferent = {
                        nav.navigate(PairingRoute()) { launchSingleTop = true }
                    },
                    onOpenDevices = { nav.navigate(DevicesRoute) { launchSingleTop = true } },
                    onMessage = { message -> snackbar.showMessage(message) },
                )
            }

            composable<DevicesRoute>(
                enterTransition = { AppTransitions.overlayEnter() },
                exitTransition = { AppTransitions.overlayExit() },
                popEnterTransition = { AppTransitions.overlayPopEnter() },
                popExitTransition = { AppTransitions.overlayPopExit() },
            ) {
                DevicesScreen(
                    onBack = dropUnlessResumed { nav.popBackStack() },
                    onDeviceRevoked = { currentDevice ->
                        if (currentDevice) nav.toOnboarding() else Unit
                    },
                    onMessage = { message -> snackbar.showMessage(message) },
                )
            }

            composable<LicensesRoute>(
                enterTransition = { AppTransitions.overlayEnter() },
                exitTransition = { AppTransitions.overlayExit() },
                popEnterTransition = { AppTransitions.overlayPopEnter() },
                popExitTransition = { AppTransitions.overlayPopExit() },
            ) {
                LicensesScreen(onBack = dropUnlessResumed { nav.popBackStack() })
            }
        }
    }
}


/** Shared media is uploaded into the library; every item is reported, including the ones that fail. */
private suspend fun shareMedia(
    request: LaunchRequest.SharedMedia,
    nav: NavHostController,
    snackbar: SnackbarHostState,
    graph: com.opdapk.core.data.AppGraph,
    context: android.content.Context,
    api: com.opdapk.core.network.GatewayApi,
) {
    var uploaded = 0
    var failed = 0
    var lastError: String? = null
    request.uris.forEach { uri ->
        val source = runCatching { UriUploadSource.from(context, uri) }.getOrNull()
        if (source == null) {
            failed++
            lastError = "That file could not be read."
        } else {
            graph.jobs.upload(source).fold(
                onSuccess = { uploaded++ },
                onFailure = { error ->
                    failed++
                    lastError = error.message
                },
            )
        }
    }
    val message = when {
        uploaded == 0 && failed == 0 -> "Nothing was shared."
        uploaded == 0 -> lastError ?: "Nothing was uploaded."
        failed == 0 -> if (uploaded == 1) "1 file added to Library" else "$uploaded files added to Library"
        // A mixed share keeps the reason: "1 added · 1 failed" alone never says why one failed.
        else -> buildString {
            append(uploaded).append(" added to Library · ").append(failed).append(" failed")
            lastError?.let { append(": ").append(it) }
        }
    }
    snackbar.showMessage(message)
}

/**
 * The API once the stored pairing has been read, or null when this phone is not paired. A share
 * that arrives on a cold start runs before the pairing is loaded, so reading `api` directly would
 * report "not paired" on a paired phone and leave the start gate holding forever.
 */
private suspend fun com.opdapk.core.data.connection.GatewayRepository.awaitApi(): com.opdapk.core.network.GatewayApi? {
    state.first { it.loaded }
    return api
}

/** A quiet gate while the stored pairing is read; it never flashes a wrong screen. */
@Composable
private fun StartGate(
    ready: Boolean,
    paired: Boolean,
    hold: () -> Boolean,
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
        if (!ready || hold()) return@LaunchedEffect
        if (paired) onPaired() else onUnpaired()
    }
}

/** Onboarding replaces everything: there is no paired content to go back to. */
private fun NavHostController.toOnboarding() {
    navigate(OnboardingRoute) {
        popUpTo(graph.findStartDestination().id) { inclusive = true }
        launchSingleTop = true
    }
}

private fun NavHostController.toDesign() {
    navigate(DesignRoute()) {
        popUpTo(graph.findStartDestination().id) { inclusive = true }
        launchSingleTop = true
    }
}

private fun NavHostController.toLibrary() {
    navigate(LibraryRoute()) {
        popUpTo(graph.findStartDestination().id) { inclusive = true }
        launchSingleTop = true
    }
}

private fun NavHostController.toStudio() {
    navigate(StudioRoute()) {
        popUpTo(graph.findStartDestination().id) { inclusive = true }
        launchSingleTop = true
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
