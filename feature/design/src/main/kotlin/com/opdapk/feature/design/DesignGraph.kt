package com.opdapk.feature.design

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
import com.opdapk.core.model.DesignRoute
import com.opdapk.core.model.OdProject

/** Open Design projects, runs and previews. */
fun NavGraphBuilder.designGraph(nav: NavHostController) {
    composable<DesignRoute> { entry ->
        DesignScreen(projectId = entry.toRoute<DesignRoute>().projectId)
    }
}

@Composable
internal fun DesignScreen(projectId: String?) {
    val graph = LocalAppGraph.current
    var projects by remember { mutableStateOf<List<OdProject>?>(null) }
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
        runCatching { api.odProjects() }
            .onSuccess { projects = it.projects }
            .onFailure { error = it.message }
        loading = false
    }

    Column(modifier = Modifier.fillMaxSize().padding(horizontal = OpdSpacing.lg)) {
        Text(
            text = "Design",
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.padding(vertical = OpdSpacing.md),
        )
        when {
            loading -> SkeletonCardList(count = 3)
            error != null -> ErrorState(
                title = "Open Design did not answer",
                message = error,
                onRetry = { error = null; reload++ },
            )
            projects.isNullOrEmpty() -> EmptyState(
                title = "No projects yet",
                message = "Design projects created on the gateway appear here, with their runs, files and exports.",
            )
            else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
                items(projects.orEmpty(), key = { it.id }) { project ->
                    ProjectCard(project, selected = project.id == projectId)
                }
            }
        }
    }
}

@Composable
private fun ProjectCard(project: OdProject, selected: Boolean) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(OpdSpacing.lg), verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
            Text(project.name.ifBlank { "Untitled project" }, style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(OpdSpacing.md)) {
                project.status?.let { Text(it.replaceFirstChar(Char::uppercase), style = MaterialTheme.typography.labelMedium) }
                project.kind?.let { Text(it, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                if (selected) Text("Opened", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}
