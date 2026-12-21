package com.opdapk.feature.design

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.opdapk.core.designsystem.components.OpdSwitchRow
import com.opdapk.core.designsystem.theme.OpdSpacing

/** A pill for a status or categorical value; text inside wraps when the font scale is large. */
@Composable
internal fun ServiceBadge(text: String, container: Color, content: Color) {
    Surface(
        color = container,
        contentColor = content,
        shape = RoundedCornerShape(percent = 50),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = OpdSpacing.sm, vertical = OpdSpacing.xs),
        )
    }
}

@Composable
internal fun ServiceChip(text: String) {
    ServiceBadge(
        text = text,
        container = MaterialTheme.colorScheme.surfaceContainerHigh,
        content = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun ServicePositiveBadge(text: String) {
    ServiceBadge(
        text = text,
        container = MaterialTheme.colorScheme.secondaryContainer,
        content = MaterialTheme.colorScheme.onSecondaryContainer,
    )
}

@Composable
internal fun ServiceNeutralBadge(text: String) {
    ServiceBadge(
        text = text,
        container = MaterialTheme.colorScheme.surfaceContainerHighest,
        content = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** A whole-row switch with a 48 dp touch target and labels that wrap at font scale 2.0. */
@Composable
internal fun ServiceSwitchRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) = OpdSwitchRow(
    title = title,
    subtitle = subtitle,
    checked = checked,
    onCheckedChange = onCheckedChange,
    enabled = enabled,
)

/** A section heading for screens that stack cards in one scroll instead of a card per group. */
@Composable
internal fun ServiceSectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        modifier = modifier.semantics { heading() },
    )
}
