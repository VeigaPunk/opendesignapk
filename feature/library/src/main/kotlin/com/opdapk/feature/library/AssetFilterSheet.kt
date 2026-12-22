package com.opdapk.feature.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.AssetKind
import com.opdapk.core.model.AssetOrigin

/**
 * The three asset filters. A tap applies at once, so the list behind the sheet is already the
 * answer when the sheet closes. The chips wrap instead of scrolling, so every choice is on screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AssetFilterSheet(
    query: AssetQuery,
    onKind: (AssetKind?) -> Unit,
    onOrigin: (AssetOrigin?) -> Unit,
    onSynthetic: (SyntheticFilter) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = OpdSpacing.lg)
                .padding(bottom = OpdSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.lg),
        ) {
            Row(
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Filters",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier
                        .weight(1f)
                        .semantics { heading() },
                )
                if (query.serverFiltersActive) {
                    TextButton(
                        onClick = onClear,
                        modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                    ) {
                        Text("Clear")
                    }
                }
            }
            FilterGroup(
                title = "Kind",
                options = listOf<AssetKind?>(null) + filterKinds,
                selected = query.kind,
                label = { it?.displayLabel ?: "Any" },
                onSelect = onKind,
            )
            FilterGroup(
                title = "Came from",
                options = listOf<AssetOrigin?>(null) + FILTER_ORIGINS,
                selected = query.origin,
                label = { it?.filterLabel ?: "Anywhere" },
                onSelect = onOrigin,
            )
            FilterGroup(
                title = "AI content",
                options = SyntheticFilter.entries,
                selected = query.synthetic,
                label = { it.label },
                onSelect = onSynthetic,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> FilterGroup(
    title: String,
    options: List<T>,
    selected: T,
    label: (T) -> String,
    onSelect: (T) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { heading() },
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
            options.forEach { option ->
                FilterChip(
                    selected = option == selected,
                    onClick = { onSelect(option) },
                    label = { Text(label(option)) },
                )
            }
        }
    }
}
