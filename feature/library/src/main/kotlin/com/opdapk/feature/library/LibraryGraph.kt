package com.opdapk.feature.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.runtime.getValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import com.opdapk.core.data.LocalAppGraph
import com.opdapk.core.designsystem.components.AssetThumbnail
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.components.ErrorState
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.Asset
import com.opdapk.core.model.LibraryRoute

/** Everything the gateway holds, and where any of it can go next. */
fun NavGraphBuilder.libraryGraph(nav: NavHostController) {
    composable<LibraryRoute> { entry ->
        LibraryScreen(assetId = entry.toRoute<LibraryRoute>().assetId)
    }
}

@Composable
internal fun LibraryScreen(assetId: String?) {
    val graph = LocalAppGraph.current
    val state by graph.jobs.state.collectAsStateWithLifecycle()
    val api = graph.gateway.api

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm),
    ) {
        when {
            !state.loaded -> com.opdapk.core.designsystem.components.SkeletonCardList(count = 4)
            state.error != null && state.assets.isEmpty() -> ErrorState(
                title = "The library did not load",
                message = state.error,
                onRetry = { },
            )
            state.assets.isEmpty() -> EmptyState(
                title = if (api == null) "Not paired yet" else "Nothing here yet",
                message = if (api == null) {
                    "Pair this phone with a gateway to see generated and uploaded media."
                } else {
                    "Generated images, renders and uploads appear here as the gateway stores them."
                },
            )
            else -> LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 148.dp),
                horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
            ) {
                items(state.assets, key = { it.id }) { asset ->
                    AssetCard(
                        asset = asset,
                        thumbnailUrl = api?.thumbnailUrl(asset.id),
                        headers = api?.authHeaders().orEmpty(),
                        isSelected = asset.id == assetId,
                    )
                }
            }
        }
    }
}

@Composable
private fun AssetCard(
    asset: Asset,
    thumbnailUrl: String?,
    headers: Map<String, String>,
    isSelected: Boolean,
) {
    Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs), modifier = Modifier.fillMaxWidth()) {
        AssetThumbnail(
            model = thumbnailUrl,
            kind = asset.kind,
            headers = headers,
            contentDescription = asset.name,
            durationLabel = asset.durationLabel,
        )
        Text(
            text = asset.name.ifBlank { asset.kind.name.lowercase() },
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
            Text(asset.sizeLabel, style = MaterialTheme.typography.labelSmall)
            if (asset.requiresDisclosure) {
                Text("AI", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
            }
        }
    }
}
