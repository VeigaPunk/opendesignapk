package com.opdapk.feature.library

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.opdapk.core.model.Asset

/** Where an asset goes next: Studio reference, Pipeline, a Design project or a cover. */
@Composable
internal fun AssetActionsSheet(
    vm: LibraryViewModel,
    asset: Asset,
    onDismiss: () -> Unit,
    onUseAsReference: (String) -> Unit,
    onSendToPipeline: (String) -> Unit,
) {
    Text("Actions")
}
