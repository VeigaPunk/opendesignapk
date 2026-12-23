package com.opdapk.feature.studio.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import com.opdapk.core.designsystem.components.CostEstimateText
import com.opdapk.core.designsystem.components.LocalStandaloneMode
import com.opdapk.core.designsystem.components.OpdCard
import com.opdapk.core.designsystem.components.connectionText
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.BudgetStatus
import com.opdapk.core.model.CostEstimate
import com.opdapk.feature.studio.state.StudioMessage

/** One titled block of a Studio screen. It grows with its content, so nothing clips at large text. */
@Composable
fun StudioSection(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    OpdCard(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(OpdSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { heading() },
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            content()
        }
    }
}

/** A label/value row that wraps instead of clipping; the pair reads as one line to a screen reader. */
@Composable
fun InfoRow(label: String, value: String, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = OpdSpacing.touchTarget)
            .semantics(mergeDescendants = true) { contentDescription = "$label: $value" },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(OpdSpacing.md))
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f),
        )
    }
}

/** Honest hints: things the app knows and the person should too, which never block an action. */
@Composable
fun NoteList(notes: List<String>, modifier: Modifier = Modifier) {
    if (notes.isEmpty()) return
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
    ) {
        notes.forEach { note ->
            Text(
                text = note,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** A failure the person can read: what happened, what it means, and what can be done about it. */
@Composable
fun StudioMessageCard(
    message: StudioMessage,
    modifier: Modifier = Modifier,
    onDismiss: (() -> Unit)? = null,
    onRetry: (() -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = if (message.needsSetup) scheme.secondaryContainer else scheme.errorContainer,
        contentColor = if (message.needsSetup) scheme.onSecondaryContainer else scheme.onErrorContainer,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(OpdSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        ) {
            Row(verticalAlignment = Alignment.Top) {
                Text(
                    text = message.title,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier
                        .weight(1f)
                        .semantics { heading() },
                )
                if (onDismiss != null) {
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                    ) {
                        Icon(Icons.Outlined.Close, contentDescription = "Dismiss this message")
                    }
                }
            }
            Text(text = message.body, style = MaterialTheme.typography.bodyMedium)
            if (!message.detail.isNullOrBlank() && message.detail != message.body) {
                Text(
                    text = "${connectionText("Gateway", "Open Design")}: ${message.detail}",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (onRetry != null) {
                TextButton(
                    onClick = onRetry,
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text(if (message.needsSetup) "Check again" else "Try again")
                }
            }
        }
    }
}

/** Today's paid allowance. An unknown allowance is said to be unknown, never shown as zero. */
@Composable
fun BudgetLine(budget: BudgetStatus?, modifier: Modifier = Modifier) {
    val allowance = budget?.paidPerDay
    val remaining = budget?.remaining
    val text = when {
        LocalStandaloneMode.current != null -> "Charged to your Open Design account. You see the price before it is sent."
        budget == null -> "Today's paid allowance is unknown."
        allowance == null -> "The gateway publishes no daily allowance."
        remaining == 0 -> "Today's $allowance paid generations are used up."
        else -> "$remaining of $allowance paid generations left today."
    }
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = if (remaining == 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.fillMaxWidth(),
    )
}

/** A model's published price, or an honest "unknown" — a missing estimate never renders as zero. */
@Composable
fun CostLine(estimate: CostEstimate?, modifier: Modifier = Modifier) {
    val amount = CostEstimateText.amount(estimate)
    val text = when {
        amount != null && estimate?.kind == "range" -> "Published range $amount, not a quote."
        amount != null -> "Published price $amount."
        else -> "No published price for this model."
    }
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.fillMaxWidth(),
    )
}

/** A small labelled value, for dense rows such as a model card's roles. */
@Composable
fun TagChip(text: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = OpdSpacing.sm, vertical = OpdSpacing.xs),
        )
    }
}

/**
 * "812 / 1000" once the length starts to matter: always for a short limit, near the end of a long
 * one. A count such as "0 / 20000" under an empty field tells nobody anything.
 */
internal fun counterText(length: Int, limit: Int): String? =
    if (limit <= SHORT_LIMIT || length >= limit * 0.8) "$length / $limit" else null

private const val SHORT_LIMIT = 300

private val Int.dp get() = androidx.compose.ui.unit.Dp(this.toFloat())
