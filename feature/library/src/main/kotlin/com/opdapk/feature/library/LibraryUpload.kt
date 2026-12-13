package com.opdapk.feature.library

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.components.FileNameText
import com.opdapk.core.designsystem.theme.OpdSpacing

/**
 * Opens the system file picker and queues what the user picked for upload.
 *
 * The unfinished count is spoken as the button's state rather than drawn as a number, so it can
 * never clip at a large font scale and is still announced by TalkBack.
 */
@Composable
internal fun UploadFab(vm: LibraryViewModel, onShowStatus: () -> Unit) {
    val uploads by vm.uploads.collectAsStateWithLifecycle()
    val activeCount = uploads.count { !it.status.isFinished }
    val context = LocalContext.current

    val picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            vm.enqueueUploads(context, uris)
            onShowStatus()
        }
    }

    val onClick = { picker.launch(arrayOf("image/*", "video/*", "audio/*")) }
    val semantics = Modifier.semantics {
        contentDescription = "Upload files"
        if (activeCount > 0) {
            stateDescription = if (activeCount == 1) {
                "Uploading 1 file"
            } else {
                "Uploading $activeCount files"
            }
        }
    }
    // The wide "Upload" label at font scale 2.0 makes the action cover the filter chips it floats
    // over. A small icon-only action keeps the same touch target and spoken name without the label.
    if (LocalDensity.current.fontScale > 1.3f) {
        SmallFloatingActionButton(
            onClick = onClick,
            modifier = semantics,
        ) {
            Icon(imageVector = Icons.Outlined.UploadFile, contentDescription = null)
        }
    } else {
        ExtendedFloatingActionButton(
            onClick = onClick,
            icon = { Icon(imageVector = Icons.Outlined.UploadFile, contentDescription = null) },
            text = { Text("Upload") },
            modifier = semantics,
        )
    }
}

/** The upload queue: progress, cancel and the outcome of each file. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun UploadStatusSheet(vm: LibraryViewModel, onDismiss: () -> Unit) {
    val uploads by vm.uploads.collectAsStateWithLifecycle()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val containerHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    val listMaxHeight = (containerHeight * 0.55f).coerceAtMost(460.dp)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        // The sheet content below applies the navigation-bar inset itself, once.
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
                .padding(horizontal = OpdSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Uploads",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier
                        .weight(1f)
                        .semantics { heading() },
                )
                if (uploads.any { it.status.isFinished }) {
                    TextButton(
                        onClick = vm::clearFinishedUploads,
                        modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                    ) {
                        Text("Clear finished")
                    }
                }
            }

            if (uploads.isEmpty()) {
                EmptyState(
                    title = "No uploads",
                    message = "Files you upload appear here while they are sent and after they finish.",
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = listMaxHeight),
                    contentPadding = PaddingValues(bottom = OpdSpacing.xl),
                    verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
                ) {
                    items(items = uploads, key = { item -> item.id }) { item ->
                        UploadRow(
                            item = item,
                            onCancel = { vm.cancelUpload(item.id) },
                            onOpen = { assetId ->
                                vm.openAsset(assetId)
                                onDismiss()
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun UploadRow(
    item: UploadItem,
    onCancel: () -> Unit,
    onOpen: (String) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        verticalAlignment = Alignment.Top,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        ) {
            FileNameText(
                name = item.fileName,
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                text = byteLine(item),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            UploadProgress(item = item)
            Text(
                text = statusSentence(item),
                style = MaterialTheme.typography.bodySmall,
                color = if (item.status == UploadStatus.FAILED) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }

        when {
            item.status == UploadStatus.QUEUED || item.status == UploadStatus.RUNNING -> TextButton(
                onClick = onCancel,
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text("Cancel")
            }

            item.status == UploadStatus.DONE && item.assetId != null -> TextButton(
                onClick = { onOpen(item.assetId) },
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text("Open")
            }
        }
    }
}

@Composable
private fun UploadProgress(item: UploadItem) {
    val fraction = item.fraction
    when {
        fraction != null -> LinearProgressIndicator(
            progress = { fraction },
            modifier = Modifier.fillMaxWidth(),
        )

        item.status == UploadStatus.RUNNING -> LinearProgressIndicator(
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = "Uploading ${item.fileName}" },
        )
    }
}

private fun byteLine(item: UploadItem): String = when {
    item.totalBytes > 0 -> "${formatBytes(item.bytesSent)} of ${formatBytes(item.totalBytes)}"
    item.bytesSent > 0 -> "${formatBytes(item.bytesSent)} sent"
    else -> "Size unknown"
}

private fun statusSentence(item: UploadItem): String = when (item.status) {
    UploadStatus.QUEUED -> "Waiting to upload"
    UploadStatus.RUNNING -> "Uploading…"
    UploadStatus.DONE -> "Added to the library"
    UploadStatus.FAILED -> item.message ?: "The upload failed."
    UploadStatus.CANCELED -> item.message ?: "Cancelled. Nothing was stored."
}
