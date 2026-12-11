package com.opdapk.feature.pipeline

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import com.opdapk.core.data.LocalAppGraph
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.components.ErrorState
import com.opdapk.core.designsystem.components.SkeletonCardList
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.PipelineRoute
import com.opdapk.core.model.Platform

/** Platform picker and the publish steps; the disclosure gate lives here. */
fun NavGraphBuilder.pipelineGraph(nav: NavHostController) {
    composable<PipelineRoute> { entry ->
        PipelineScreen(assetId = entry.toRoute<PipelineRoute>().assetId)
    }
}

@Composable
internal fun PipelineScreen(assetId: String?) {
    val graph = LocalAppGraph.current
    var platforms by remember { mutableStateOf<List<Platform>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var reload by remember { mutableStateOf(0) }

    LaunchedEffect(reload) {
        loading = true
        val api = graph.gateway.api
        if (api == null) {
            loading = false
            return@LaunchedEffect
        }
        runCatching { api.platforms() }
            .onSuccess { platforms = it }
            .onFailure { error = it.message }
        loading = false
    }

    Column(modifier = Modifier.fillMaxSize().padding(horizontal = OpdSpacing.lg)) {
        Text(
            text = "Pipeline",
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.padding(vertical = OpdSpacing.md),
        )
        if (assetId != null) {
            Text(
                text = "Publishing a selected asset.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        when {
            loading -> SkeletonCardList(count = 3)
            error != null -> ErrorState(
                title = "Platforms did not load",
                message = error,
                onRetry = { error = null; reload++ },
            )
            platforms.isNullOrEmpty() -> EmptyState(
                title = "No platforms configured",
                message = "The gateway reports the platforms it can publish to; none are reachable right now.",
            )
            else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
                items(platforms.orEmpty(), key = { it.id }) { platform -> PlatformCard(platform) }
            }
        }
    }
}

@Composable
private fun PlatformCard(platform: Platform) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(OpdSpacing.lg), verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
            Text(platform.name, style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(OpdSpacing.md)) {
                platform.limits?.titleMaxChars?.let {
                    Text("Title $it chars", style = MaterialTheme.typography.labelMedium)
                }
                platform.maxDurationSec?.let {
                    Text("Up to ${it.toInt()}s", style = MaterialTheme.typography.labelMedium)
                }
            }
            if (platform.transports.isNotEmpty()) {
                Text(
                    text = platform.transports.joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (platform.hasDisclosureStep) {
                Text(
                    text = "AI-generated content must be declared on upload",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.tertiary,
                )
            }
        }
    }
}
