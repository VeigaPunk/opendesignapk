package com.opdapk.core.designsystem.components

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.JobStatus

/** What a status means to the person reading it; the colour follows the meaning, not the screen. */
enum class StatusTone { Neutral, Active, Success, Failure }

/** The words and tones for every status the gateway and the design service report. */
object OpdStatus {

    fun label(status: JobStatus): String = when (status) {
        JobStatus.QUEUED -> "Queued"
        JobStatus.RUNNING -> "Running"
        JobStatus.SUCCEEDED -> "Done"
        JobStatus.FAILED -> "Failed"
        JobStatus.CANCELED -> "Cancelled"
        JobStatus.UNKNOWN -> "Unknown"
    }

    fun tone(status: JobStatus): StatusTone = when (status) {
        JobStatus.QUEUED, JobStatus.RUNNING -> StatusTone.Active
        JobStatus.SUCCEEDED -> StatusTone.Success
        JobStatus.FAILED -> StatusTone.Failure
        JobStatus.CANCELED, JobStatus.UNKNOWN -> StatusTone.Neutral
    }

    /** A design-service status in plain words: `not_started` reads as "Not started". */
    fun label(status: String?): String {
        val raw = status?.trim().orEmpty()
        return when (raw.lowercase()) {
            "" -> ""
            "canceled", "cancelled" -> "Cancelled"
            else -> raw.replace('_', ' ').replaceFirstChar { it.uppercase() }
        }
    }

    /** An unknown status stays neutral, so a new word from the service is never shown as a failure. */
    fun tone(status: String?): StatusTone = when (status?.trim()?.lowercase()) {
        "queued", "running", "starting", "in_progress", "pending" -> StatusTone.Active
        "succeeded", "success", "completed", "done", "ready" -> StatusTone.Success
        "failed", "error" -> StatusTone.Failure
        else -> StatusTone.Neutral
    }

    /** A gateway job phase, said the way a person would say it; an unknown phase is shown as sent. */
    fun phase(phase: String): String = when (phase) {
        "submitting" -> "Sending the request"
        "generating" -> "The model is generating"
        "downloading" -> "Downloading the result"
        "storing", "store" -> "Saving to the gateway"
        "saving" -> "Saving on this phone"
        "compose" -> "Rendering the cover"
        else -> phase
    }
}

/** A small rounded status label; the word always carries the meaning, the colour only repeats it. */
@Composable
fun StatusPill(text: String, tone: StatusTone, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val (container, content) = when (tone) {
        StatusTone.Active -> scheme.secondaryContainer to scheme.onSecondaryContainer
        StatusTone.Success -> scheme.primaryContainer to scheme.onPrimaryContainer
        StatusTone.Failure -> scheme.errorContainer to scheme.onErrorContainer
        StatusTone.Neutral -> scheme.surfaceContainerHighest to scheme.onSurfaceVariant
    }
    Surface(modifier = modifier, color = container, contentColor = content, shape = CircleShape) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = OpdSpacing.sm, vertical = OpdSpacing.xs),
        )
    }
}

@Composable
fun StatusPill(status: JobStatus, modifier: Modifier = Modifier) {
    StatusPill(text = OpdStatus.label(status), tone = OpdStatus.tone(status), modifier = modifier)
}
