package com.opdapk.core.designsystem.components

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector

/**
 * Empty library/collection state. The icon is optional, and the action appears only when both a
 * label and a handler are supplied, so a caller cannot ship a dead button.
 */
@Composable
fun EmptyState(
    title: String,
    message: String?,
    icon: ImageVector? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    StateMessage(
        title = title,
        message = message,
        icon = icon,
        iconContainer = MaterialTheme.colorScheme.secondaryContainer,
        iconColor = MaterialTheme.colorScheme.onSecondaryContainer,
        actionLabel = actionLabel,
        onAction = onAction,
        modifier = modifier,
    )
}
