package com.opdapk.feature.design

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.navigation.NavHostController
import com.opdapk.core.designsystem.components.ErrorState
import com.opdapk.core.designsystem.components.JobProgressCard
import com.opdapk.core.designsystem.components.SkeletonCardList
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.Job
import com.opdapk.core.model.JobStatus
import com.opdapk.core.model.LibraryRoute
import com.opdapk.core.model.OdExportRequest
import com.opdapk.core.model.long
import com.opdapk.core.model.string
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

private const val EXPORT_POLL_LIMIT = 90

/**
 * Export formats for one project, with the reason each unavailable one cannot run.
 *
 * The sheet reads the renderer from the gateway status and the project's MP4 files from its export
 * manifest, then starts one export at a time and follows its job. A finished export is an asset in
 * Library, so the sheet says which file landed there and offers to open it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ExportSheet(projectId: String, nav: NavHostController, onDismiss: () -> Unit) {
    val api = rememberGatewayApi()
    val statusLoad = rememberOdLoad(projectId) { client -> client.status() }
    val manifestLoad = rememberOdLoad(projectId) { client ->
        client.odGet(OdPaths.projectExportManifest(projectId)) as? JsonObject
    }
    val scope = rememberCoroutineScope()

    var exportingFormat by rememberSaveable { mutableStateOf<String?>(null) }
    var jobId by rememberSaveable { mutableStateOf<String?>(null) }
    var failure by rememberSaveable { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }

    val renderer = statusLoad.value?.openDesign?.renderer
    val manifest = manifestLoad.value?.let(::OdExportManifest)
    val ready = statusLoad.value != null && manifestLoad.value != null
    val options = if (ready) exportOptions(renderer, manifest?.mp4Files.orEmpty()) else emptyList()
    val running = exportingFormat != null && failure == null && job?.isTerminal != true
    val currentLabel = options.firstOrNull { it.format == exportingFormat }?.label
        ?: exportingFormat?.uppercase()

    LaunchedEffect(api, jobId) {
        val client = api ?: return@LaunchedEffect
        val id = jobId ?: return@LaunchedEffect
        repeat(EXPORT_POLL_LIMIT) { attempt ->
            if (attempt > 0) delay(1_000)
            val current = try {
                client.job(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                failure = describe(e)
                return@LaunchedEffect
            }
            job = current
            if (current.isTerminal) return@LaunchedEffect
        }
        failure = "This export is taking longer than expected. It may still finish; check Library " +
            "in a moment."
    }

    fun start(format: String) {
        val client = api ?: return
        if (running) return
        failure = null
        job = null
        jobId = null
        exportingFormat = format
        scope.launch {
            try {
                val started = client.odExport(projectId, OdExportRequest(format))
                job = started
                jobId = started.id
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                failure = describe(e)
                jobId = null
            }
        }
    }

    fun reset() {
        exportingFormat = null
        jobId = null
        job = null
        failure = null
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = OpdSpacing.lg)
                .padding(bottom = OpdSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        ) {
            Text(
                text = "Export project",
                style = MaterialTheme.typography.headlineSmall,
            )
            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
            ) {
                Text(
                    text = "A finished export is saved to Library as a file, ready to open or share.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                val optionsError = statusLoad.error ?: manifestLoad.error
                when {
                    api == null -> Text(
                        text = "Pair this device with a gateway to export a project.",
                        style = MaterialTheme.typography.bodyMedium,
                    )

                    optionsError != null && options.isEmpty() -> ErrorState(
                        title = "Export options did not load",
                        message = optionsError,
                        onRetry = {
                            statusLoad.reload()
                            manifestLoad.reload()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )

                    options.isEmpty() -> SkeletonCardList(count = 3)

                    else -> {
                        options.forEachIndexed { index, option ->
                            if (index > 0) HorizontalDivider()
                            ExportOptionRow(
                                option = option,
                                enabled = !running,
                                onChoose = { start(option.format) },
                            )
                        }
                    }
                }

                if (exportingFormat != null) {
                    HorizontalDivider()
                    Text(
                        text = "$currentLabel export",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    val currentJob = job
                    when {
                        failure != null -> Text(
                            text = failure.orEmpty(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )

                        currentJob != null -> JobProgressCard(job = currentJob)
                        else -> Row(
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                        ) {
                            LinearProgressIndicator(
                                modifier = Modifier
                                    .weight(1f)
                                    .semantics { contentDescription = "Starting the export" },
                            )
                            Text(
                                text = "Starting…",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    if (currentJob != null && currentJob.status == JobStatus.SUCCEEDED) {
                        ExportResult(
                            job = currentJob,
                            nav = nav,
                            onDismiss = onDismiss,
                        )
                    }

                    if (currentJob != null &&
                        (currentJob.status == JobStatus.FAILED || currentJob.status == JobStatus.CANCELED)
                    ) {
                        Text(
                            text = currentJob.error?.message?.takeIf { it.isNotBlank() }
                                ?: if (currentJob.status == JobStatus.CANCELED) {
                                    "The export was canceled."
                                } else {
                                    "The export did not finish."
                                },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }

                    if (failure != null || currentJob?.isTerminal == true) {
                        TextButton(
                            onClick = { reset() },
                            modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                        ) {
                            Text("Choose another format")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ExportOptionRow(
    option: ExportOption,
    enabled: Boolean,
    onChoose: () -> Unit,
) {
    val clickable = option.isAvailable && enabled
    val modifier = if (clickable) {
        Modifier
            .fillMaxWidth()
            .heightIn(min = OpdSpacing.touchTarget)
            .clickable(role = Role.Button, onClick = onChoose)
            .padding(vertical = OpdSpacing.sm)
    } else {
        Modifier
            .fillMaxWidth()
            .heightIn(min = OpdSpacing.touchTarget)
            .padding(vertical = OpdSpacing.sm)
    }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
        Text(
            text = option.label,
            style = MaterialTheme.typography.bodyLarge,
            color = if (option.isAvailable) {
                MaterialTheme.colorScheme.onSurface
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
        val reason = option.reason
        if (reason != null) {
            Text(
                text = reason,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Text(
                text = if (enabled) "Ready to export" else "Another export is running",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun ExportResult(job: Job, nav: NavHostController, onDismiss: () -> Unit) {
    val fileName = job.result?.string("fileName")
    val bytes = job.result?.long("bytes")
    Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
        Text(
            text = "Saved to Library",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
        )
        Text(
            text = exportSummary(fileName, bytes),
            style = MaterialTheme.typography.bodyMedium,
        )
        if (job.assetIds.isNotEmpty()) {
            Text(
                text = if (job.assetIds.size == 1) {
                    "The file is now an asset in Library."
                } else {
                    "${job.assetIds.size} files are now assets in Library."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Button(
            onClick = {
                onDismiss()
                nav.navigate(LibraryRoute())
            },
            modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
        ) {
            Text("Open Library")
        }
    }
}
