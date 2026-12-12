package com.opdapk.feature.pipeline

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.components.JobProgressCard
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.Job
import com.opdapk.core.model.JobStatus
import com.opdapk.core.model.array
import com.opdapk.core.model.string
import kotlinx.serialization.json.JsonPrimitive

/**
 * One step of the flow: its job while it runs, its readable result when it settles, and the checks
 * a failure carries. The headline is the only sentence that says what happened; nothing here turns
 * a 2xx into "published".
 */
@Composable
internal fun StepCard(
    title: String,
    state: StepState,
    outcome: StepOutcome?,
    actionLabel: String,
    actionEnabled: Boolean,
    onAction: () -> Unit,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
    extra: @Composable (() -> Unit)? = null,
) {
    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(OpdSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )

            extra?.invoke()

            state.job?.let { job ->
                JobProgressCard(job = job)
            }

            state.message?.takeIf { state.job == null }?.let { message ->
                MessageRow(
                    text = message,
                    tone = if (state.failed) Tone.ERROR else Tone.INFO,
                )
            }

            outcome?.let { OutcomeView(it) }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
            ) {
                Button(
                    onClick = onAction,
                    enabled = actionEnabled && !state.isActive,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text(actionLabel)
                }
                if (secondaryLabel != null && onSecondary != null) {
                    OutlinedButton(
                        onClick = onSecondary,
                        enabled = !state.isActive,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = OpdSpacing.touchTarget),
                    ) {
                        Text(secondaryLabel)
                    }
                }
            }
        }
    }
}

internal enum class Tone { INFO, OK, ERROR }

@Composable
internal fun MessageRow(text: String, tone: Tone) {
    val color = when (tone) {
        Tone.INFO -> MaterialTheme.colorScheme.onSurfaceVariant
        Tone.OK -> MaterialTheme.colorScheme.primary
        Tone.ERROR -> MaterialTheme.colorScheme.error
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
    ) {
        Icon(
            imageVector = when (tone) {
                Tone.INFO -> Icons.Outlined.Info
                Tone.OK -> Icons.Outlined.CheckCircle
                Tone.ERROR -> Icons.Outlined.ErrorOutline
            },
            contentDescription = null,
            tint = color,
            modifier = Modifier.padding(top = 2.dp),
        )
        Text(text = text, style = MaterialTheme.typography.bodyMedium, color = color)
    }
}

/** The readable result of a settled step. */
@Composable
internal fun OutcomeView(outcome: StepOutcome) {
    Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.md)) {
        MessageRow(
            text = outcome.headline,
            tone = when {
                outcome.failed -> Tone.ERROR
                outcome.failedChecks.isNotEmpty() -> Tone.ERROR
                else -> Tone.OK
            },
        )
        outcome.groups.forEach { group ->
            ResultGroupView(group)
        }
        outcome.notes.forEach { note ->
            Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
                Text(
                    text = note.title,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                note.lines.forEach { line ->
                    Text(
                        text = line,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }
        if (outcome.failedChecks.isNotEmpty()) {
            ChecksTable(outcome.failedChecks, title = "Checks that failed")
        }
    }
}

@Composable
internal fun ResultGroupView(group: ResultGroup) {
    Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
        Text(
            text = group.title,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        group.rows.forEach { row ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 32.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Text(
                    text = row.label,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(0.38f),
                )
                Spacer(Modifier.width(OpdSpacing.sm))
                // A long value (a container list, a check detail) wraps instead of being cut at the
                // card edge; at font scale 2.0 a clipped value is unreadable.
                Text(
                    text = row.value,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (row.warning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    softWrap = true,
                    modifier = Modifier.weight(0.62f),
                )
            }
        }
    }
}

/** The check rows of a render or verification failure, read from `error.detail.checks`. */
@Composable
internal fun ChecksTable(checks: List<CheckRow>, title: String) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(OpdSpacing.md),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        ) {
            Text(title, style = MaterialTheme.typography.labelLarge)
            checks.forEach { check ->
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = PipelineResults.nameInWords(check.name),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = check.detail.ifBlank { "No detail was given." },
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }
    }
}

/** The rows of a failed upload, read from `error.detail.upload`. */
@Composable
internal fun UploadFailureCard(job: Job) {
    val upload = PipelineResults.uploadFailure(job) ?: return
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(OpdSpacing.md),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        ) {
            Text("What the upload surface reported", style = MaterialTheme.typography.labelLarge)
            listOfNotNull(
                upload.string("code")?.let { "Code: $it" },
                upload.string("reason")?.let { "Reason: $it" },
                upload.string("hint")?.let { "Hint: $it" },
                upload.string("see")?.let { "See: $it" },
            ).forEach { line ->
                Text(line, style = MaterialTheme.typography.bodySmall)
            }
            val docs = upload.array("upstream_docs")
                ?.mapNotNull { (it as? JsonPrimitive)?.content }
                .orEmpty()
            docs.forEach { doc ->
                ExternalLink(text = "Upstream documentation", url = doc)
            }
        }
    }
}

internal fun Job.isFailed(): Boolean = status == JobStatus.FAILED
