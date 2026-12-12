package com.opdapk.feature.library

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable

/** The asset list: grid or rows, filters, search, order, paging and the upload action. */
@Composable
internal fun LibraryAssetsScreen(
    vm: LibraryViewModel,
    onOpenAsset: (String) -> Unit,
    uploadFab: @Composable () -> Unit,
) {
    Text("Assets")
}
