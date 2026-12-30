package com.opdapk.feature.library

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.opdapk.core.designsystem.components.accountName
import com.opdapk.core.designsystem.components.connectionText
import com.opdapk.core.designsystem.theme.OpdFontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.components.ErrorState
import com.opdapk.core.designsystem.components.JobProgressCard
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.Job
import com.opdapk.core.model.JobKinds
import com.opdapk.core.model.JobStatus
import kotlin.math.roundToInt

/**
 * One job: status, progress, input, result, error, cancel and a retry where it is safe.
 *
 * The Back handler belongs to the navigation graph, so this screen does not add one; its own
 * buttons are drop-in safe because every state change is a view model action.
 */
@Composable
internal fun JobDetailScreen(
    vm: LibraryViewModel,
    jobId: String,
    onBack: () -> Unit,
    onOpenAsset: (String) -> Unit,
) {
    val detail by vm.jobDetail.collectAsStateWithLifecycle()
    val actionBusy by vm.actionBusy.collectAsStateWithLifecycle()
    val assets by vm.assets.collectAsStateWithLifecycle()
    var showCancel by rememberSaveable(jobId) { mutableStateOf(false) }
    var showRetry by rememberSaveable(jobId) { mutableStateOf(false) }

    LaunchedEffect(jobId) {
        val current = vm.jobDetail.value
        val loadingThisJob = current.loading && vm.openJobId.value == jobId
        if (current.job?.id != jobId && !loadingThisJob) vm.openJob(jobId)
    }

    val job = detail.job?.takeIf { it.id == jobId }
    val plan = job?.let { retryPlan(it) }
    val busy = actionBusy || detail.acting
    val assetNames = remember(assets) { assets.associate { it.id to it.name } }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)),
    ) {
        JobDetailTopBar(job = job, onBack = onBack)
        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
            when {
                job != null -> JobDetailContent(
                    job = job,
                    detail = detail,
                    assetNames = assetNames,
                    busy = busy,
                    onOpenAsset = onOpenAsset,
                    onCancel = { showCancel = true },
                    onRetry = { showRetry = true },
                    onRefresh = vm::refreshOpenJob,
                )

                detail.missing -> JobDetailStateFrame {
                    EmptyState(
                        title = "This job is gone",
                        message = "There is no record of it any more.",
                        actionLabel = "Back to jobs",
                        onAction = onBack,
                    )
                }

                detail.error != null -> JobDetailStateFrame {
                    ErrorState(
                        title = "This job did not load",
                        message = detail.error,
                        onRetry = { vm.openJob(jobId) },
                    )
                }

                else -> Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.semantics { contentDescription = "Loading" },
                    )
                }
            }
        }
    }

    if (showCancel && job != null && job.status.isActive) {
        ConfirmDialog(
            title = connectionText("Stop waiting for this job?", "Cancel this job?"),
            message = connectionText(cancelExplanation(job), STANDALONE_CANCEL),
            confirmLabel = connectionText("Stop waiting", "Cancel job"),
            dismissLabel = connectionText("Keep waiting", "Keep running"),
            onConfirm = {
                vm.cancelOpenJob()
                showCancel = false
            },
            onDismiss = { showCancel = false },
        )
    }

    val available = plan as? RetryPlan.Available
    if (showRetry && available != null) {
        ConfirmDialog(
            title = "Send this request again?",
            message = sendAgainMessage(available),
            confirmLabel = "Send again",
            onConfirm = {
                vm.retryOpenJob()
                showRetry = false
            },
            onDismiss = { showRetry = false },
        )
    }
}

