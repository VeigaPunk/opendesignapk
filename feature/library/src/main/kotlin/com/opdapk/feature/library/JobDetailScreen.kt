package com.opdapk.feature.library

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable

/** One job: status, progress, input, result, error, cancel and a retry where it is safe. */
@Composable
internal fun JobDetailScreen(
    vm: LibraryViewModel,
    jobId: String,
    onBack: () -> Unit,
    onOpenAsset: (String) -> Unit,
) {
    Text("Job")
}
