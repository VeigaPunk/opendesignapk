package com.opdapk.feature.design

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.navigation.NavHostController
import com.opdapk.core.designsystem.components.ErrorState
import com.opdapk.core.designsystem.components.SkeletonCardList
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.OdRun
import com.opdapk.core.model.obj
import com.opdapk.core.model.string
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

/**
 * One project: what it is, the files it holds, the conversations that produced it, and the actions
 * that act on the whole project. Export and deploy live in their own files so this screen stays a
 * readable column of sections.
 */
@Composable
internal fun ProjectDetailScreen(projectId: String, nav: NavHostController) {
    val api = rememberGatewayApi()
    val projectLoad = rememberOdCachedLoad("project:$projectId", projectId) { client -> client.odProject(projectId).project }
    val manifestLoad = rememberOdCachedLoad("manifest:$projectId", projectId) { client ->
        client.odGet(OdPaths.projectExportManifest(projectId)) as? JsonObject
    }
    val filesLoad = rememberOdCachedLoad("files:$projectId", projectId) { client ->
        client.odGet(OdPaths.projectFiles(projectId))
    }
    val conversationsLoad = rememberOdCachedLoad("conversations:$projectId", projectId) { client ->
        client.odGet(OdPaths.projectConversations(projectId))
    }
    val runsLoad = rememberOdCachedLoad("runs:$projectId", projectId) { client ->
        client.odRuns(projectId = projectId, conversationId = null, status = null).runs
    }

    val project = projectLoad.value
    val files = filesLoad.value?.files().orEmpty()
    val manifest = manifestLoad.value?.let(::OdExportManifest)
    val entry = manifest?.entryFile?.takeIf { it.isNotBlank() }
        ?: files.firstOrNull { it.isHtml && !it.isDirectory }?.name
    val conversations = conversationsLoad.value?.conversations().orEmpty()
    val runs = runsLoad.value.orEmpty()
    val latestConversationId = conversations.maxByOrNull { it.updatedAt }?.id
    val scope = rememberCoroutineScope()
    val bottomBar = rememberBottomBarPadding()

    var actionError by rememberSaveable { mutableStateOf<String?>(null) }
    var actionBusy by remember { mutableStateOf<String?>(null) }
    var exportOpen by rememberSaveable { mutableStateOf(false) }
    var deleteOpen by rememberSaveable { mutableStateOf(false) }

    DesignScaffold(
        title = project?.name?.takeIf { it.isNotBlank() } ?: "Project",
        onBack = { nav.popBackStack() },
    ) { contentModifier ->
        if (api == null) {
            UnpairedState(contentModifier)
            return@DesignScaffold
        }
        when {
            projectLoad.loading && project == null -> SkeletonCardList(
                count = 3,
                modifier = contentModifier.padding(OpdSpacing.lg),
            )

            projectLoad.error != null && project == null -> ErrorState(
                title = "This project did not load",
                message = projectLoad.error,
                onRetry = projectLoad.reload,
                modifier = contentModifier,
            )

            else -> Column(
                modifier = contentModifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm)
                    .padding(bottom = bottomBar),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
            ) {
                SectionCard(title = "Overview") {
                    KeyValue("Status", runsStatusLabel(runs, project?.status))
                    KeyValue("Design system", project?.designSystemId?.takeIf { it.isNotBlank() })
                    KeyValue("Skill", project?.skillId?.takeIf { it.isNotBlank() })
                    KeyValue(
                        "Conversations",
                        if (conversations.isEmpty()) null else conversations.size.toString(),
                    )
                    KeyValue(
                        "Entry page",
                        project?.entryFile?.takeIf { it.isNotBlank() } ?: entry,
                    )
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
                    ) {
                        ActionButton(
                            label = "Preview",
                            primary = true,
                            enabled = entry != null,
                            onClick = {
                                val target = entry ?: return@ActionButton
                                nav.navigate(PreviewRoute(projectId, target))
                            },
                        )
                        ActionButton(
                            label = "New run",
                            onClick = { nav.navigate(RunComposerRoute(projectId, latestConversationId)) },
                        )
                        ActionButton(label = "Runs", onClick = { nav.navigate(RunsRoute(projectId)) })
                        ActionButton(
                            label = "Live artifacts",
                            onClick = { nav.navigate(LiveArtifactsRoute(projectId)) },
                        )
                        ActionButton(
                            label = "Critique",
                            enabled = actionBusy == null,
                            onClick = {
                                actionError = null
                                actionBusy = "critique"
                                scope.launch {
                                    try {
                                        val answer = api.odPost(
                                            OdPaths.projectCritique(projectId),
                                            JsonObject(emptyMap()),
                                        )
                                        val runId = (answer as? JsonObject)?.let { OdRunCreated(it).runId }
                                        if (runId.isNullOrBlank()) {
                                            actionError = "The design service did not return a run."
                                        } else {
                                            nav.navigate(RunDetailRoute(runId, projectId))
                                        }
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Throwable) {
                                        actionError = describe(e)
                                    } finally {
                                        actionBusy = null
                                    }
                                }
                            },
                        )
                    }
                    if (entry == null) {
                        Text(
                            text = "A preview turns on once a run has written an HTML page.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    actionError?.let { message ->
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }

                SectionCard(
                    title = stringResource(R.string.design_media_section_title),
                    subtitle = stringResource(R.string.design_media_section_body),
                ) {
                    Text(
                        text = "Images, video and audio are generated into this project and imported " +
                            "into Library.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
                    ) {
                        ActionButton(
                            label = stringResource(R.string.design_media_open),
                            primary = true,
                            onClick = { nav.navigate(ProjectMediaRoute(projectId)) },
                        )
                    }
                }

                SectionCard(
                    title = "Files",
                    subtitle = if (files.isEmpty()) null else fileCountLabel(files.size),
                ) {
                    OdLoadBox(
                        load = filesLoad,
                        emptyTitle = "No files yet",
                        emptyMessage = "A run writes the pages, styles and images it produces here.",
                        skeletonRows = 2,
                        isEmpty = { it.files().isEmpty() },
                    ) { answer ->
                        val rows = answer.files()
                        Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
                            rows.forEach { file ->
                                FileRow(
                                    file = file,
                                    // A preview capability carries the file's own content type, so an
                                    // image loads as an image in the WebView; a fetched JSON/text body
                                    // would only show its bytes, so other files offer no action.
                                    onOpen = when {
                                        file.isDirectory -> null
                                        file.isHtml || file.isImage -> {
                                            { nav.navigate(PreviewRoute(projectId, file.name)) }
                                        }

                                        else -> null
                                    },
                                    onPreview = when {
                                        file.isHtml -> "Preview"
                                        file.isImage -> "View"
                                        else -> ""
                                    },
                                )
                            }
                        }
                    }
                }

                SectionCard(title = "Conversations") {
                    OdLoadBox(
                        load = conversationsLoad,
                        emptyTitle = "No conversations yet",
                        emptyMessage = "Start a run to begin the conversation this project is built from.",
                        skeletonRows = 2,
                        isEmpty = { it.conversations().isEmpty() },
                    ) { answer ->
                        Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
                            answer.conversations().forEach { conversation ->
                                ConversationRow(
                                    conversation = conversation,
                                    onOpen = {
                                        nav.navigate(RunComposerRoute(projectId, conversation.id))
                                    },
                                )
                            }
                        }
                    }
                }

                SectionCard(
                    title = "Export",
                    subtitle = "Turn the project into a file that lands in Library.",
                ) {
                    Text(
                        text = "Choose a format and this project becomes a file you can open, send or keep.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(
                        onClick = {
                            actionError = null
                            exportOpen = true
                        },
                        modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                    ) {
                        Text("Export project")
                    }
                }

                DeploySection(
                    projectId = projectId,
                    entry = entry,
                    projectName = project?.name.orEmpty(),
                )

                SectionCard(title = "Project actions") {
                    Text(
                        text = "Duplicate keeps a copy of every file. Delete removes this project and " +
                            "everything in it from the design service.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
                    ) {
                        ActionButton(
                            label = "Duplicate",
                            enabled = actionBusy == null,
                            onClick = {
                                actionError = null
                                actionBusy = "duplicate"
                                scope.launch {
                                    try {
                                        val answer = api.odPost(
                                            OdPaths.projectDuplicate(projectId),
                                            JsonObject(emptyMap()),
                                        )
                                        val copyId = (answer as? JsonObject)
                                            ?.obj("project")
                                            ?.string("id")
                                        if (copyId.isNullOrBlank()) {
                                            actionError = "The design service did not return the copy."
                                        } else {
                                            nav.navigate(ProjectDetailRoute(copyId))
                                        }
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Throwable) {
                                        actionError = describe(e)
                                    } finally {
                                        actionBusy = null
                                    }
                                }
                            },
                        )
                        OutlinedButton(
                            onClick = {
                                actionError = null
                                deleteOpen = true
                            },
                            enabled = actionBusy == null,
                            modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                        ) {
                            Text("Delete", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }
    }

    if (deleteOpen) {
        ConfirmDialog(
            title = "Delete this project?",
            message = "“${project?.name?.takeIf { it.isNotBlank() } ?: "This project"}” and all of its " +
                "files, conversations and deployments will be removed. This cannot be undone.",
            confirmLabel = "Delete",
            destructive = true,
            onDismiss = { deleteOpen = false },
            onConfirm = {
                deleteOpen = false
                val client = api ?: return@ConfirmDialog
                actionError = null
                actionBusy = "delete"
                scope.launch {
                    try {
                        client.odDeleteProject(projectId)
                        nav.popBackStack()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        actionError = describe(e)
                    } finally {
                        actionBusy = null
                    }
                }
            },
        )
    }

    if (exportOpen) {
        ExportSheet(projectId = projectId, nav = nav, onDismiss = { exportOpen = false })
    }
}

@Composable
private fun ActionButton(
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    primary: Boolean = false,
) {
    val modifier = Modifier.heightIn(min = OpdSpacing.touchTarget)
    if (primary) {
        FilledTonalButton(onClick = onClick, enabled = enabled, modifier = modifier) {
            Text(label)
        }
    } else {
        OutlinedButton(onClick = onClick, enabled = enabled, modifier = modifier) {
            Text(label)
        }
    }
}

@Composable
private fun FileRow(file: OdFile, onOpen: (() -> Unit)?, onPreview: String) {
    val base = Modifier
        .fillMaxWidth()
        .heightIn(min = OpdSpacing.touchTarget)
    val modifier = if (onOpen != null) base.clickable(role = Role.Button, onClick = onOpen) else base
    Row(
        modifier = modifier.padding(vertical = OpdSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = file.name.ifBlank { "Unnamed file" },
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
        if (onOpen != null) {
            Text(
                text = onPreview,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun ConversationRow(conversation: OdConversation, onOpen: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = OpdSpacing.touchTarget)
            .clickable(role = Role.Button, onClick = onOpen)
            .padding(vertical = OpdSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = conversation.title?.takeIf { it.isNotBlank() } ?: "Untitled conversation",
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val details = buildList {
                add(messageCountLabel(conversation.messageCount))
                formatTime(conversation.updatedAt)?.let(::add)
            }.joinToString(" · ")
            Text(
                text = details,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** What the project's own runs say about it, newest first; the project's own status is the fallback. */
private fun runsStatusLabel(runs: List<OdRun>, fallback: String?): String? {
    if (runs.isEmpty()) return projectStatusLabel(fallback)
    val status = runs.maxByOrNull { if (it.updatedAt > 0L) it.updatedAt else it.createdAt }?.status
    if (status.isNullOrBlank()) return projectStatusLabel(fallback)
    val total = if (runs.size == 1) "1 run in total" else "${runs.size} runs in total"
    return "${projectStatusLabel(status)} · $total"
}

private fun fileCountLabel(count: Int): String = if (count == 1) "1 file" else "$count files"

private fun messageCountLabel(count: Int): String = if (count == 1) "1 message" else "$count messages"

private fun projectStatusLabel(status: String?): String = when {
    status.isNullOrBlank() -> "No runs yet"
    status == "queued" -> "A run is queued"
    status == "running" -> "A run is in progress"
    status == "succeeded" -> "The last run succeeded"
    status == "failed" -> "The last run failed"
    status == "canceled" || status == "cancelled" -> "The last run was canceled"
    status == "starting" -> "A run is starting"
    status == "not_started" -> "No runs yet"
    else -> status.replace('_', ' ').replaceFirstChar(Char::uppercase)
}
