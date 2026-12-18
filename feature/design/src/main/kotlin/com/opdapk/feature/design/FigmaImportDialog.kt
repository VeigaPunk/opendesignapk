@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.opdapk.feature.design

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.network.GatewayApi
import com.opdapk.core.network.UriUploadSource
import com.opdapk.core.network.odImportFigma
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val FIGMA_PICKER_TYPES = arrayOf("*/*", "application/octet-stream")

private sealed interface FigmaImportUi {
    data object Idle : FigmaImportUi
    data class Uploading(val fileName: String) : FigmaImportUi
    data class Done(val result: OdFigmaImport) : FigmaImportUi
    data class Failed(val message: String) : FigmaImportUi
}

/**
 * Offline `.fig` import: the picked file and optional notes travel as multipart to the daemon,
 * which decodes the archive in process and writes its snapshot under the project's `figma/`
 * directory. The dialog reports the inventory summary and any warnings, and never claims success
 * when the daemon could not decode the file.
 */
@Composable
internal fun FigmaImportDialog(
    api: GatewayApi?,
    projectId: String,
    onDismiss: () -> Unit,
    onImported: () -> Unit,
    onOpenFiles: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<FigmaImportUi>(FigmaImportUi.Idle) }
    var notes by rememberSaveable { mutableStateOf("") }

    fun start(uri: android.net.Uri) {
        val client = api
        if (client == null) {
            state = FigmaImportUi.Failed("This phone is not paired with a gateway.")
            return
        }
        val source = UriUploadSource.from(context, uri, fallbackName = "figma-import.fig")
        state = FigmaImportUi.Uploading(source.fileName)
        scope.launch {
            try {
                val answer = client.odImportFigma(projectId, source, notes = notes.trim().takeIf { it.isNotEmpty() })
                val result = answer.figmaImport()
                if (result.inventory == null && result.files.isEmpty()) {
                    state = FigmaImportUi.Failed("The gateway accepted the file but did not return an inventory.")
                } else {
                    state = FigmaImportUi.Done(result)
                    onImported()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                state = FigmaImportUi.Failed(describe(e))
            }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) start(uri)
    }

    AlertDialog(
        onDismissRequest = { if (state !is FigmaImportUi.Uploading) onDismiss() },
        title = { Text("Import Figma file") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
            ) {
                when (val current = state) {
                    is FigmaImportUi.Idle -> {
                        Text(
                            "Choose a .fig file. It is decoded on the computer running the design service " +
                                "and written into this project's figma folder — no Figma account or network " +
                                "is needed.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        OutlinedTextField(
                            value = notes,
                            onValueChange = { notes = it.take(1000) },
                            label = { Text("Notes (optional)") },
                            enabled = api != null,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (api == null) {
                            Text(
                                "Pair this phone with a gateway before importing.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }

                    is FigmaImportUi.Uploading -> {
                        Text("Importing ${current.fileName}…")
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }

                    is FigmaImportUi.Done -> {
                        val result = current.result
                        val inventory = result.inventory
                        Text(
                            text = result.label?.let { "Imported \"$it\"" } ?: "Figma file imported",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        if (inventory != null) {
                            Text(
                                text = inventory.summary,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            if (!inventory.decoded) {
                                Text(
                                    "Part of the archive could not be decoded; the snapshot may be incomplete.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                            if (inventory.warnings.isNotEmpty()) {
                                inventory.warnings.take(5).forEach { warning ->
                                    Text(
                                        text = "• $warning",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (inventory.warnings.size > 5) {
                                    Text(
                                        text = "… and ${inventory.warnings.size - 5} more warnings",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        val snapshot = result.snapshotDir
                        val fileCount = result.files.size
                        if (snapshot != null || fileCount > 0) {
                            Text(
                                text = listOfNotNull(
                                    snapshot?.let { "Folder: $it" },
                                    if (fileCount > 0) "$fileCount file" + if (fileCount == 1) "" else "s" else null,
                                ).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        result.suggestedPrompt?.let { prompt ->
                            Text(
                                text = prompt,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 4,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    is FigmaImportUi.Failed -> Text(
                        text = current.message,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        },
        confirmButton = {
            when (state) {
                is FigmaImportUi.Done -> FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                ) {
                    Button(
                        onClick = {
                            onDismiss()
                            onOpenFiles()
                        },
                        modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                    ) {
                        Text("Open files")
                    }
                }

                is FigmaImportUi.Uploading -> TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text("Cancel")
                }

                is FigmaImportUi.Idle, is FigmaImportUi.Failed -> Button(
                    onClick = { picker.launch(FIGMA_PICKER_TYPES) },
                    enabled = api != null,
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text(if (state is FigmaImportUi.Failed) "Choose another" else "Choose .fig file")
                }
            }
        },
        dismissButton = {
            when (state) {
                is FigmaImportUi.Uploading -> Unit
                else -> TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text("Close")
                }
            }
        },
    )
}

