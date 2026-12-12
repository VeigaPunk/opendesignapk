package com.opdapk.feature.library

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable

/** Every job the gateway ran, with kind and status filters and live updates. */
@Composable
internal fun LibraryJobsScreen(vm: LibraryViewModel, onOpenJob: (String) -> Unit) {
    Text("Jobs")
}