/** Back, the kind as a heading, and the live status under it; heights grow with the text. */
@Composable
private fun JobDetailTopBar(job: Job?, onBack: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .padding(horizontal = OpdSpacing.sm, vertical = OpdSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = onBack,
            modifier = Modifier.size(OpdSpacing.touchTarget),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                contentDescription = "Back",
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = OpdSpacing.sm, end = OpdSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = job?.let { JobKinds.label(it.kind) } ?: "Job",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )
            if (job != null) {
                Text(
                    text = job.status.label(),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun JobDetailContent(
    job: Job,
    detail: JobDetailState,
    assetNames: Map<String, String>,
    busy: Boolean,
    onOpenAsset: (String) -> Unit,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onRefresh: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.md),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
    ) {
        JobProgressCard(job = job)

        if (detail.acting) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = "Working" },
            )
        }

        val error = detail.error
        if (error != null) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
            ) {
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(OpdSpacing.md),
                )
            }
        }

        val outcome = detail.outcome
        if (outcome != null) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            ) {
                Text(
                    text = outcome,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(OpdSpacing.md),
                )
            }
        }

        SectionCard("Details") {
            MonoFactRow(label = "Job ID", value = job.id)
            FactRow(label = "Kind", value = JobKinds.label(job.kind))
            FactRow(label = "Status", value = job.status.label())
            accountName(job.account)?.let { FactRow(label = "Account", value = it) }
            FactRow(label = "Created", value = formatTimestamp(job.createdAt) ?: "Not recorded")
            FactRow(label = "Updated", value = formatTimestamp(job.updatedAt) ?: "Not recorded")
            // A settled job has no progress to report; what it last reported is not its state.
            val progress = job.progress.takeUnless { job.status.isTerminal }
            if (progress != null) {
                val phase = progress.phase.takeIf { it.isNotBlank() }
                val percent = progress.clamped?.let { fraction ->
                    "${(fraction * 100).roundToInt()}%"
                }
                FactRow(
                    label = "Progress",
                    value = listOfNotNull(phase, percent).joinToString(" · ")
                        .ifEmpty { "No progress reported yet" },
                )
            }
            job.providerTaskId?.takeIf { it.isNotBlank() }?.let { taskId ->
                MonoFactRow(label = "Provider task ID", value = taskId)
            }
            FactRow(label = "Assets produced", value = job.assetIds.size.toString())
        }

        if (job.assetIds.isNotEmpty()) {
            SectionCard("Result") {
                job.assetIds.forEachIndexed { index, assetId ->
                    val label = resultAssetLabel(assetNames[assetId], index)
                    val description = if (label.startsWith("Open asset ")) label else "Open asset $label"
                    TextButton(
                        onClick = { onOpenAsset(assetId) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = OpdSpacing.touchTarget)
                            .semantics { contentDescription = description },
                        contentPadding = PaddingValues(horizontal = OpdSpacing.sm),
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }

        SectionCard("Request") {
            val request = prettyJson(job.input)
            if (request.isBlank()) {
                Text(
                    text = "No request was stored for this job.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                JsonBlock(request)
            }
        }

        val result = job.result
        if (result != null) {
            SectionCard("Outcome") {
                JsonBlock(prettyJson(result))
            }
        }

        val failure = job.error
        if (job.status == JobStatus.FAILED && failure != null) {
            SectionCard("Why it failed") {
                Text(
                    text = failure.message,
                    style = MaterialTheme.typography.bodyMedium,
                )
                FactRow(
                    label = "Code",
                    value = "${humanLabel(failure.code)} (${failure.code})",
                )
                FactRow(
                    label = "Retryable",
                    value = if (failure.retryable) "Yes" else "No",
                )
                val rows = errorDetailRows(failure.detail)
                if (rows.isEmpty()) {
                    Text(
                        text = "No further detail was recorded.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    rows.forEach { row -> FactRow(label = row.label, value = row.value) }
                }
            }
        }

        if (job.status.isActive) {
            Button(
                onClick = onCancel,
                enabled = !busy,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text(connectionText("Stop waiting for this job", "Cancel job"))
            }
        }

        SectionCard("Send it again") {
            when (val plan = retryPlan(job)) {
                is RetryPlan.Unavailable -> Text(
                    text = plan.reason,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                is RetryPlan.Available -> {
                    Text(
                        text = sendAgainMessage(plan),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(
                        onClick = onRetry,
                        enabled = !busy,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = OpdSpacing.touchTarget),
                    ) {
                        Text("Send this request again")
                    }
                }
            }
        }

        if (job.status.isActive) {
            TextButton(
                onClick = onRefresh,
                enabled = !busy,
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text("Refresh")
            }
        }
    }
}

/** A result link's text: the file's name when it is loaded, otherwise its place in the list. */
internal fun resultAssetLabel(name: String?, index: Int): String =
    name?.takeIf { it.isNotBlank() } ?: "Open asset ${index + 1}"

/** What a successful send-again does, in the same words the confirmation uses. */
private fun sendAgainMessage(plan: RetryPlan.Available): String = when {
    plan.createsAsset ->
        "This starts a new job and stores a new file on the gateway when it succeeds."

    plan.writesToProject ->
        "This starts a new job and uploads the file into the project again."

    else -> "This starts a new job. It does not publish anything."
}

/** A fact whose value is an id or a task handle, kept monospace so it can be compared by eye. */
@Composable
private fun MonoFactRow(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { contentDescription = "$label: $value" },
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontFamily = OpdFontFamily,
        )
    }
}

/** A JSON body the user can pan in both directions instead of a clipped block. */
@Composable
private fun JsonBlock(text: String, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(max = 320.dp)
            .horizontalScroll(rememberScrollState())
            .verticalScroll(rememberScrollState()),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = OpdFontFamily,
            softWrap = false,
        )
    }
}

/** A scrollable frame for the gone and failed states, so they never clip at large font scales. */
@Composable
private fun JobDetailStateFrame(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        content()
    }
}
