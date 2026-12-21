@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.opdapk.feature.design

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import com.opdapk.core.data.LocalAppGraph
import com.opdapk.core.designsystem.components.OpdCard
import com.opdapk.core.designsystem.theme.OpdFontFamily
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.OdEvent
import com.opdapk.core.model.OpdJson
import com.opdapk.core.model.string
import com.opdapk.core.network.OdWorkspaceLimits
import com.opdapk.core.network.UriUploadSource
import com.opdapk.core.network.odProjectEvents
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter
import kotlinx.serialization.json.JsonObject

private enum class FilesTab(val label: String) {
    Files("Files"),
    Versions("Versions"),
}

/** SSE frames that mean the file list may have changed and should be read again. */
private val PROJECT_FILE_EVENTS = setOf(
    "ready",
    "file-changed",
    "project-metadata-changed",
    "conversation-created",
)

/** Whether a project event, going by its frame's name or its payload's `type`, changes the files. */
internal fun OdEvent.changesFiles(): Boolean {
    val type = runCatching {
        (OpdJson.parseToJsonElement(data) as? JsonObject)?.string("type")
    }.getOrNull()
    return listOfNotNull(event, type).any { it in PROJECT_FILE_EVENTS || it.startsWith("critique.") }
}

/**
 * One project's workspace files: browse, open and edit text, upload, create, rename and delete,
 * plus the saved versions of its HTML files with preview and restore. The file list shares the
 * `files:<projectId>` cache with the project detail and media screens, so an edit made here shows
 * there without another full reload, and a live project event refreshes the list quietly.
 */
