package com.opdapk.feature.studio.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.components.JobProgressCard
import com.opdapk.core.designsystem.components.OpdIcons
import com.opdapk.core.designsystem.components.accountName
import com.opdapk.core.designsystem.components.connectionText
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.Asset
import com.opdapk.core.model.AssetKind
import com.opdapk.core.model.Job
import com.opdapk.core.model.JobStatus
import com.opdapk.core.network.GatewayApi
import com.opdapk.core.network.streamingClient
import com.opdapk.feature.studio.state.StudioTab
import com.opdapk.feature.studio.state.StudioUiState
import com.opdapk.feature.studio.state.StudioViewModel

private val listPadding = PaddingValues(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm)

/**
 * Live jobs and the result of the one that is open. The list keeps every job this app can still
 * cancel or reopen; a selected job becomes a result view with its progress, failure, media,
 * provenance and the actions the asset supports.
 */
@Composable
fun JobsTab(
    state: StudioUiState,
    viewModel: StudioViewModel,
    api: GatewayApi?,
    onSendToPipeline: (String) -> Unit,
    onOpenInLibrary: (String) -> Unit,
) {
    val job = state.selectedJob
    if (job == null) {
        JobsOverview(state = state, viewModel = viewModel)
    } else {
        JobDetail(
            state = state,
            viewModel = viewModel,
            job = job,
            api = api,
            onSendToPipeline = onSendToPipeline,
            onOpenInLibrary = onOpenInLibrary,
        )
    }
}

@Composable
private fun JobsOverview(state: StudioUiState, viewModel: StudioViewModel) {
    val active = state.activeJobs
    val finished = state.studioJobs
        .filter { it.status.isTerminal }
        .sortedByDescending { it.createdAt.orEmpty() }
        .take(5)

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = listPadding,
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
    ) {
        if (active.isEmpty() && finished.isEmpty()) {
            item(key = "empty") {
                EmptyState(
                    modifier = Modifier.fillParentMaxHeight(),
                    title = "Nothing running",
                    icon = OpdIcons.Activity,
                    message = "Generations and cover compositions you start appear here while they run.",
                    actionLabel = "Generate something",
                    onAction = { viewModel.selectTab(StudioTab.GENERATE) },
                )
            }
        }

        if (active.isNotEmpty()) {
            item(key = "active-heading") {
                SectionHeading("Running now")
            }
            items(active, key = { job -> "active-${job.id}" }) { job ->
                JobProgressCard(job = job, onClick = { viewModel.openJob(job.id) })
            }
        }

        if (finished.isNotEmpty()) {
            item(key = "finished-heading") {
                SectionHeading("Finished recently")
            }
            items(finished, key = { job -> "finished-${job.id}" }) { job ->
                JobProgressCard(job = job, onClick = { viewModel.openJob(job.id) })
            }
        }
    }
}

