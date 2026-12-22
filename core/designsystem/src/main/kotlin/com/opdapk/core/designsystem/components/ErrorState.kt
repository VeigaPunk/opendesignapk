package com.opdapk.core.designsystem.components

import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Tune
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
 *
 * It takes the height it is offered and centres itself there; inside a scroll, where the height is
 * unbounded, it is as tall as its content.
 *
 * [needsSetup] is for something the person still has to set up (no provider account, no pairing).
 * Nothing broke, so it keeps the calm colours of an empty state instead of the failure red.
 */
@Composable
fun ErrorState(
    title: String,
    message: String?,
    onRetry: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    needsSetup: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    StateMessage(
        title = title,
        message = message,
        icon = if (needsSetup) Icons.Outlined.Tune else Icons.Outlined.ErrorOutline,
        iconContainer = if (needsSetup) scheme.secondaryContainer else scheme.errorContainer,
        iconColor = if (needsSetup) scheme.onSecondaryContainer else scheme.onErrorContainer,
        actionLabel = if (needsSetup) "Check again" else "Try again",
        onAction = onRetry,
        modifier = modifier
            .fillMaxHeight()
            .semantics { liveRegion = LiveRegionMode.Polite },
    )
}
