package com.opdapk.feature.library

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AddToDrive
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
 * Opens the system file picker and queues what the user picked for upload. Every upload button
 * shares it, so each of them shows the queue once something was picked.
 */
@Composable
internal fun rememberUploadPicker(vm: LibraryViewModel, onShowStatus: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            vm.enqueueUploads(context, uris)
            onShowStatus()
        }
    }
    return { picker.launch(arrayOf("image/*", "video/*", "audio/*")) }
}

/** The floating upload action. Icon only, so it hides as little of the row under it as it can. */
@Composable
internal fun UploadFab(uploads: List<UploadItem>, onPick: () -> Unit, onFromDrive: () -> Unit) {
    val summary = uploadSummary(uploads)
    var open by remember { mutableStateOf(false) }
    Box {
        FloatingActionButton(
            onClick = { open = true },
            modifier = Modifier.semantics {
                contentDescription = "Add files"
                if (summary != null) stateDescription = summary
            },
        ) {
            Icon(imageVector = Icons.Outlined.UploadFile, contentDescription = null)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("From this phone") }, leadingIcon = { Icon(Icons.Outlined.PhoneAndroid, contentDescription = null) }, onClick = {
                open = false
                onPick()
            })
            DropdownMenuItem(text = { Text("From Google Drive") }, leadingIcon = { Icon(Icons.Outlined.AddToDrive, contentDescription = null) }, onClick = {
                open = false
                onFromDrive()
            })
        }
    }
}

/** What the upload queue still needs the person to know, or null when it is empty or done. */
internal fun uploadSummary(uploads: List<UploadItem>): String? {
    val active = uploads.count { !it.status.isFinished }
    val failed = uploads.count { it.status == UploadStatus.FAILED }
    return listOfNotNull(
        when (active) {
            0 -> null
            1 -> "Uploading 1 file"
            else -> "Uploading $active files"
        },
        if (failed > 0) "$failed failed" else null,
    ).joinToString(", ").takeIf { it.isNotEmpty() }
        ?.let { if (active == 0) "Uploads: $it" else it }
}

/** The way back to the upload queue after its sheet was closed. */
@Composable
internal fun UploadSummaryRow(text: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = "Show uploads", onClick = onClick)
            .heightIn(min = OpdSpacing.touchTarget)
            .padding(horizontal = OpdSpacing.lg),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null)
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
