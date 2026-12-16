package com.opdapk.feature.design

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.opdapk.core.designsystem.theme.OpdFontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.navigation.NavHostController
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.OdRun

private data class RunFilter(val status: String?, val label: String)

private val RUN_FILTERS = listOf(
    RunFilter(null, "All"),
    RunFilter("running", "Running"),
    RunFilter("succeeded", "Succeeded"),
    RunFilter("failed", "Failed"),
    RunFilter("canceled", "Canceled"),
)

/**
 * Runs across every project, or the runs of one project when [projectId] is present. The status
 * chips refetch with the chosen filter, so a long history never narrows in the client only.
 */
@Composable
internal fun RunsScreen(
    projectId: String?,
    initialStatus: String?,
    nav: NavHostController,
) {
    val api = rememberGatewayApi()
    if (api == null) {
        DesignScaffold(title = "Runs", onBack = { nav.popBackStack() }) { contentModifier ->
            UnpairedState(modifier = contentModifier)
        }
        return
    }
    var status by rememberSaveable { mutableStateOf(normalizeRunStatus(initialStatus)) }
    val runsLoad = rememberOdCachedLoad("runs:$projectId:$status", projectId, status) { client ->
        client.odRuns(projectId = projectId, conversationId = null, status = status).runs
    }
    val projectLoad = rememberOdCachedLoad("project:$projectId", projectId) { client ->
        projectId?.let { client.odProject(it).project }
    }
    val projectName = projectLoad.value?.name?.takeIf { it.isNotBlank() }
    val title = if (projectId == null) "Runs" else "Runs · ${projectName ?: projectId}"
    val filterLabel = status?.let(::runStatusLabel)?.lowercase()
    val emptyMessage = when {
        filterLabel != null -> "No run is $filterLabel right now. Choose All to see every run."
        projectId != null -> "Runs started for this project appear here, newest first."
        else -> "Runs started in any project appear here, newest first."
    }
    val bottomBar = rememberBottomBarPadding()

    DesignScaffold(
        title = title,
        onBack = { nav.popBackStack() },
        actions = {
            IconButton(
                onClick = {
                    runsLoad.reload()
                    projectLoad.reload()
                },
                modifier = Modifier.size(OpdSpacing.touchTarget),
            ) {
                Icon(Icons.Outlined.Refresh, contentDescription = "Refresh runs")
            }
        },
    ) { contentModifier ->
        Column(
            modifier = contentModifier
                .fillMaxSize()
                .padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
            ) {
                RUN_FILTERS.forEach { filter ->
                    FilterChip(
                        selected = status == filter.status,
                        onClick = { status = filter.status },
                        label = { Text(filter.label) },
                        modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                    )
                }
            }
            Spacer(modifier = Modifier.height(OpdSpacing.sm))
            OdLoadBox(
                load = runsLoad,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                emptyTitle = "No runs here",
                emptyMessage = emptyMessage,
                skeletonRows = 4,
                isEmpty = { runs -> runs.isEmpty() },
            ) { runs ->
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                    contentPadding = PaddingValues(bottom = OpdSpacing.lg + bottomBar),
                ) {
                    items(runs, key = { it.id }) { run ->
                        RunRow(run = run) {
                            nav.navigate(RunDetailRoute(runId = run.id, projectId = run.projectId))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RunRow(run: OdRun, onOpen: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = OpdSpacing.touchTarget)
            .clickable(onClick = onOpen),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(OpdSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = runStatusLabel(run.status),
                    style = MaterialTheme.typography.labelLarge,
                    color = runStatusColor(run.status),
                )
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = shortRunId(run.id),
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = OpdFontFamily),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(OpdSpacing.md)) {
                formatTime(run.createdAt)?.let { time ->
                    Text(
                        text = time,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = artifactLabel(run.artifactCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            run.error?.takeIf { it.isNotBlank() }?.let { error ->
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Only the five statuses the chips offer are kept; any other route value shows every run. */
private fun normalizeRunStatus(status: String?): String? {
    val value = status?.trim()?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
    return RUN_FILTERS.firstOrNull { it.status == value }?.status
}

private fun runStatusLabel(status: String): String = when (status.lowercase()) {
    "cancelled" -> "Canceled"
    "" -> "Unknown"
    else -> status.replaceFirstChar { it.uppercase() }
}

@Composable
private fun runStatusColor(status: String): Color = when (status.lowercase()) {
    "succeeded" -> MaterialTheme.colorScheme.primary
    "failed", "error" -> MaterialTheme.colorScheme.error
    "running", "queued", "starting" -> MaterialTheme.colorScheme.tertiary
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}

private fun shortRunId(id: String): String = if (id.length > 8) "${id.take(8)}…" else id.ifBlank { "Unknown" }

private fun artifactLabel(count: Int?): String = when (count) {
    null -> "Artifacts: not reported"
    0 -> "No artifacts"
    1 -> "1 artifact"
    else -> "$count artifacts"
}
