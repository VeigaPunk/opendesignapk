package com.opdapk.core.designsystem.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * The studio's one card surface: the same shape, colour and selected look on every screen.
 *
 * With [onClick] the card itself is the button, so the ripple follows the rounded corners and the
 * focus ring and touch target belong to the card. A `clickable` put on a plain card's modifier
 * draws a square ripple past the corners instead.
 */
@Composable
fun OpdCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    selected: Boolean = false,
    border: BorderStroke? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val colors = CardDefaults.cardColors(
        containerColor = if (selected) scheme.secondaryContainer else scheme.surfaceContainerLow,
        contentColor = if (selected) scheme.onSecondaryContainer else scheme.onSurface,
    )
    // The edge says "chosen" where a tint alone would be hard to see next to a picture.
    val edge = border ?: if (selected) BorderStroke(2.dp, scheme.primary) else null
    val width = modifier.fillMaxWidth()
    if (onClick != null) {
        Card(
            onClick = onClick,
            enabled = enabled,
            modifier = width,
            shape = MaterialTheme.shapes.medium,
            colors = colors,
            border = edge,
            content = content,
        )
    } else {
        Card(
            modifier = width,
            shape = MaterialTheme.shapes.medium,
            colors = colors,
            border = edge,
            content = content,
        )
    }
}
