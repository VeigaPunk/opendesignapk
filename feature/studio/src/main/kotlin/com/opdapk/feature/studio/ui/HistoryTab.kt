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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.components.OpdCard
import com.opdapk.core.designsystem.components.OpdStatus
import com.opdapk.core.designsystem.components.StatusPill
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
                    if (state.historyKind == null && state.historyStatus == null) {
                        EmptyState(
                            title = "Nothing made yet",
                            message = "Every image, clip, sound and cover you make in Studio is listed here.",
                            icon = Icons.Outlined.History,
                            actionLabel = "Generate something",
                            onAction = { viewModel.selectTab(StudioTab.GENERATE) },
                        )
                    } else {
                        EmptyState(
                            title = "No jobs match these filters",
                            message = "Try a different kind or status.",
                            icon = Icons.Outlined.SearchOff,
                            actionLabel = "Clear filters",
                            onAction = {
                                viewModel.setHistoryKind(null)
                                viewModel.setHistoryStatus(null)
                            },
                        )
                    }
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
                label = { Text(OpdStatus.label(status)) },
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            )
        }
    }
}

@Composable
private fun HistoryRow(job: Job, onClick: () -> Unit) {
    OpdCard(onClick = onClick) {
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
                StatusPill(job.status)
            }
            Text(
                text = rowSummary(job),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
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