@Composable
internal fun ProjectFilesScreen(projectId: String, nav: NavHostController) {
    val api = rememberGatewayApi()
    val graph = LocalAppGraph.current
    val viewModel: ProjectFilesViewModel = viewModel(key = "project-files:$projectId") {
        ProjectFilesViewModel(projectId = projectId, api = { graph.gateway.api?.asProjectFilesApi() })
    }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    var tabName by rememberSaveable { mutableStateOf(FilesTab.Files.name) }
    val tab = FilesTab.entries.firstOrNull { it.name == tabName } ?: FilesTab.Files
    var liveToken by remember { mutableIntStateOf(0) }
    val projectLoad = rememberOdCachedLoad("project:$projectId", projectId) { client ->
        client.odProject(projectId).project
    }
    val projectName = projectLoad.value?.name?.takeIf { it.isNotBlank() }
    val filesLoad = rememberOdCachedLoad("files:$projectId", projectId, state.filesRevision, liveToken) { client ->
        client.odGet(OdPaths.projectFiles(projectId))
    }
    val files = remember(filesLoad.value) { filesLoad.value.files() }
    val htmlFiles = remember(files) {
        files.filter { !it.isDirectory && it.isHtml }.map { it.path }.distinct()
    }

    var newFileOpen by rememberSaveable { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<OdFile?>(null) }
    var deleteTarget by remember { mutableStateOf<OdFile?>(null) }
    var discardOpen by remember { mutableStateOf(false) }
    var restoreTarget by remember { mutableStateOf<OdFileVersion?>(null) }

    LaunchedEffect(state.messageId) {
        val message = state.message ?: return@LaunchedEffect
        val id = state.messageId
        snackbar.showSnackbar(message)
        viewModel.messageShown(id)
    }

    LaunchedEffect(state.createSucceeded) {
        if (state.createSucceeded > 0) {
            newFileOpen = false
            viewModel.acknowledgeCreate()
        }
    }

    // Best effort: a gateway that offers project events refreshes the list after a file change. A
    // missing or refused stream is silent here; the manual refresh still works.
    LaunchedEffect(api, projectId) {
        val client = api ?: return@LaunchedEffect
        try {
            // Only file events restart the wait, so a stream that also carries progress and
            // keep-alive events cannot postpone the refresh for ever.
            client.odProjectEvents(projectId).filter { it.changesFiles() }.collectLatest {
                delay(400)
                liveToken++
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // Live refresh is a convenience; the files screen remains usable without it.
        }
    }

    val uploadPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            val sources = uris.take(OdWorkspaceLimits.MAX_UPLOAD_FILES).map { uri ->
                UriUploadSource.from(context, uri)
            }
            viewModel.uploadFiles(sources)
        }
    }

    val openFile = state.file
    val onBack: () -> Unit = {
        val file = state.file
        if (file != null) {
            if (file.dirty) {
                discardOpen = true
            } else {
                viewModel.closeOpenFile()
            }
        } else {
            nav.popBackStack()
        }
    }

    DesignScaffold(
        title = projectName?.let { "Files · $it" } ?: "Files",
        onBack = onBack,
        snackbar = snackbar,
        actions = {
            IconButton(
                onClick = { filesLoad.reload() },
                enabled = api != null,
                modifier = Modifier.size(OpdSpacing.touchTarget),
            ) {
                Icon(Icons.Outlined.Refresh, contentDescription = "Reload files")
            }
        },
    ) { modifier ->
        if (api == null) {
            UnpairedState(modifier)
            return@DesignScaffold
        }
        if (openFile != null) {
            FileEditorPane(
                file = openFile,
                onTextChange = viewModel::updateDraft,
                onSave = viewModel::saveOpenFile,
                onRetry = { viewModel.openFile(openFile.path, force = true) },
                onClose = onBack,
                modifier = modifier,
            )
        } else {
            Column(modifier = modifier.fillMaxSize()) {
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.xs),
                    horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
                ) {
                    FilesTab.entries.forEach { item ->
                        FilterChip(
                            selected = tab == item,
                            onClick = { tabName = item.name },
                            label = { Text(item.label) },
                            modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                        )
                    }
                }
                when (tab) {
                    FilesTab.Files -> {
                        FlowRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = OpdSpacing.lg),
                            horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
                        ) {
                            OutlinedButton(
                                onClick = {
                                    viewModel.dismissCreateError()
                                    newFileOpen = true
                                },
                                enabled = state.busy == null,
                                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                            ) {
                                Text("New file")
                            }
                            OutlinedButton(
                                onClick = { uploadPicker.launch(arrayOf("*/*")) },
                                enabled = state.busy == null,
                                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                            ) {
                                Text("Upload files")
                            }
                        }
                        OdLoadBox(
                            load = filesLoad,
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                            emptyTitle = "No files yet",
                            emptyMessage = "Upload files, create a text file, or run an agent to fill this project.",
                            skeletonRows = 4,
                            isEmpty = { it.files().isEmpty() },
                        ) { answer ->
                            ProjectFileList(
                                files = answer.files(),
                                busy = state.busy != null,
                                onOpen = { file -> if (!file.isDirectory) viewModel.openFile(file.path) },
                                onVersions = { file ->
                                    viewModel.loadVersions(file.path)
                                    tabName = FilesTab.Versions.name
                                },
                                onRename = { file -> renameTarget = file },
                                onDelete = { file -> deleteTarget = file },
                            )
                        }
                    }

                    FilesTab.Versions -> VersionsPane(
                        state = state,
                        htmlFiles = htmlFiles,
                        onChoose = viewModel::loadVersions,
                        onView = viewModel::openVersion,
                        onCloseVersion = viewModel::closeVersionContent,
                        onRestore = { version -> restoreTarget = version },
                        onRetry = { state.versions?.path?.let(viewModel::loadVersions) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    )
                }
            }
        }
    }

    if (newFileOpen) {
        NewFileDialog(
            creating = state.creating,
            error = state.createError,
            onDismiss = {
                if (!state.creating) {
                    newFileOpen = false
                    viewModel.dismissCreateError()
                }
            },
            onCreate = { name, content -> viewModel.createFile(name, content) },
        )
    }

    renameTarget?.let { target ->
        RenameFileDialog(
            currentPath = target.path,
            busy = state.busy != null,
            onDismiss = { renameTarget = null },
            onRename = { newPath ->
                viewModel.renameFile(target.path, newPath)
                renameTarget = null
            },
        )
    }

    deleteTarget?.let { target ->
        ConfirmDialog(
            title = "Delete this file?",
            message = "\"${target.path}\" will be removed from the project. This cannot be undone.",
            confirmLabel = "Delete",
            destructive = true,
            onConfirm = {
                viewModel.deleteFile(target.path)
                deleteTarget = null
            },
            onDismiss = { deleteTarget = null },
        )
    }

    if (discardOpen) {
        ConfirmDialog(
            title = "Discard changes?",
            message = "Your edits to ${state.file?.path ?: "this file"} are not saved.",
            confirmLabel = "Discard",
            destructive = true,
            onConfirm = {
                discardOpen = false
                viewModel.closeOpenFile()
            },
            onDismiss = { discardOpen = false },
        )
    }

    restoreTarget?.let { version ->
        val path = state.versions?.path.orEmpty()
        ConfirmDialog(
            title = "Restore this version?",
            message = "\"$path\" will be replaced with \"${version.title}\". A new version is recorded, so " +
                "the current content can still be restored.",
            confirmLabel = "Restore",
            destructive = true,
            onConfirm = {
                viewModel.restoreVersion(version.id)
                restoreTarget = null
            },
            onDismiss = { restoreTarget = null },
        )
    }
}

