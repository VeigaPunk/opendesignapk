package com.opdapk.feature.studio.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.components.AssetThumbnail
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.components.FileNameText
import com.opdapk.core.designsystem.components.connectionText
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.Asset

/**
 * Picks library images for a reference list or a cover background.
 *
 * Only images the gateway already holds are offered, each with its own name and selection state, so
 * the sheet never invents an asset. [multiSelect] false makes a tap choose and close.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AssetPickerSheet(
    title: String,
    assets: List<Asset>,
    selectedIds: Set<String>,
    multiSelect: Boolean,
    thumbnailUrl: (String) -> String?,
    headers: Map<String, String>,
    onToggle: (String) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = OpdSpacing.lg)
                .padding(bottom = OpdSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                )
                if (selectedIds.isNotEmpty()) {
                    TextButton(
                        onClick = onClear,
                        modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                    ) {
                        Text("Clear")
                    }
                }
            }

            if (assets.isEmpty()) {
                EmptyState(
                    title = "No images yet",
                    message = connectionText(
                        gateway = "Images the gateway holds appear here. Generate one first, or upload " +
                            "one from Library.",
                        standalone = "Your images appear here. Generate one first, or add one from Library.",
                    ),
                )
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 104.dp),
                    horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                    modifier = Modifier.heightIn(max = 480.dp),
                ) {
                    items(assets, key = { it.id }) { asset ->
                        val isChosen = asset.id in selectedIds
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(1f)
                                .clip(MaterialTheme.shapes.medium)
                                .clickable(role = if (multiSelect) Role.Checkbox else Role.RadioButton) {
                                    onToggle(asset.id)
                                    if (!multiSelect) onDismiss()
                                }
                                .semantics(mergeDescendants = true) {
                                    selected = isChosen
                                    contentDescription = asset.name.ifBlank { "Image" }
                                },
                        ) {
                            AssetThumbnail(
                                model = thumbnailUrl(asset.id),
                                kind = asset.kind,
                                headers = headers,
                                contentDescription = null,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Icon(
                                imageVector = if (isChosen) {
                                    Icons.Outlined.CheckCircle
                                } else {
                                    Icons.Outlined.RadioButtonUnchecked
                                },
                                contentDescription = null,
                                tint = if (isChosen) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.surface
                                },
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(OpdSpacing.xs)
                                    .clearAndSetSemantics { },
                            )
                            // The name sits on a dark band, so it stays readable over any image and
                            // is never clipped: it is shortened in the middle, extension kept.
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .background(
                                        Brush.verticalGradient(
                                            listOf(Color.Transparent, Color.Black.copy(alpha = 0.72f)),
                                        ),
                                    )
                                    .padding(horizontal = OpdSpacing.xs, vertical = OpdSpacing.xs),
                            ) {
                                FileNameText(
                                    name = asset.name.ifBlank { "Image" },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White,
                                    modifier = Modifier.clearAndSetSemantics { },
                                )
                            }
                        }
                    }
                }
            }

            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text("Done")
            }
        }
    }
}
