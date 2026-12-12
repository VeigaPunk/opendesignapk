@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.opdapk.feature.studio.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.Job
import com.opdapk.core.model.JobKinds
import com.opdapk.core.model.JobStatus
import com.opdapk.feature.studio.state.StudioJobs
import com.opdapk.feature.studio.state.StudioTab
import com.opdapk.feature.studio.state.StudioUiState
import com.opdapk.feature.studio.state.StudioViewModel
import com.opdapk.feature.studio.state.jobInputOf
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** Everything Studio has made, with filters and a way back into a job. */
@Composable
fun HistoryTab(state: StudioUiState, viewModel: StudioViewModel) {
    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        ) {
            Text(
                text = state.historyJobs.size.let { if (it == 1) "1 job in Studio history" else "$it jobs in Studio history" },
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { heading() },
            )
            KindFilters(selected = state.historyKind, onSelect = viewModel::setHistoryKind)
            StatusFilters(selected = state.historyStatus, onSelect = viewModel::setHistoryStatus)
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
        ) {
            val jobs = state.historyJobs
            if (jobs.isEmpty()) {
                item(key = "empty") {
                    EmptyState(
                        title = "No jobs match",
                        message = "Nothing in Studio's history matches these filters.",
                    )
                }
            } else {
                items(jobs, key = { it.id }) { job ->
                    HistoryRow(
                        job = job,
                        onClick = {
                            // selectTab clears the selection, so open the job after switching.
                            viewModel.selectTab(StudioTab.JOBS)
                            viewModel.openJob(job.id)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun KindFilters(selected: String?, onSelect: (String?) -> Unit) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
    ) {
        FilterChip(
            selected = selected == null,
            onClick = { onSelect(null) },
            label = { Text("All") },
            modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
        )
        for (kind in StudioJobs.KINDS) {
            FilterChip(
                selected = selected == kind,
                onClick = { onSelect(kind) },
                label = { Text(JobKinds.label(kind)) },
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            )
        }
    }
}

@Composable
private fun StatusFilters(selected: JobStatus?, onSelect: (JobStatus?) -> Unit) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
    ) {
        FilterChip(
            selected = selected == null,
            onClick = { onSelect(null) },
            label = { Text("Any status") },
            modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
        )
        for (status in JobStatus.entries) {
            if (status == JobStatus.UNKNOWN) continue
            FilterChip(
                selected = selected == status,
                onClick = { onSelect(status) },
                label = { Text(statusLabel(status)) },
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            )
        }
    }
}

@Composable
private fun HistoryRow(job: Job, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 96.dp)
            .semantics(mergeDescendants = true) {},
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(OpdSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                verticalAlignment = Alignment.Top,
            ) {
                Text(
                    text = JobKinds.label(job.kind),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                StatusChip(status = job.status)
            }
            Text(
                text = rowSummary(job),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun StatusChip(status: JobStatus) {
    val (container, content) = statusColors(status)
    Surface(color = container, contentColor = content, shape = CircleShape) {
        Text(
            text = statusLabel(status),
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = OpdSpacing.sm, vertical = OpdSpacing.xs),
        )
    }
}

private fun rowSummary(job: Job): String {
    val input = jobInputOf(job.input)
    val prompt = input.prompt?.let { if (it.length > 80) it.take(80).trimEnd() + "…" else it }
    // Cover compose and other model-less jobs simply have no model part.
    return listOfNotNull(input.model, prompt, job.createdAt?.let(::localTime)).joinToString(" · ")
}

/** The gateway's UTC ISO-8601 stamp in the phone's zone and locale; the raw text if unparsable. */
internal fun localTime(iso: String): String = runCatching {
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        .withLocale(Locale.getDefault())
        .withZone(ZoneId.systemDefault())
        .format(Instant.parse(iso))
}.getOrDefault(iso)

@Composable
private fun statusColors(status: JobStatus): Pair<Color, Color> {
    val scheme = MaterialTheme.colorScheme
    return when (status) {
        JobStatus.QUEUED, JobStatus.RUNNING -> scheme.secondaryContainer to scheme.onSecondaryContainer
        JobStatus.SUCCEEDED -> scheme.primaryContainer to scheme.onPrimaryContainer
        JobStatus.FAILED -> scheme.errorContainer to scheme.onErrorContainer
        JobStatus.CANCELED, JobStatus.UNKNOWN -> scheme.surfaceContainerHighest to scheme.onSurfaceVariant
    }
}

private fun statusLabel(status: JobStatus): String = when (status) {
    JobStatus.QUEUED -> "Queued"
    JobStatus.RUNNING -> "Running"
    JobStatus.SUCCEEDED -> "Done"
    JobStatus.FAILED -> "Failed"
    JobStatus.CANCELED -> "Canceled"
    JobStatus.UNKNOWN -> "Unknown"
}
