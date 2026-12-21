package com.opdapk.core.designsystem.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics

/**
 * Full-region failure state: one icon, a short title, an optional explanation and an optional retry
 * action. A failure that replaces a loading list is announced, because nothing the reader touched
 * tells them the list is not coming.
 */
@Composable
fun ErrorState(
    title: String,
    message: String?,
    onRetry: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    StateMessage(
        title = title,
        message = message,
        icon = Icons.Outlined.ErrorOutline,
        iconContainer = MaterialTheme.colorScheme.errorContainer,
        iconColor = MaterialTheme.colorScheme.onErrorContainer,
        actionLabel = "Try again",
        onAction = onRetry,
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}
