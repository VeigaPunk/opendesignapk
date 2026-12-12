package com.opdapk.core.designsystem.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardColors
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.Job
import com.opdapk.core.model.JobKinds
import com.opdapk.core.model.JobStatus
import kotlin.math.roundToInt

/**
 * A job card for every pipeline stage: kind, status, progress, phase, failure text and the number of
 * assets the job produced. The whole card is a single TalkBack node whose state description reads
 * the same information as one sentence; tapping it is optional.
 *
 * The card grows with its content (`heightIn(min = 96.dp)`), so a long failure message and font
 * scale 2.0 never clip the layout.
 *
 * Progress (bar, percentage, phase) is shown only while the job can still move. A settled job
 * shows none, so a "Done" chip is never followed by a bar at 95% and a phase that is already over.
 */
@Composable
fun JobProgressCard(
    job: Job,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val cardModifier = modifier
        .fillMaxWidth()
        .heightIn(min = 96.dp)
        .semantics(mergeDescendants = true) { stateDescription = jobStateDescription(job) }
    val colors = jobCardColors()
    val border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    if (onClick != null) {
        Card(
            onClick = onClick,
            modifier = cardModifier,
            shape = MaterialTheme.shapes.medium,
            colors = colors,
            border = border,
        ) {
            JobCardContent(job)
        }
    } else {
        Card(
            modifier = cardModifier,
            shape = MaterialTheme.shapes.medium,
            colors = colors,
            border = border,
        ) {
            JobCardContent(job)
        }
    }
}

@Composable
private fun JobCardContent(job: Job) {
    // The gateway reports no progress for a settled job. A row cached before it settled must not
    // show a bar and a phase that contradict the status chip.
    val progress = job.progress.takeUnless { job.status.isTerminal }
    val fraction = progress?.clamped
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(OpdSpacing.lg),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = JobKinds.label(job.kind),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(OpdSpacing.sm))
            StatusChip(job.status)
        }

        if (job.status.isActive || fraction != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (fraction != null) {
                    LinearProgressIndicator(
                        progress = { fraction.toFloat() },
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "${(fraction * 100).roundToInt()}%",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = OpdSpacing.sm),
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.weight(1f))
                }
            }
        }

        val phase = progress?.phase?.takeIf { it.isNotBlank() }
        if (phase != null) {
            Text(
                text = phase,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (job.status == JobStatus.FAILED) {
            job.error?.message?.takeIf { it.isNotBlank() }?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }

        if (job.assetIds.isNotEmpty()) {
            Text(
                text = assetCountLabel(job.assetIds.size),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun StatusChip(status: JobStatus) {
    val (container, content) = statusColors(status)
    Surface(
        color = container,
        contentColor = content,
        shape = CircleShape,
    ) {
        Text(
            text = statusLabel(status),
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = OpdSpacing.sm, vertical = OpdSpacing.xs),
        )
    }
}

@Composable
private fun jobCardColors(): CardColors = CardDefaults.cardColors(
    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    contentColor = MaterialTheme.colorScheme.onSurface,
)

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

private fun jobStateDescription(job: Job): String = buildList {
    add(JobKinds.label(job.kind))
    add(statusLabel(job.status))
    job.progress.takeUnless { job.status.isTerminal }?.let { progress ->
        progress.clamped?.let { fraction -> add("${(fraction * 100).roundToInt()}% complete") }
        progress.phase.takeIf { it.isNotBlank() }?.let(::add)
    }
    if (job.assetIds.isNotEmpty()) add(assetCountLabel(job.assetIds.size))
    if (job.status == JobStatus.FAILED) {
        job.error?.message?.takeIf { it.isNotBlank() }?.let(::add)
    }
}.joinToString(". ")

private fun assetCountLabel(count: Int): String = if (count == 1) "1 asset" else "$count assets"
