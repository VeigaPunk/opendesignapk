package com.opdapk.nav

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.opdapk.accounts.AccountsViewModel
import com.opdapk.accounts.RemoveOutcome
import com.opdapk.core.connect.Service
import com.opdapk.core.data.LocalAppGraph
import com.opdapk.core.designsystem.components.LocalAccountNames
import com.opdapk.core.designsystem.components.LocalStandaloneMode
import com.opdapk.core.designsystem.components.StandaloneMode
import com.opdapk.core.model.OPEN_DESIGN_CLOUD_URL
import com.opdapk.core.model.OPEN_DESIGN_CONSOLE_URL
import com.opdapk.core.model.ShellArea
import com.opdapk.core.model.StudioRoute
import com.opdapk.core.network.UriUploadSource
import com.opdapk.feature.design.ClipRoute
import com.opdapk.feature.design.IntegrationsRoute
import com.opdapk.feature.design.MarketplaceRoute
import com.opdapk.feature.design.MemoryRoute
import com.opdapk.feature.design.OpenDesignRoute
import com.opdapk.feature.design.designGraph
import com.opdapk.feature.library.libraryGraph
import com.opdapk.feature.pipeline.pipelineGraph
import com.opdapk.feature.studio.studioGraph
import com.opdapk.licenses.LicensesScreen
import com.opdapk.onboarding.CloudKeyScreen
import com.opdapk.onboarding.OnboardingScreen
import com.opdapk.onboarding.PairingScreen
import com.opdapk.settings.DevicesScreen
import com.opdapk.settings.ConnectionScreen
import com.opdapk.settings.ConnectionsScreen
import com.opdapk.settings.VoiceScreen
import com.opdapk.settings.SettingsScreen
import com.opdapk.shell.OpdShell
import com.opdapk.shell.openWebLink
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
    // The share uploads outlive this activity instance, so they may only hold the application.
    val appContext = LocalContext.current.applicationContext
    val connection by graph.gateway.state.collectAsStateWithLifecycle()
    // The jobs flow feeds the shell's badge and the Activity sheet; both collect it themselves so
    // an open sheet observes a job inserted while it is showing.
    val jobsFlow = remember(graph) { graph.jobs.state.map { it.jobs } }
    val area = nav.currentArea()
    // An outside request (deep link, share) decides the first screen; the start gate must not
    // replace what it opened while the stored pairing is still being read. The gate reads this
    // lazily, because its own effect can be launched in the same frame as the request's.
    val openedFromOutside = remember { mutableStateOf(false) }
    val sharing: SharedMediaViewModel = viewModel(
        initializer = {
            SharedMediaViewModel(
                open = { uri -> UriUploadSource.from(appContext, uri) },
                upload = { source -> graph.jobs.upload(source) },
            )
        },
    )

    LaunchedEffect(sharing) {
        sharing.messages.collect { message -> snackbar.showMessage(message) }
    }

    // An account that could not be opened any more was removed; that must not go unsaid.
    LaunchedEffect(graph) {
        graph.gateway.notices.collect { message -> snackbar.showMessage(message, duration = SnackbarDuration.Long) }
    }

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
                } else if (graph.gateway.state.value.isCloud) {
                    // The Design area says why and offers the ways forward; there is nothing to clip into.
                    nav.navigateToArea(ShellArea.DESIGN)
                    snackbar.showMessage("Sending a link to Design needs a gateway.")
                } else {
                    nav.navigateToArea(ShellArea.DESIGN)
                    nav.navigate(ClipRoute(url = request.url, title = request.title)) { launchSingleTop = true }
                }
            }

            is LaunchRequest.SharedMedia -> scope.launch {
                val api = graph.gateway.awaitApi()
                if (api == null) {
                    snackbar.showMessage("Connect the app before sharing media.")
                    nav.toOnboarding()
                } else {
                    nav.navigateToArea(ShellArea.LIBRARY)
                    sharing.share(request.uris)
                }
            }
        }
    }

    // Each area is a root of its own. Back returns to Studio first, and leaves the app from there.
    BackHandler(enabled = area != null && area != ShellArea.STUDIO && nav.previousBackStackEntry == null) {
        nav.navigateToArea(ShellArea.STUDIO)
    }

    val openWeb: (String) -> Unit = { url ->
        if (!openWebLink(appContext, url)) {
            scope.launch { snackbar.showMessage("No browser on this phone can open Open Design.") }
        }
    }
    val pairGateway: () -> Unit = { nav.navigate(PairingRoute()) { launchSingleTop = true } }
    val addKey: () -> Unit = { nav.navigate(CloudKeyRoute()) { launchSingleTop = true } }
    // A refused key makes way for the new one instead of staying behind as a dead entry.
    val newKey: () -> Unit = { nav.navigate(CloudKeyRoute(replacing = connection.connectionId)) { launchSingleTop = true } }
    val accounts: AccountsViewModel = viewModel(initializer = { AccountsViewModel(graph.gateway) })
    val accountRows by accounts.accounts.collectAsStateWithLifecycle()
    val saved by graph.gateway.saved.collectAsStateWithLifecycle()
    val useAccount: (String) -> Unit = { id ->
        scope.launch {
            accounts.switchTo(id)?.let { name ->
                nav.accountChanged()
                snackbar.showMessage("Now using “$name”.")
            }
        }
    }
    // The account in use is gone from this phone: on to the next one, or back to the first screen.
    val leftAccount: () -> Unit = {
        val next = graph.gateway.saved.value.active
        if (next == null) {
            nav.toOnboarding()
        } else {
            nav.accountChanged()
            scope.launch { snackbar.showMessage("Now using “${next.name}”.") }
        }
    }
    val standalone = if (connection.isCloud) {
        remember(nav) { StandaloneMode(pairGateway, openWeb = { openWeb(OPEN_DESIGN_CLOUD_URL) }) }
    } else {
        null
    }

    CompositionLocalProvider(
        LocalStandaloneMode provides standalone,
        LocalAccountNames provides { mark -> saved.items.firstOrNull { it.keyFingerprint == mark }?.name },
    ) {
        OpdShell(
            area = area,
            connection = connection.state,
            connectionMessage = connection.error,
            snackbar = snackbar,
            onAreaSelected = { target -> nav.navigateToArea(target) },
            onOpenSettings = { nav.navigate(SettingsAppRoute) { launchSingleTop = true } },
            onRetry = { scope.launch { graph.gateway.refresh() } },
            // With an account saved, pairing opens over it, so Back returns to what still works.
            onPairAgain = { if (connection.pairing == null) nav.toOnboarding() else pairGateway() },
            onNewKey = newKey,
            accounts = accountRows,
            onUseAccount = useAccount,
            onAddKey = addKey,
            onAddGateway = pairGateway,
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
                // Back from one area to another is the same peer switch as tapping it, so it fades too.
                popEnterTransition = {
                    if (AppTransitions.isAreaSwitch(initialState, targetState)) {
                        AppTransitions.areaEnter()
                    } else {
                        AppTransitions.overlayPopEnter()
                    }
                },
                popExitTransition = {
                    if (AppTransitions.isAreaSwitch(initialState, targetState)) {
                        AppTransitions.areaExit()
                    } else {
                        AppTransitions.overlayPopExit()
                    }
                },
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
                        onUseKey = addKey,
                        onOpenCloud = { openWeb(OPEN_DESIGN_CLOUD_URL) },
                    )
                }

                composable<CloudKeyRoute> { entry ->
                    CloudKeyScreen(
                        replacing = entry.toRoute<CloudKeyRoute>().replacing,
                        onOpenConsole = { openWeb(OPEN_DESIGN_CONSOLE_URL) },
                        onConnected = { message ->
                            nav.toStudio()
                            if (message != null) scope.launch { snackbar.showMessage(message) }
                        },
                        onBack = dropUnlessResumed { nav.popBackStack() },
                    )
                }

                composable<PairingRoute> { entry ->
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

                composable<SettingsAppRoute> {
                    SettingsScreen(
                        onBack = dropUnlessResumed { nav.popBackStack() },
                        onOpenLicences = { nav.navigate(LicensesRoute) { launchSingleTop = true } },
                        accounts = accountRows,
                        onUseAccount = useAccount,
                        onRenameAccount = accounts::rename,
                        onRemoveAccount = { id ->
                            // Outlives the Settings screen, which may give way to another one here.
                            scope.launch {
                                when (val outcome = accounts.remove(id)) {
                                    RemoveOutcome.Removed -> snackbar.showMessage("Removed from this phone.")
                                    is RemoveOutcome.Failed -> snackbar.showMessage(outcome.message)
                                    is RemoveOutcome.SwitchedTo, RemoveOutcome.NoneLeft -> leftAccount()
                                }
                            }
                        },
                        onPairGateway = pairGateway,
                        onAddKey = addKey,
                        onNewKey = newKey,
                        onOpenDevices = { nav.navigate(DevicesRoute) { launchSingleTop = true } },
                        onOpenDesignService = { nav.navigate(OpenDesignRoute) { launchSingleTop = true } },
                        onOpenIntegrations = { nav.navigate(IntegrationsRoute) { launchSingleTop = true } },
                        onOpenMemory = { nav.navigate(MemoryRoute) { launchSingleTop = true } },
                        onOpenConnections = { nav.navigate(ConnectionsRoute) { launchSingleTop = true } },
                        onOpenVoice = { nav.navigate(VoiceRoute) { launchSingleTop = true } },
                        onOpenMarketplace = { nav.navigate(MarketplaceRoute) { launchSingleTop = true } },
                    )
                }

                composable<DevicesRoute> {
                    DevicesScreen(
                        onBack = dropUnlessResumed { nav.popBackStack() },
                        onDeviceRevoked = { currentDevice ->
                            if (currentDevice) leftAccount()
                        },
                        onMessage = { message -> snackbar.showMessage(message) },
                    )
                }

                composable<ConnectionsRoute> {
                    ConnectionsScreen(
                        onBack = dropUnlessResumed { nav.popBackStack() },
                        onOpen = { service -> nav.navigate(ConnectionRoute(service.id)) { launchSingleTop = true } },
                    )
                }

                composable<ConnectionRoute> { entry ->
                    val back = dropUnlessResumed { nav.popBackStack() }
                    val service = Service.of(entry.toRoute<ConnectionRoute>().service)
                    if (service != null) ConnectionScreen(service, back) else LaunchedEffect(Unit) { back() }
                }

                composable<VoiceRoute> {
                    VoiceScreen(onBack = dropUnlessResumed { nav.popBackStack() })
                }

                composable<LicensesRoute> {
                    LicensesScreen(onBack = dropUnlessResumed { nav.popBackStack() })
                }
            }
        }
    }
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
private fun NavHostController.toOnboarding() = startOver(OnboardingRoute)

private fun NavHostController.toStudio() = startOver(StudioRoute())

@Composable
private fun NavHostController.currentArea(): ShellArea? {
    val entry by currentBackStackEntryAsState()
    return entry?.destination?.area()
}
