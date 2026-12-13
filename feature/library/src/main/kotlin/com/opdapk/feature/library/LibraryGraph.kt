package com.opdapk.feature.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import com.opdapk.core.data.LocalAppGraph
import com.opdapk.core.model.Asset
import com.opdapk.core.model.LibraryRoute
import com.opdapk.core.model.PipelineRoute
import com.opdapk.core.model.StudioRoute
import kotlinx.coroutines.flow.filterNotNull

/** Everything the gateway holds, and where any of it can go next. */
fun NavGraphBuilder.libraryGraph(nav: NavHostController) {
    composable<LibraryRoute> { entry ->
        LibraryScreen(assetId = entry.toRoute<LibraryRoute>().assetId, nav = nav)
    }
}

/**
 * The Library: the asset list and the job list under one tab row, with the asset and job viewers
 * drawn over them while one is open.
 *
 * The open viewer is state, not a destination: it is kept in the view model's saved state, so it
 * survives rotation and process death, and the system Back button closes it without leaving the
 * Library.
 */
@Composable
internal fun LibraryScreen(assetId: String?, nav: NavHostController) {
    val graph = LocalAppGraph.current
    val vm: LibraryViewModel = viewModel(factory = LibraryViewModel.factory(graph))

    val tab by vm.tab.collectAsStateWithLifecycle()
    val openAssetId by vm.openAssetId.collectAsStateWithLifecycle()
    val openJobId by vm.openJobId.collectAsStateWithLifecycle()

    val snackbar = remember { SnackbarHostState() }
    val assetDetail by vm.assetDetail.collectAsStateWithLifecycle()
    // The sheet's target is an id, so an open sheet survives rotation with the rest of the state.
    var actionsAssetId by rememberSaveable { mutableStateOf<String?>(null) }
    val actionsAsset = actionsAssetId?.let { id -> assetDetail.asset?.takeIf { it.id == id } }
    var showUploads by rememberSaveable { mutableStateOf(false) }
    // The route's asset id is an arrival, not a state: it is consumed once, so closing the viewer
    // stays closed after a rotation or a process death.
    var arrivedWith by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(assetId) {
        if (!assetId.isNullOrBlank() && arrivedWith != assetId) {
            arrivedWith = assetId
            vm.openAsset(assetId)
        }
    }

    // Collected, not keyed on the notice: clearing it would restart a keyed effect and cancel the
    // snackbar before it shows.
    LaunchedEffect(vm) {
        vm.notice.filterNotNull().collect { current ->
            // Cleared first, so a notice is never shown again when the Library is reopened later.
            vm.dismissNotice()
            snackbar.showSnackbar(current.text)
        }
    }

    val closeViewer = dropUnlessResumed {
        when {
            openAssetId != null -> vm.closeAsset()
            openJobId != null -> vm.closeJob()
        }
    }
    BackHandler(enabled = openAssetId != null || openJobId != null) { closeViewer() }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            PrimaryTabRow(selectedTabIndex = tab.ordinal) {
                LibraryTab.entries.forEach { candidate ->
                    Tab(
                        selected = candidate == tab,
                        onClick = { vm.selectTab(candidate) },
                        text = { Text(candidate.label) },
                    )
                }
            }
            Box(modifier = Modifier.fillMaxSize()) {
                when (tab) {
                    LibraryTab.ASSETS -> LibraryAssetsScreen(
                        vm = vm,
                        onOpenAsset = { id ->
                            vm.closeJob()
                            vm.openAsset(id)
                        },
                        uploadFab = { UploadFab(vm = vm, onShowStatus = { showUploads = true }) },
                    )

                    LibraryTab.JOBS -> LibraryJobsScreen(
                        vm = vm,
                        onOpenJob = { id ->
                            vm.closeAsset()
                            vm.openJob(id)
                        },
                    )
                }
            }
        }

        val currentAssetId = openAssetId
        if (currentAssetId != null) {
            Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                AssetDetailScreen(
                    vm = vm,
                    assetId = currentAssetId,
                    onBack = { vm.closeAsset() },
                    onOpenActions = { asset -> actionsAssetId = asset.id },
                )
            }
        }

        val currentJobId = openJobId
        if (currentJobId != null) {
            Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                JobDetailScreen(
                    vm = vm,
                    jobId = currentJobId,
                    onBack = { vm.closeJob() },
                    onOpenAsset = { id ->
                        vm.closeJob()
                        vm.openAsset(id)
                    },
                )
            }
        }

        SnackbarHost(
            hostState = snackbar,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }

    if (showUploads) {
        UploadStatusSheet(vm = vm, onDismiss = { showUploads = false })
    }

    val target = actionsAsset
    if (target != null) {
        AssetActionsSheet(
            vm = vm,
            asset = target,
            onDismiss = { actionsAssetId = null },
            onUseAsReference = { id ->
                actionsAssetId = null
                nav.navigate(StudioRoute(refAssetId = id)) { launchSingleTop = true }
            },
            onSendToPipeline = { id ->
                actionsAssetId = null
                nav.navigate(PipelineRoute(assetId = id)) { launchSingleTop = true }
            },
        )
    }
}
