package com.opdapk.feature.studio

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import com.opdapk.core.data.LocalAppGraph
import com.opdapk.core.designsystem.components.ConfirmCostSheet
import com.opdapk.core.designsystem.components.ErrorState
import com.opdapk.core.designsystem.components.LocalStandaloneMode
import com.opdapk.core.designsystem.components.NeedsGatewayState
import com.opdapk.core.designsystem.components.OpdTab
import com.opdapk.core.designsystem.components.SkeletonCardList
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.LibraryRoute
import com.opdapk.core.model.PipelineRoute
import com.opdapk.core.model.StudioRoute
import com.opdapk.feature.studio.state.GraphStudioEnvironment
import com.opdapk.feature.studio.state.StudioTab
import com.opdapk.feature.studio.state.StudioUiState
import com.opdapk.feature.studio.state.StudioViewModel
import com.opdapk.feature.studio.ui.AssetPickerSheet
import com.opdapk.feature.studio.ui.CoverTab
import com.opdapk.feature.studio.ui.GenerateTab
import com.opdapk.feature.studio.ui.HistoryTab
import com.opdapk.feature.studio.ui.JobsTab

/** Studio entry point: generation, live jobs, cover composition and this module's history. */
fun NavGraphBuilder.studioGraph(nav: NavHostController) {
    composable<StudioRoute> { entry ->
        val route = entry.toRoute<StudioRoute>()
        StudioScreen(
            refAssetId = route.refAssetId,
            onSendToPipeline = { assetId ->
                nav.navigate(PipelineRoute(assetId = assetId)) { launchSingleTop = true }
            },
            onOpenInLibrary = { assetId ->
                nav.navigate(LibraryRoute(assetId = assetId)) { launchSingleTop = true }
            },
        )
    }
}

@Composable
internal fun StudioScreen(
    refAssetId: String?,
    onSendToPipeline: (String) -> Unit,
    onOpenInLibrary: (String) -> Unit,
) {
    val graph = LocalAppGraph.current
    val viewModel: StudioViewModel = viewModel {
        StudioViewModel(GraphStudioEnvironment(graph), createSavedStateHandle())
    }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val api = graph.gateway.api
    val standalone = LocalStandaloneMode.current

    // A Library pick arrives as a route argument; the form takes it once and then ignores it.
    LaunchedEffect(refAssetId) {
        if (!refAssetId.isNullOrBlank()) viewModel.useAsReference(refAssetId)
    }

    // Back closes an open result before it leaves Studio, and a second tap during the exit
    // animation must not pop the whole area.
    BackHandler(enabled = state.selectedJobId != null) {
        viewModel.openJob(null)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        StudioTabs(selected = state.tab, onSelect = viewModel::selectTab)
        when (state.tab) {
            StudioTab.GENERATE -> CatalogueGate(state, ready = state.models.isNotEmpty(), onRetry = viewModel::refresh) {
                GenerateTab(state = state, viewModel = viewModel, api = api)
            }

            StudioTab.JOBS -> JobsTab(
                state = state,
                viewModel = viewModel,
                api = api,
                onSendToPipeline = onSendToPipeline,
                onOpenInLibrary = onOpenInLibrary,
            )

            StudioTab.COVER -> if (standalone != null) {
                NeedsGatewayState(
                    title = "Covers need a gateway",
                    message = "A cover is drawn on a computer. Pair its gateway to compose one here, " +
                        "or generate a finished picture under Generate.",
                    mode = standalone,
                )
            } else CatalogueGate(
                // Covers are composed on the host itself, so they work without the model catalogue.
                state = state,
                ready = state.templates.isNotEmpty() && state.platforms.isNotEmpty(),
                onRetry = viewModel::refresh,
            ) {
                CoverTab(state = state, viewModel = viewModel, api = api)
            }

            StudioTab.HISTORY -> HistoryTab(state = state, viewModel = viewModel)
        }
    }

    if (state.referencePickerOpen) {
        AssetPickerSheet(
            title = "Reference images",
            assets = state.imageAssets,
            selectedIds = state.form.referenceIds.toSet(),
            multiSelect = true,
            thumbnailUrl = { id -> api?.thumbnailUrl(id) },
            headers = api?.authHeaders().orEmpty(),
            onToggle = viewModel::toggleReference,
            onClear = viewModel::clearReferences,
            onDismiss = { viewModel.setReferencePicker(false) },
        )
    }

    if (state.backgroundPickerOpen) {
        AssetPickerSheet(
            title = "Cover background",
            assets = state.imageAssets,
            selectedIds = setOfNotNull(state.cover.backgroundAssetId),
            multiSelect = false,
            thumbnailUrl = { id -> api?.thumbnailUrl(id) },
            headers = api?.authHeaders().orEmpty(),
            onToggle = viewModel::setCoverBackground,
            onClear = { viewModel.setCoverBackground(null) },
            onDismiss = { viewModel.setBackgroundPicker(false) },
        )
    }

    state.confirm?.let { confirmation ->
        ConfirmCostSheet(
            confirmation = confirmation,
            budget = state.budget,
            enabled = !state.submitting,
            onConfirm = viewModel::confirmSubmit,
            onDismiss = viewModel::dismissConfirm,
        )
    }
}

/**
 * Holds one tab back while the lists it is built from are loading or could not be read. Jobs and
 * History never wait: they show what this phone already has.
 */
@Composable
private fun CatalogueGate(
    state: StudioUiState,
    ready: Boolean,
    onRetry: () -> Unit,
    content: @Composable () -> Unit,
) {
    val error = state.catalogueError
    when {
        ready -> content()
        state.loading -> SkeletonCardList(count = 4, modifier = Modifier.padding(OpdSpacing.lg))
        error != null -> Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
            ErrorState(
                title = error.title,
                message = error.body,
                onRetry = onRetry,
                needsSetup = error.needsSetup,
            )
        }

        else -> content()
    }
}

@Composable
private fun StudioTabs(selected: StudioTab, onSelect: (StudioTab) -> Unit) {
    val tabs = remember { StudioTab.entries }
    PrimaryScrollableTabRow(
        selectedTabIndex = tabs.indexOf(selected),
        edgePadding = OpdSpacing.lg,
        containerColor = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        tabs.forEach { tab ->
            OpdTab(
                selected = tab == selected,
                onClick = { onSelect(tab) },
                label = tab.label,
                modifier = if (tab == selected) Modifier.semantics { heading() } else Modifier,
            )
        }
    }
}