@Composable
private fun ProjectFileList(
    files: List<OdFile>,
    busy: Boolean,
    onOpen: (OdFile) -> Unit,
    onVersions: (OdFile) -> Unit,
    onRename: (OdFile) -> Unit,
    onDelete: (OdFile) -> Unit,
) {
    val bottomBar = rememberBottomBarPadding()
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = OpdSpacing.lg,
            end = OpdSpacing.lg,
            top = OpdSpacing.sm,
            bottom = OpdSpacing.lg + bottomBar,
        ),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
    ) {
        items(files, key = { it.path }) { file ->
            ProjectFileRow(
                file = file,
                busy = busy,
                onOpen = { onOpen(file) },
                onVersions = { onVersions(file) },
                onRename = { onRename(file) },
                onDelete = { onDelete(file) },
            )
        }
    }
}

@Composable
private fun ProjectFileRow(
    file: OdFile,
    busy: Boolean,
    onOpen: () -> Unit,
    onVersions: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    OpdCard {
        Column(
            modifier = Modifier.padding(OpdSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = OpdSpacing.touchTarget)
                    .then(
                        if (file.isDirectory) Modifier else Modifier.clickable(role = Role.Button, onClick = onOpen),
                    ),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
            ) {
                Text(
                    text = file.path.ifBlank { "Unnamed file" },
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val details = buildList {
                    if (file.isDirectory) add("Folder")
                    file.kind?.takeIf { it.isNotBlank() }?.let(::add)
                    file.mime?.takeIf { it.isNotBlank() }?.let(::add)
                    formatBytes(file.size)?.let(::add)
                }.joinToString(" · ")
                if (details.isNotEmpty()) {
                    Text(
                        text = details,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
            ) {
                if (!file.isDirectory) {
                    TextButton(
                        onClick = onOpen,
                        modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                    ) {
                        Text("Open")
                    }
                }
                if (file.isHtml && !file.isDirectory) {
                    TextButton(
                        onClick = onVersions,
                        modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                    ) {
                        Text("Versions")
                    }
                }
                TextButton(
                    onClick = onRename,
                    enabled = !busy,
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text("Rename")
                }
                TextButton(
                    onClick = onDelete,
                    enabled = !busy,
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@Composable
private fun FileEditorPane(
    file: OpenProjectFile,
    onTextChange: (String) -> Unit,
    onSave: () -> Unit,
    onRetry: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier,
) {
    val bottomBar = rememberBottomBarPadding()
    Column(
        modifier = modifier
            .fillMaxSize()
            .imePadding()
            .padding(horizontal = OpdSpacing.lg)
            .padding(bottom = bottomBar),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = file.path,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val details = listOfNotNull(formatBytes(file.size), file.mime, file.kind)
                    .filter { it.isNotBlank() }
                    .joinToString(" · ")
                if (details.isNotEmpty()) {
                    Text(
                        text = details,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            TextButton(
                onClick = onClose,
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text("Back")
            }
        }

        when {
            file.loading -> {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(
                    text = "Opening file…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            !file.loaded && file.error != null -> {
                Text(
                    text = "That file did not open. ${file.error}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
                OutlinedButton(
                    onClick = onRetry,
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text("Try again")
                }
            }

            else -> {
                if (file.error != null) {
                    Text(
                        text = file.error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (file.binary) {
                    Text(
                        text = "This file is binary and can't be edited as text.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    if (file.truncated) {
                        Text(
                            text = if (file.text.isEmpty()) {
                                "This file is larger than the editor limit, so it can't be opened here."
                            } else {
                                "This file is larger than the editor limit. Only the first part is shown and it " +
                                    "can't be saved here."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    OutlinedTextField(
                        value = file.text,
                        onValueChange = onTextChange,
                        readOnly = !file.editable,
                        label = { Text(if (file.truncated) "Content (first part)" else "Content") },
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = OpdFontFamily),
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    )
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
                    ) {
                        Button(
                            onClick = onSave,
                            enabled = file.editable && file.dirty,
                            modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                        ) {
                            Text(if (file.saving) "Saving…" else "Save")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VersionsPane(
    state: ProjectFilesState,
    htmlFiles: List<String>,
    onChoose: (String) -> Unit,
    onView: (String) -> Unit,
    onCloseVersion: () -> Unit,
    onRestore: (OdFileVersion) -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier,
) {
    val bottomBar = rememberBottomBarPadding()
    val content = state.versionContent
    val versions = state.versions
    Column(
        modifier = modifier
            .padding(horizontal = OpdSpacing.lg)
            .padding(top = OpdSpacing.sm, bottom = bottomBar),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
    ) {
        if (content != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = content.label ?: "Version",
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = content.versionId,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                OutlinedButton(
                    onClick = onCloseVersion,
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text("Back")
                }
            }
            when {
                content.loading -> {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text(
                        text = "Loading version…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                content.error != null -> {
                    Text(
                        text = content.error,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                    OutlinedButton(
                        onClick = { onView(content.versionId) },
                        modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                    ) {
                        Text("Try again")
                    }
                }

                else -> Surface(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = MaterialTheme.shapes.small,
                ) {
                    Text(
                        text = content.content,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = OpdFontFamily),
                        modifier = Modifier
                            .verticalScroll(rememberScrollState())
                            .padding(OpdSpacing.lg),
                    )
                }
            }
            return@Column
        }

        if (versions == null) {
            Text(
                text = "Choose an HTML file to see its saved versions.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (htmlFiles.isEmpty()) {
                Text(
                    text = "No HTML files in this project yet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
                ) {
                    htmlFiles.forEach { path ->
                        FilterChip(
                            selected = false,
                            onClick = { onChoose(path) },
                            label = { Text(path, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                        )
                    }
                }
            }
            return@Column
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Versions of",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = versions.path,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!versions.loading) {
                TextButton(
                    onClick = onRetry,
                    enabled = versions.path.isNotBlank(),
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text("Reload")
                }
            }
        }
        if (htmlFiles.size > 1) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
            ) {
                htmlFiles.forEach { path ->
                    FilterChip(
                        selected = path == versions.path,
                        onClick = { if (path != versions.path) onChoose(path) },
                        label = { Text(path, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                    )
                }
            }
        }
        when {
            versions.loading -> {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(
                    text = "Loading versions…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            versions.error != null -> {
                Text(
                    text = versions.error,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
                OutlinedButton(
                    onClick = onRetry,
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text("Try again")
                }
            }

            versions.items.isEmpty() -> Text(
                text = "No versions recorded yet. Saving this HTML file records one.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            else -> LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
            ) {
                items(versions.items, key = { it.id }) { version ->
                    VersionRow(
                        version = version,
                        busy = state.busy != null,
                        onView = { onView(version.id) },
                        onRestore = { onRestore(version) },
                    )
                }
            }
        }
    }
}

@Composable
private fun VersionRow(
    version: OdFileVersion,
    busy: Boolean,
    onView: () -> Unit,
    onRestore: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.small,
    ) {
        Column(
            modifier = Modifier.padding(OpdSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = version.title,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                if (version.current) ServicePositiveBadge("Current")
            }
            val meta = listOfNotNull(formatTime(version.createdAt), version.sourceLabel, formatBytes(version.size))
                .joinToString(" · ")
            if (meta.isNotBlank()) {
                Text(
                    text = meta,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            version.prompt?.let { prompt ->
                Text(
                    text = prompt,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
            ) {
                TextButton(
                    onClick = onView,
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text("View")
                }
                TextButton(
                    onClick = onRestore,
                    enabled = !busy,
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text("Restore")
                }
            }
        }
    }
}

@Composable
private fun NewFileDialog(
    creating: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onCreate: (String, String) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf("") }
    var content by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { if (!creating) onDismiss() },
        title = { Text("New file") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("File name") },
                    placeholder = { Text("pages/about.html") },
                    singleLine = true,
                    enabled = !creating,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = content,
                    onValueChange = { content = it },
                    label = { Text("Content") },
                    enabled = !creating,
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = OpdFontFamily),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 120.dp, max = 220.dp),
                )
                if (error != null) {
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onCreate(name, content) },
                enabled = !creating && name.isNotBlank(),
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text(if (creating) "Creating…" else "Create")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !creating,
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text("Cancel")
            }
        },
    )
}

@Composable
private fun RenameFileDialog(
    currentPath: String,
    busy: Boolean,
    onDismiss: () -> Unit,
    onRename: (String) -> Unit,
) {
    var path by rememberSaveable(currentPath) { mutableStateOf(currentPath) }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Rename file") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
                OutlinedTextField(
                    value = path,
                    onValueChange = { path = it },
                    label = { Text("Project path") },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = "Use a path relative to the project, like pages/index.html.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onRename(path) },
                enabled = !busy && path.isNotBlank() && path.trim() != currentPath,
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text(if (busy) "Renaming…" else "Rename")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !busy,
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text("Cancel")
            }
        },
    )
}
