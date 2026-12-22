package com.opdapk.core.designsystem.components

import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import com.opdapk.core.designsystem.theme.OpdSpacing

/**
 * One text tab in a primary tab row. Material gives an unselected tab the selected colour unless
 * the caller says otherwise, and no theme colour changes that, so the quiet colour is set here.
 */
@Composable
fun OpdTab(
    selected: Boolean,
    onClick: () -> Unit,
    label: String,
    modifier: Modifier = Modifier,
) {
    Tab(
        selected = selected,
        onClick = onClick,
        modifier = modifier.heightIn(min = OpdSpacing.touchTarget),
        selectedContentColor = MaterialTheme.colorScheme.primary,
        unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        text = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
    )
}
