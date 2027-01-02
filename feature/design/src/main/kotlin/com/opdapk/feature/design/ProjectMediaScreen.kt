@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.opdapk.feature.design

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import com.opdapk.core.data.LocalAppGraph
import com.opdapk.core.designsystem.components.AssetThumbnail
import com.opdapk.core.designsystem.components.ConfirmCostSheet
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.components.ErrorState
import com.opdapk.core.designsystem.components.JobProgressCard
import com.opdapk.core.designsystem.components.SkeletonCardList
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.AssetKind
import com.opdapk.core.model.Job
import com.opdapk.core.model.JobStatus
import com.opdapk.core.model.LibraryRoute
import com.opdapk.core.model.OdAudioKinds
import com.opdapk.core.model.OdMediaLimits
import com.opdapk.core.model.OdMediaModel
import com.opdapk.core.model.OdMediaSurfaces
import com.opdapk.core.model.OdMediaTask
import com.opdapk.core.model.mediaResult
import com.opdapk.core.network.GatewayApi
import com.opdapk.core.voice.ui.VoiceButton

/**
 * One project's media: the daemon's models, one generation at a time behind the cost gate, the
 * gateway's live job, and every media task the design service recorded for the project.
 *
 * The generation itself continues on the gateway: leaving this screen stops the daemon-side wait
 * polling but never the job. A placeholder output is labelled as one; nothing here presents a stub
 * as a real generation.
 */
@Composable
internal fun ProjectMediaScreen(projectId: String, nav: NavHostController) {
    val graph = LocalAppGraph.current
    val api = rememberGatewayApi()
    val viewModel: ProjectMediaViewModel = viewModel(key = "project-media:$projectId") {
        ProjectMediaViewModel(
            projectId = projectId,
            api = { graph.gateway.api?.asProjectMediaApi() },
            jobsState = graph.jobs.state,
        )
    }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val filesLoad = rememberOdCachedLoad("files:$projectId", projectId) { client ->
        client.odGet(OdPaths.projectFiles(projectId))
    }
    val imageFiles = remember(filesLoad.value) {
        filesLoad.value.files()
            .filter { !it.isDirectory && it.name.lowercase().let(::isImageName) }
            .map { it.name }
    }
    val bottomBar = rememberBottomBarPadding()

    // The screen is the one place that knows when a pairing appears: the state holder starts its
    // read on construction, and this closes the gap when it was constructed while unpaired.
    LaunchedEffect(api) {
        if (api != null && !state.hasCatalogue && state.catalogueError == null && !state.loading) {
            viewModel.refresh()
        }
    }

    DesignScaffold(
        title = stringResource(R.string.design_media_title),
        onBack = { nav.popBackStack() },
    ) { modifier ->
        if (api == null) {
            UnpairedState(modifier)
            return@DesignScaffold
        }
        when {
            state.loading && !state.hasCatalogue -> SkeletonCardList(
                count = 3,
                modifier = modifier.padding(OpdSpacing.lg),
            )

            state.catalogueError != null && !state.hasCatalogue -> ErrorState(
                title = stringResource(R.string.design_media_catalogue_failed),
                message = state.catalogueError,
                onRetry = viewModel::refresh,
                modifier = modifier,
            )

            else -> Column(
                modifier = modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm)
                    .padding(bottom = bottomBar),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
            ) {
                GenerateSection(
                    state = state,
                    imageFiles = imageFiles,
                    filesLoading = filesLoad.loading && filesLoad.value == null,
                    viewModel = viewModel,
                )

                JobsSection(
                    state = state,
                    api = api,
                    onOpenLibrary = { assetId ->
                        nav.navigate(LibraryRoute(assetId = assetId)) { launchSingleTop = true }
                    },
                    viewModel = viewModel,
                )

                TasksSection(state = state, viewModel = viewModel)
            }
        }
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

    if (state.cancelJobId != null) {
        ConfirmDialog(
            title = stringResource(R.string.design_media_cancel_title),
            message = stringResource(R.string.design_media_cancel_message),
            confirmLabel = stringResource(R.string.design_media_cancel),
            onDismiss = viewModel::dismissCancel,
            onConfirm = viewModel::confirmCancel,
        )
    }
}

// --- generate ------------------------------------------------------------------------------------

