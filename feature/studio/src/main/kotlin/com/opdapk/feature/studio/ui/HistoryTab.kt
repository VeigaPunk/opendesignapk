@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.opdapk.feature.studio.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.components.OpdCard
import com.opdapk.core.designsystem.components.OpdStatus
import com.opdapk.core.designsystem.components.StatusPill
import com.opdapk.core.designsystem.text.readableTime
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.Job
import com.opdapk.core.model.JobKinds
import com.opdapk.core.model.JobStatus
import com.opdapk.core.model.string
import com.opdapk.feature.studio.state.StudioJobs
import com.opdapk.feature.studio.state.StudioTab
import com.opdapk.feature.studio.state.StudioUiState
import com.opdapk.feature.studio.state.StudioViewModel
import com.opdapk.feature.studio.state.formOf
import com.opdapk.feature.studio.state.jobInputOf
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** Everything Studio has made, with filters and a way back into a job. */
@Composable
fun HistoryTab(state: StudioUiState, viewModel: StudioViewModel) {
    val jobs = state.historyJobs
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
    ) {
        if (state.historyFilterable) {
            item(key = "filters") {
                HistoryFilters(state = state, viewModel = viewModel)
            }
        }
        if (state.studioJobs.isEmpty()) {
            item(key = "empty") {
                EmptyState(
                    modifier = Modifier.fillParentMaxHeight(),
                    title = "Nothing made yet",
                    message = "Every image, clip, sound and cover you make in Studio is listed here.",
                    icon = Icons.Outlined.History,
                    actionLabel = "Generate something",
                    onAction = { viewModel.selectTab(StudioTab.GENERATE) },
                )
            }
        } else if (jobs.isEmpty()) {
            item(key = "no-match") {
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
        items(jobs, key = { "job-${it.id}" }) { job ->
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

/** Two menus on one line, so the filters never take more room than a row of the list. */
@Composable
private fun HistoryFilters(state: StudioUiState, viewModel: StudioViewModel) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
    ) {
        FilterMenu(
            all = "All kinds",
            options = StudioJobs.KINDS.toList(),
            selected = state.historyKind,
            label = StudioJobs::shortLabel,
            onSelect = viewModel::setHistoryKind,
        )
        FilterMenu(
            all = "Any status",
            options = JobStatus.entries.filter { it != JobStatus.UNKNOWN },
            selected = state.historyStatus,
            label = { status -> OpdStatus.label(status) },
            onSelect = viewModel::setHistoryStatus,
        )
    }
}

@Composable
private fun <T : Any> FilterMenu(
    all: String,
    options: List<T>,
    selected: T?,
    label: (T) -> String,
    onSelect: (T?) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        FilterChip(
            selected = selected != null,
            onClick = { open = true },
            label = { Text(selected?.let(label) ?: all) },
            trailingIcon = { Icon(Icons.Outlined.ArrowDropDown, contentDescription = null) },
            modifier = Modifier
                .heightIn(min = OpdSpacing.touchTarget)
                .semantics { role = Role.DropdownList },
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (option in listOf<T?>(null) + options) {
                val current = option == selected
                DropdownMenuItem(
                    text = { Text(option?.let(label) ?: all) },
                    onClick = {
                        open = false
                        onSelect(option)
                    },
                    trailingIcon = if (current) {
                        { Icon(Icons.Outlined.Check, contentDescription = null) }
                    } else {
                        null
                    },
                    modifier = Modifier
                        .heightIn(min = OpdSpacing.touchTarget)
                        .semantics { this.selected = current },
                )
            }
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
                    text = rowTitle(job),
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                StatusPill(job.status)
            }
            Text(
                text = rowSummary(job),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** What the person wrote is what they recognise; a job without text falls back to its kind. */
private fun rowTitle(job: Job): String =
    (formOf(job)?.prompt ?: job.input?.string("title"))?.trim()?.takeIf { it.isNotEmpty() }
        ?: JobKinds.label(job.kind)

private fun rowSummary(job: Job): String = listOfNotNull(
    JobKinds.label(job.kind),
    // Cover compose and other model-less jobs simply have no model part.
    jobInputOf(job.input).model,
    job.createdAt?.let(::shortTime),
).joinToString(" · ")

private fun shortTime(iso: String): String =
    runCatching { readableTime(Instant.parse(iso).toEpochMilli()) }.getOrDefault(iso)

/** The gateway's UTC ISO-8601 stamp in the phone's zone and locale; the raw text if unparsable. */
internal fun localTime(iso: String): String = runCatching {
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        .withLocale(Locale.getDefault())
        .withZone(ZoneId.systemDefault())
        .format(Instant.parse(iso))
}.getOrDefault(iso)
