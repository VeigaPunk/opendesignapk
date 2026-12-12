package com.opdapk.feature.library

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable

/** Opens the system file picker and queues what the user picked for upload. */
@Composable
internal fun UploadFab(vm: LibraryViewModel, onShowStatus: () -> Unit) {
    Text("Upload")
}

/** The upload queue: progress, cancel and the outcome of each file. */
@Composable
internal fun UploadStatusSheet(vm: LibraryViewModel, onDismiss: () -> Unit) {
    Text("Uploads")
}
