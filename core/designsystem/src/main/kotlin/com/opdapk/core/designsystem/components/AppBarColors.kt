package com.opdapk.core.designsystem.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TopAppBarColors
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue

/**
 * A top bar's colours: flat while the content is at its top, one step raised while content is under
 * the bar. [scrolled] comes from the list's own position (`canScrollBackward`). Material's pinned
 * scroll behaviour adds up drag distances instead, so it starts at zero on a restored list.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun opdTopBarColors(scrolled: Boolean): TopAppBarColors {
    val scheme = MaterialTheme.colorScheme
    val container by animateColorAsState(
        targetValue = if (scrolled) scheme.surfaceContainer else scheme.surface,
        label = "top-bar-container",
    )
    return TopAppBarDefaults.topAppBarColors(containerColor = container)
}
