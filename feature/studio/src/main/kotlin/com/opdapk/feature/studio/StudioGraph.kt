package com.opdapk.feature.studio

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.toRoute
import com.opdapk.core.data.LocalAppGraph
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.components.ErrorState
import com.opdapk.core.designsystem.components.SkeletonCardList
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.AmrModel
import com.opdapk.core.model.StudioRoute
import androidx.navigation.compose.composable
import kotlinx.serialization.json.JsonObject

/** Studio entry point: generation and cover composition start here. */
fun NavGraphBuilder.studioGraph(nav: NavHostController) {
    composable<StudioRoute> { entry ->
        StudioScreen(refAssetId = entry.toRoute<StudioRoute>().refAssetId)
    }
}

@Composable
internal fun StudioScreen(refAssetId: String?) {
    val graph = LocalAppGraph.current
    var models by remember { mutableStateOf<List<AmrModel>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) {
        val api = graph.gateway.api
        if (api == null) {
            loading = false
            return@LaunchedEffect
        }
        runCatching { api.amrModels() }
            .onSuccess { catalogue -> models = catalogue.items.distinctBy(AmrModel::id) }
            .onFailure { error = it.message }
        loading = false
    }

    Column(modifier = Modifier.fillMaxSize().padding(horizontal = OpdSpacing.lg)) {
        Text(
            text = "Studio",
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.padding(vertical = OpdSpacing.md),
        )
        when {
            loading -> SkeletonCardList(count = 3)
            error != null -> ErrorState(
                title = "The model catalogue did not answer",
                message = error,
                onRetry = { loading = true; error = null },
            )
            models.isNullOrEmpty() -> EmptyState(
                title = "No models yet",
                message = "Pair this phone with a gateway to see the image and video models it can run.",
            )
            else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
                items(models.orEmpty(), key = { it.id }) { model -> ModelCard(model) }
            }
        }
    }
}

@Composable
private fun ModelCard(model: AmrModel) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(OpdSpacing.lg), verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
            Text(model.name, style = MaterialTheme.typography.titleMedium)
            model.summary?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val parameters = (model.generationSchema?.get("properties") as? JsonObject)?.size
            Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
                val tags = buildList {
                    add(model.kind.replace('_', ' '))
                    if (parameters != null && parameters > 0) add("$parameters parameters")
                    addAll(model.recommendedCapabilities.take(2))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
                    tags.forEach { FilterChip(selected = false, onClick = {}, label = { Text(it) }) }
                }
            }
        }
    }
}