@Composable
private fun JobDetail(
    state: StudioUiState,
    viewModel: StudioViewModel,
    job: Job,
    api: GatewayApi?,
    onSendToPipeline: (String) -> Unit,
    onOpenInLibrary: (String) -> Unit,
) {
    val asset = state.selectedAsset
    val provenance = state.selectedProvenance
    var projectChooserOpen by remember(job.id) { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = listPadding,
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
    ) {
        item(key = "back") {
            TextButton(
                onClick = { viewModel.openJob(null) },
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text("Back to jobs")
            }
        }

        item(key = "card") {
            JobProgressCard(job = job)
        }

        if (job.status.isActive) {
            item(key = "stop") {
                OutlinedButton(
                    onClick = { viewModel.cancelJob(job.id) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text(connectionText(gateway = "Stop waiting", standalone = "Cancel"))
                }
            }
        }

        if (job.status.isActive || job.status == JobStatus.CANCELED) {
            item(key = "stop-note") {
                Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
                    Text(
                        text = connectionText(
                            gateway = "Stopping ends this app's wait. The provider task is not cancelled " +
                                "and may still finish and be billed.",
                            standalone = "An image or a video can be cancelled only while it is still " +
                                "waiting. Once started it runs to the end and is charged. Audio cannot be cancelled.",
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (job.status == JobStatus.CANCELED) {
                        job.error?.message?.takeIf { it.isNotBlank() }?.let { message ->
                            Text(text = message, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (job.status.isActive) {
                        state.pushNote?.let { note ->
                            Text(
                                text = note,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            }
        }

        if (job.status == JobStatus.FAILED) {
            item(key = "failure") {
                // The card above already shows the reason when there is one.
                val code = job.error?.code?.takeIf { it.isNotBlank() }
                val reason = "No reason was reported.".takeIf { job.error?.message.isNullOrBlank() }
                NoteList(listOfNotNull(reason, code?.let { "${connectionText("Gateway code", "Code")}: $it" }))
            }
        }

        if (asset != null) {
            item(key = "viewer") {
                MediaViewer(
                    asset = asset,
                    contentUrl = api?.assetContentUrl(asset.id),
                    headers = api?.authHeaders().orEmpty(),
                    httpClient = remember(api) { api?.streamingClient() },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        if (provenance != null && provenance.hasAnything) {
            item(key = "provenance") {
                ProvenanceCard(summary = provenance, account = accountName(job.account))
            }
        }

        if (job.status.isTerminal && viewModel.canReuse(job)) {
            item(key = "reuse") {
                Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
                    ActionButton(label = "Use these settings again", onClick = { viewModel.reuseJob(job) })
                    Text(
                        text = "Fills in the Generate form. Nothing is sent or charged until you generate.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        if (asset != null) {
            item(key = "actions") {
                if (state.standalone) StandaloneResultActions(asset, viewModel, onOpenInLibrary) else JobResultActions(
                    asset = asset,
                    state = state,
                    viewModel = viewModel,
                    onSendToPipeline = onSendToPipeline,
                    projectChooserOpen = projectChooserOpen,
                    onToggleProjectChooser = {
                        val opening = !projectChooserOpen
                        projectChooserOpen = opening
                        if (opening) viewModel.loadDesignProjects()
                    },
                )
            }
        }
    }
}

@Composable
private fun JobResultActions(
    asset: Asset,
    state: StudioUiState,
    viewModel: StudioViewModel,
    onSendToPipeline: (String) -> Unit,
    projectChooserOpen: Boolean,
    onToggleProjectChooser: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
    ) {
        Button(
            onClick = { onSendToPipeline(asset.id) },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = OpdSpacing.touchTarget),
        ) {
            Text("Send to Pipeline")
        }
        if (asset.kind == AssetKind.IMAGE) {
            ActionButton(label = "Use as cover background", onClick = { viewModel.useAsCoverBackground(asset.id) })
        }
        ActionButton(label = "Send to a Design project", onClick = onToggleProjectChooser)
        if (projectChooserOpen) {
            DesignProjectChooser(
                state = state,
                onPick = { projectId -> viewModel.pushToProject(projectId, asset.id) },
            )
        }
        if (asset.kind == AssetKind.IMAGE) {
            ActionButton(label = "Use as a reference", onClick = { viewModel.useAsReference(asset.id) })
        }
    }
}

/** What a result can do without a gateway. Library holds the file, its download and the share sheet. */
@Composable
private fun StandaloneResultActions(asset: Asset, viewModel: StudioViewModel, onOpenInLibrary: (String) -> Unit) {
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(OpdSpacing.md)) {
        Button(
            onClick = { onOpenInLibrary(asset.id) },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = OpdSpacing.touchTarget),
        ) {
            Text("Share or download")
        }
        if (asset.kind == AssetKind.IMAGE) {
            ActionButton(label = "Use as a reference", onClick = { viewModel.useAsReference(asset.id) })
        }
    }
}

@Composable
private fun ActionButton(label: String, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = OpdSpacing.touchTarget),
    ) {
        Text(label)
    }
}

@Composable
private fun DesignProjectChooser(state: StudioUiState, onPick: (String) -> Unit) {
    val error = state.designProjectsError
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = OpdSpacing.md),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
    ) {
        if (state.pushing) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .size(OpdSpacing.xl)
                        .semantics { contentDescription = "Sending to the project" },
                    strokeWidth = 2.dp,
                )
                Text(
                    text = "Sending to the project",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.clearAndSetSemantics { },
                )
            }
        }
        if (error != null) {
            Text(
                text = error,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        state.pushNote?.let { note ->
            Text(
                text = note,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (state.designProjects.isEmpty() && error == null && !state.pushing) {
            Text(
                text = "No Design projects yet. Create one in Design first.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        state.designProjects.forEach { (id, name) ->
            OutlinedButton(
                onClick = { onPick(id) },
                enabled = !state.pushing,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text(name)
            }
        }
    }
}

@Composable
private fun SectionHeading(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = OpdSpacing.sm)
            .semantics { heading() },
    )
}

