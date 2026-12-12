package com.opdapk.feature.library

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.opdapk.core.model.Asset

/** One asset: preview or player, facts, provenance, download, delete and the actions menu. */
@Composable
internal fun AssetDetailScreen(
    vm: LibraryViewModel,
    assetId: String,
    onBack: () -> Unit,
    onOpenActions: (Asset) -> Unit,
) {
    Text("Asset")
}