@Composable
private fun GenerateSection(
    state: ProjectMediaUiState,
    imageFiles: List<String>,
    filesLoading: Boolean,
    viewModel: ProjectMediaViewModel,
) {
    SectionCard(
        title = stringResource(R.string.design_media_title),
        subtitle = if (state.surfaceSourceIsAccount) {
            stringResource(R.string.design_media_catalogue_account)
        } else {
            stringResource(R.string.design_media_catalogue_full)
        },
    ) {
        state.catalogueNote?.takeIf { it.isNotBlank() }?.let { note ->
            Text(
                text = note,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        // A fallback for one surface is said here, where the models it explains are on screen.
        state.surfaceFallbackNote?.takeIf { it.isNotBlank() }?.let { note ->
            Text(
                text = note,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Text(
            text = stringResource(R.string.design_media_kind),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        ) {
            FilterChip(
                selected = state.form.surface == OdMediaSurfaces.IMAGE,
                onClick = { viewModel.setSurface(OdMediaSurfaces.IMAGE) },
                label = { Text(stringResource(R.string.design_media_kind_image)) },
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            )
            FilterChip(
                selected = state.form.surface == OdMediaSurfaces.VIDEO,
                onClick = { viewModel.setSurface(OdMediaSurfaces.VIDEO) },
                label = { Text(stringResource(R.string.design_media_kind_video)) },
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            )
            FilterChip(
                selected = state.form.surface == OdMediaSurfaces.AUDIO,
                onClick = { viewModel.setSurface(OdMediaSurfaces.AUDIO) },
                label = { Text(stringResource(R.string.design_media_kind_audio)) },
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            )
        }

        MediaModelPicker(
            models = state.models,
            selected = state.model,
            onSelect = viewModel::setModel,
        )
        state.model?.hint?.takeIf { it.isNotBlank() }?.let { hint ->
            Text(
                text = hint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (state.models.isEmpty()) {
            Text(
                text = stringResource(R.string.design_media_catalogue_empty),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        OutlinedTextField(
            value = state.form.prompt,
            onValueChange = viewModel::setPrompt,
            label = { Text(stringResource(R.string.design_media_prompt)) },
            placeholder = { Text(stringResource(R.string.design_media_prompt_hint)) },
            trailingIcon = { VoiceButton(state.form.prompt, viewModel::setPrompt) },
            minLines = 3,
            maxLines = 8,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = OpdSpacing.touchTarget),
        )

        if (state.form.surface != OdMediaSurfaces.AUDIO) {
            val aspects = state.aspects
            if (aspects.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.design_media_aspect),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
                ) {
                    FilterChip(
                        selected = state.form.aspect == null,
                        onClick = { viewModel.setAspect(null) },
                        label = { Text(stringResource(R.string.design_media_default)) },
                        modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                    )
                    aspects.forEach { aspect ->
                        FilterChip(
                            selected = state.form.aspect == aspect,
                            onClick = { viewModel.setAspect(aspect) },
                            label = { Text(aspect) },
                            modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                        )
                    }
                }
            }
        }

        if (state.form.surface == OdMediaSurfaces.IMAGE) {
            Row(horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
                OutlinedTextField(
                    value = state.form.resolution,
                    onValueChange = viewModel::setResolution,
                    label = { Text(stringResource(R.string.design_media_resolution)) },
                    placeholder = { Text(stringResource(R.string.design_media_resolution_hint)) },
                    singleLine = true,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = OpdSpacing.touchTarget),
                )
                OutlinedTextField(
                    value = state.form.quality,
                    onValueChange = viewModel::setQuality,
                    label = { Text(stringResource(R.string.design_media_quality)) },
                    placeholder = { Text(stringResource(R.string.design_media_quality_hint)) },
                    singleLine = true,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = OpdSpacing.touchTarget),
                )
            }
        }

        if (state.form.surface == OdMediaSurfaces.VIDEO) {
            val lengths = state.videoLengths
            ChoiceRow(
                label = stringResource(R.string.design_media_length),
                choices = lengths,
                selected = state.form.videoLengthSec,
                onSelect = viewModel::setVideoLength,
                render = { seconds -> stringResource(R.string.design_media_length_value, seconds) },
            )
        }

        if (state.form.surface == OdMediaSurfaces.AUDIO) {
            Text(
                text = stringResource(R.string.design_media_audio_kind),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
            ) {
                FilterChip(
                    selected = state.form.audioKind == OdAudioKinds.MUSIC,
                    onClick = { viewModel.setAudioKind(OdAudioKinds.MUSIC) },
                    label = { Text(stringResource(R.string.design_media_audio_music)) },
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                )
                FilterChip(
                    selected = state.form.audioKind == OdAudioKinds.SPEECH,
                    onClick = { viewModel.setAudioKind(OdAudioKinds.SPEECH) },
                    label = { Text(stringResource(R.string.design_media_audio_speech)) },
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                )
                FilterChip(
                    selected = state.form.audioKind == OdAudioKinds.SFX,
                    onClick = { viewModel.setAudioKind(OdAudioKinds.SFX) },
                    label = { Text(stringResource(R.string.design_media_audio_sfx)) },
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                )
            }
            val durations = state.audioDurations
            ChoiceRow(
                label = stringResource(R.string.design_media_duration),
                choices = durations,
                selected = state.form.audioDurationSec,
                onSelect = viewModel::setAudioDuration,
                render = { seconds -> stringResource(R.string.design_media_length_value, seconds) },
            )
        }

        ReferenceSection(
            state = state,
            imageFiles = imageFiles,
            filesLoading = filesLoading,
            viewModel = viewModel,
        )

        FilledTonalButton(
            onClick = viewModel::submit,
            enabled = state.canSubmit,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = OpdSpacing.touchTarget),
        ) {
            Text(stringResource(R.string.design_media_generate))
        }
        if (state.submitting) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Text(
                text = stringResource(R.string.design_media_generating),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = stringResource(R.string.design_media_paid_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        state.submitError?.let { message ->
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
            TextButton(onClick = viewModel::dismissError) {
                Text(stringResource(R.string.design_media_dismiss))
            }
        }
        state.notice?.let { message ->
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun MediaModelPicker(
    models: List<OdMediaModel>,
    selected: OdMediaModel?,
    onSelect: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = it && models.isNotEmpty() },
        modifier = Modifier.fillMaxWidth(),
    ) {
        OutlinedTextField(
            value = selected?.label ?: stringResource(R.string.design_media_model_default),
            onValueChange = {},
            readOnly = true,
            label = { Text(stringResource(R.string.design_media_model)) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, true)
                .fillMaxWidth()
                .heightIn(min = OpdSpacing.touchTarget),
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            models.forEach { model ->
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(
                                text = model.label,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            model.provider?.takeIf { it.isNotBlank() }?.let { provider ->
                                Text(
                                    text = provider,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    },
                    onClick = {
                        expanded = false
                        onSelect(model.id)
                    },
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                )
            }
        }
    }
}

/** A row of optional numeric choices with an explicit "Default" (send nothing). */
@Composable
private fun <T> ChoiceRow(
    label: String,
    choices: List<T>,
    selected: T?,
    onSelect: (T?) -> Unit,
    render: @Composable (T) -> String,
) {
    if (choices.isEmpty()) return
    Text(
        text = label,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
    ) {
        FilterChip(
            selected = selected == null,
            onClick = { onSelect(null) },
            label = { Text(stringResource(R.string.design_media_default)) },
            modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
        )
        choices.forEach { choice ->
            val text = render(choice)
            FilterChip(
                selected = selected == choice,
                onClick = { onSelect(choice) },
                label = { Text(text) },
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            )
        }
    }
}

@Composable
private fun ReferenceSection(
    state: ProjectMediaUiState,
    imageFiles: List<String>,
    filesLoading: Boolean,
    viewModel: ProjectMediaViewModel,
) {
    if (state.form.surface == OdMediaSurfaces.AUDIO) return
    SectionCard(
        title = stringResource(R.string.design_media_references),
        subtitle = stringResource(R.string.design_media_references_body),
        trailing = if (state.form.imageRefs.isEmpty()) {
            null
        } else {
            {
                TextButton(onClick = viewModel::clearImageRefs) {
                    Text(stringResource(R.string.design_media_references_clear))
                }
            }
        },
    ) {
        when {
            state.model == null -> Unit
            !state.referenceModels -> Text(
                text = stringResource(R.string.design_media_references_unsupported),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            filesLoading -> SkeletonCardList(count = 1)

            imageFiles.isEmpty() -> Text(
                text = stringResource(R.string.design_media_references_empty),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            else -> {
                imageFiles.take(MAX_REFERENCE_ROWS).forEach { name ->
                    val checked = name in state.form.imageRefs
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = OpdSpacing.touchTarget)
                            .toggleable(
                                value = checked,
                                role = Role.Checkbox,
                                onValueChange = { viewModel.toggleImageRef(name) },
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                    ) {
                        Checkbox(checked = checked, onCheckedChange = null)
                        Text(
                            text = name,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                if (imageFiles.size > MAX_REFERENCE_ROWS) {
                    Text(
                        text = stringResource(
                            R.string.design_media_more_files,
                            imageFiles.size - MAX_REFERENCE_ROWS,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = stringResource(
                        R.string.design_media_references_limit,
                        OdMediaLimits.MAX_IMAGE_REFERENCES,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

// --- jobs ----------------------------------------------------------------------------------------

@Composable
private fun JobsSection(
    state: ProjectMediaUiState,
    api: GatewayApi?,
    onOpenLibrary: (String) -> Unit,
    viewModel: ProjectMediaViewModel,
) {
    SectionCard(title = stringResource(R.string.design_media_jobs)) {
        state.wait?.let { wait -> WaitBlock(wait = wait, onStop = viewModel::stopWatching) }

        val jobs = state.projectJobs
        if (jobs.isEmpty()) {
            if (state.wait == null) {
                EmptyState(
                    title = stringResource(R.string.design_media_jobs_empty_title),
                    message = stringResource(R.string.design_media_jobs_empty_body),
                )
            }
        } else {
            jobs.forEach { job ->
                MediaJobCard(
                    job = job,
                    api = api,
                    cancelling = state.cancelling,
                    onCancel = { viewModel.requestCancel(job.id) },
                    onOpenLibrary = onOpenLibrary,
                )
            }
        }
    }
}

@Composable
private fun WaitBlock(wait: MediaWaitState, onStop: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.design_media_waiting),
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = statusLabel(wait.status),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (wait.watching) {
                OutlinedButton(
                    onClick = onStop,
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text(stringResource(R.string.design_media_stop_waiting))
                }
            }
        }
        if (wait.progress.isNotEmpty()) {
            Text(
                text = stringResource(R.string.design_media_wait_progress),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            wait.progress.takeLast(MAX_WAIT_LINES_SHOWN).forEach { line ->
                Text(
                    text = "· $line",
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        wait.error?.let { message ->
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        NextStep(wait.nextStep)
    }
}

@Composable
private fun MediaJobCard(
    job: Job,
    api: GatewayApi?,
    cancelling: Boolean,
    onCancel: () -> Unit,
    onOpenLibrary: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
        JobProgressCard(job = job)
        when (job.status) {
            JobStatus.FAILED -> {
                Text(
                    text = job.error?.message?.takeIf { it.isNotBlank() } ?: "The generation failed.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                NextStep(job.mediaNextStep())
            }

            JobStatus.CANCELED -> Text(
                text = stringResource(R.string.design_media_canceled_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            JobStatus.SUCCEEDED -> {
                val result = job.mediaResult()
                if (result == null || !result.hasOutput) {
                    Text(
                        text = stringResource(R.string.design_media_success_no_output),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    if (result.placeholder) {
                        PlaceholderNotice()
                    }
                    Outputs(job = job, api = api, onOpenLibrary = onOpenLibrary)
                }
            }

            else -> Unit
        }
        if (job.status.isActive) {
            OutlinedButton(
                onClick = onCancel,
                enabled = !cancelling,
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text(stringResource(R.string.design_media_cancel))
            }
        }
    }
}

@Composable
private fun PlaceholderNotice() {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(OpdSpacing.md),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        ) {
            Text(
                text = stringResource(R.string.design_media_placeholder_badge),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            Text(
                text = stringResource(R.string.design_media_placeholder_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            Text(
                text = stringResource(R.string.design_media_placeholder_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
        }
    }
}

@Composable
private fun Outputs(
    job: Job,
    api: GatewayApi?,
    onOpenLibrary: (String) -> Unit,
) {
    val result = job.mediaResult() ?: return
    Text(
        text = stringResource(R.string.design_media_output),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    result.files.forEach { file ->
        val details = fileDetails(kind = null, mime = file.mime, size = file.bytes)
        Text(
            text = file.name.ifBlank { file.path },
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (details.isNotEmpty()) {
            Text(
                text = details,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    result.assetIds.forEachIndexed { index, assetId ->
        val file = result.files.getOrNull(index)
        val kind = assetKindOf(file?.mime)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(OpdSpacing.md),
        ) {
            AssetThumbnail(
                model = api?.thumbnailUrl(assetId),
                kind = kind,
                headers = api?.authHeaders().orEmpty(),
                contentDescription = file?.name,
                modifier = Modifier.size(56.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = file?.name?.takeIf { it.isNotBlank() } ?: assetId,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(R.string.design_media_saved_library),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = { onOpenLibrary(assetId) }) {
                Text(stringResource(R.string.design_media_open_in_library))
            }
        }
    }
}

/** The daemon's ladder value, shown verbatim, plus the one sentence it means. */
@Composable
private fun NextStep(nextStep: String?) {
    val label = nextStepLabel(nextStep) ?: return
    val hint = mediaNextStepHint(nextStep)
    Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (hint != null) {
            Text(
                text = hint,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

// --- tasks ---------------------------------------------------------------------------------------

@Composable
private fun TasksSection(state: ProjectMediaUiState, viewModel: ProjectMediaViewModel) {
    SectionCard(
        title = stringResource(R.string.design_media_tasks),
        trailing = {
            TextButton(
                onClick = { viewModel.refreshTasks() },
                enabled = !state.tasksLoading,
            ) {
                Text(stringResource(R.string.design_media_tasks_refresh))
            }
        },
    ) {
        if (state.tasksLoading && state.tasks.isEmpty()) {
            SkeletonCardList(count = 2)
            return@SectionCard
        }
        state.tasksError?.let { message ->
            Text(
                text = stringResource(R.string.design_media_tasks_failed),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.error,
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return@SectionCard
        }
        if (state.tasks.isEmpty()) {
            Text(
                text = stringResource(R.string.design_media_tasks_empty),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return@SectionCard
        }
        state.tasks.forEach { task -> MediaTaskRow(task) }
    }
}

@Composable
private fun MediaTaskRow(task: OdMediaTask) {
    val title = task.file?.name?.takeIf { it.isNotBlank() }
        ?: task.model?.takeIf { it.isNotBlank() }
        ?: stringResource(R.string.design_media_task_untitled)
    val meta = buildList {
        add(statusLabel(task.status))
        task.surface?.takeIf { it.isNotBlank() }?.let { add(OdMediaSurfaces.label(it)) }
        task.model?.takeIf { it.isNotBlank() }?.let(::add)
        if (task.progressCount > 0) add("${task.progressCount} progress lines")
        listTime(task.startedAt ?: task.endedAt)?.let(::add)
    }.joinToString(" · ")
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = OpdSpacing.xs),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = meta,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        task.file?.let { file ->
            val details = fileDetails(kind = null, mime = file.mime, size = file.size)
            if (details.isNotEmpty()) {
                Text(
                    text = details,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        task.error?.let { error ->
            Text(
                text = error.message.ifBlank { stringResource(R.string.design_media_task_failed) },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
            NextStep(error.nextStep)
        }
    }
}

// --- small helpers -------------------------------------------------------------------------------

/** `running` → `Running`, so an unknown daemon state is still readable and never hidden. */
private fun statusLabel(status: String): String =
    if (status.isBlank()) "Unknown" else status.replace('_', ' ').replaceFirstChar { it.uppercase() }

private fun isImageName(name: String): Boolean =
    name.endsWith(".png") || name.endsWith(".jpg") || name.endsWith(".jpeg") ||
        name.endsWith(".webp") || name.endsWith(".gif")

private fun assetKindOf(mime: String?): AssetKind = when {
    mime == null -> AssetKind.UNKNOWN
    mime.startsWith("image/") -> AssetKind.IMAGE
    mime.startsWith("video/") -> AssetKind.VIDEO
    mime.startsWith("audio/") -> AssetKind.AUDIO
    else -> AssetKind.OTHER
}

private const val MAX_REFERENCE_ROWS = 24
private const val MAX_WAIT_LINES_SHOWN = 6
