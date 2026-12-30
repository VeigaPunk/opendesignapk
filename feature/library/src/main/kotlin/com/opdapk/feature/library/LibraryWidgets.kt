package com.opdapk.feature.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.theme.OpdSpacing

/**
 * A label and its value on two lines, so a long value (a digest, a path) wraps instead of being
 * cut. The pair is one TalkBack node reading "label: value".
 */
@Composable
internal fun FactRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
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
        Text(text = value, style = MaterialTheme.typography.bodyMedium)
    }
}

/** A titled block on a low surface; the title is a heading for screen readers. */
@Composable
internal fun SectionCard(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(OpdSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            content()
        }
    }
}

/**
 * The end of a paged list: a "Show more" button while the gateway has another page, a progress
 * row while one is loading, the failure with a retry, and nothing once the list is complete.
 */
@Composable
internal fun PagingFooter(
    hasMore: Boolean,
    loadingMore: Boolean,
    error: String?,
    loadedCount: Int,
    onLoadMore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!hasMore && error == null) return
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = OpdSpacing.md),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
    ) {
        when {
            loadingMore -> Row(
                modifier = Modifier
                    .heightIn(min = OpdSpacing.touchTarget)
                    .semantics(mergeDescendants = true) { contentDescription = "Loading more" },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
            ) {
                CircularProgressIndicator(modifier = Modifier.width(20.dp))
                Text("Loading more…", style = MaterialTheme.typography.bodyMedium)
            }

            error != null -> {
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                )
                OutlinedButton(
                    onClick = onLoadMore,
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text("Try again")
                }
            }

            else -> OutlinedButton(
                onClick = onLoadMore,
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text("Show more")
            }
        }
        if (hasMore && loadedCount > 0) {
            Text(
                text = "$loadedCount loaded",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** A two-button confirmation; the destructive action is never the one the dialog opens on. */
@Composable
internal fun ConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    destructive: Boolean = false,
    dismissLabel: String = "Cancel",
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.heightIn(min = OpdSpacing.touchTarget)) {
                Text(
                    text = confirmLabel,
                    color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = OpdSpacing.touchTarget)) {
                Text(dismissLabel)
            }
        },
    )
}
