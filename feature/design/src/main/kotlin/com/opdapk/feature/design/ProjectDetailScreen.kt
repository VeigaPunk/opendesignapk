package com.opdapk.feature.design

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import com.opdapk.core.data.LocalAppGraph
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
    val graph = LocalAppGraph.current
    val conversationActions: ConversationActionsViewModel = viewModel(key = "conversation-actions:$projectId") {
        ConversationActionsViewModel(projectId) { graph.gateway.api?.asConversationApi() }
    }
    val conversationActionsState by conversationActions.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(conversationActionsState.messageId) {
        val message = conversationActionsState.message ?: return@LaunchedEffect
        val id = conversationActionsState.messageId
        snackbar.showSnackbar(message)
        conversationActions.messageShown(id)
    }
    val projectLoad = rememberOdCachedLoad("project:$projectId", projectId) { client -> client.odProject(projectId).project }
    val manifestLoad = rememberOdCachedLoad("manifest:$projectId", projectId) { client ->
        client.odGet(OdPaths.projectExportManifest(projectId)) as? JsonObject
    }
    val filesLoad = rememberOdCachedLoad("files:$projectId", projectId) { client ->
        client.odGet(OdPaths.projectFiles(projectId))
    }
    val conversationsLoad = rememberOdCachedLoad(
        "conversations:$projectId",
        projectId,
        conversationActionsState.revision,
    ) { client ->
        client.odGet(OdPaths.projectConversations(projectId))
    }
    val runsLoad = rememberOdCachedLoad("runs:$projectId", projectId, conversationActionsState.revision) { client ->
        client.odRuns(projectId = projectId, conversationId = null, status = null).runs
    }

    val project = projectLoad.value
    val files = remember(filesLoad.value) { filesLoad.value?.files().orEmpty() }
    val manifest = manifestLoad.value?.let(::OdExportManifest)
    val entry = manifest?.entryFile?.takeIf { it.isNotBlank() }
        ?: files.firstOrNull { it.isHtml && !it.isDirectory }?.path
    val conversations = remember(conversationsLoad.value) { conversationsLoad.value?.conversations().orEmpty() }
    val runs = runsLoad.value.orEmpty()
    val latestConversationId = conversations.maxByOrNull { it.updatedAt }?.id
    val scope = rememberCoroutineScope()
    val bottomBar = rememberBottomBarPadding()

    var actionError by rememberSaveable { mutableStateOf<String?>(null) }
    var actionBusy by remember { mutableStateOf<String?>(null) }
    val critique: RunStartViewModel = viewModel(key = "critique:$projectId") {
        RunStartViewModel(api = { graph.gateway.api?.asDesignRunApi() })
    }
    val critiqueState by critique.state.collectAsStateWithLifecycle()
    val idle = actionBusy == null && !critiqueState.starting

    LaunchedEffect(critiqueState.startedRunId) {
        val runId = critiqueState.startedRunId ?: return@LaunchedEffect
        critique.opened()
        nav.navigate(RunDetailRoute(runId, projectId, critique = true))
    }
    LaunchedEffect(critiqueState.error) {
        val message = critiqueState.error ?: return@LaunchedEffect
        snackbar.showSnackbar(message)
        critique.errorShown()
    }
    LaunchedEffect(actionError) {
        val message = actionError ?: return@LaunchedEffect
        snackbar.showSnackbar(message)
        actionError = null
    }
    var exportOpen by rememberSaveable { mutableStateOf(false) }
    var deleteOpen by rememberSaveable { mutableStateOf(false) }
    var newConversationOpen by rememberSaveable { mutableStateOf(false) }
    var renameConversation by remember { mutableStateOf<OdConversation?>(null) }
    var deleteConversation by remember { mutableStateOf<OdConversation?>(null) }
    var figmaOpen by rememberSaveable { mutableStateOf(false) }

    fun duplicate() {
        val client = api ?: return
        if (actionBusy != null) return
        actionError = null
        actionBusy = "duplicate"
        scope.launch {
            try {
                val answer = client.odPost(OdPaths.projectDuplicate(projectId), JsonObject(emptyMap()))
                val copyId = (answer as? JsonObject)?.obj("project")?.string("id")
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
    }

    DesignScaffold(
        title = project?.name?.takeIf { it.isNotBlank() } ?: "Project",
        onBack = { nav.popBackStack() },
        snackbar = snackbar,
        actions = {
            when {
                api == null || project == null -> Unit
                !idle -> Box(
                    modifier = Modifier.size(OpdSpacing.touchTarget),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier
                            .size(20.dp)
                            .semantics { contentDescription = "Working on this project" },
                        strokeWidth = 2.dp,
                    )
                }

                else -> OverflowMenu(
                    description = "Project actions",
                    actions = listOf(
                        MenuAction("Runs") { nav.navigate(RunsRoute(projectId)) },
                        MenuAction("Live artifacts") { nav.navigate(LiveArtifactsRoute(projectId)) },
                        MenuAction("Clip a page") { nav.navigate(ClipRoute(projectId = projectId)) },
                        MenuAction("Start a critique") { critique.critique(projectId) },
                        MenuAction("Duplicate", onClick = ::duplicate),
                        MenuAction("Delete", destructive = true) { deleteOpen = true },
                    ),
                )
            }
        },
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
                        "Entry page",
                        project?.entryFile?.takeIf { it.isNotBlank() } ?: entry,
                    )
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
                    ) {
                        val newRun = { nav.navigate(RunComposerRoute(projectId, latestConversationId)) }
                        if (entry != null) {
                            Button(
                                onClick = { nav.navigate(PreviewRoute(projectId, entry)) },
                                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                            ) {
                                Text("Preview")
                            }
                            ActionButton(label = "New run", onClick = newRun)
                        } else {
                            Button(
                                onClick = newRun,
                                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                            ) {
                                Text("New run")
                            }
                        }
                    }
                    if (entry == null) {
                        Text(
                            text = "A preview appears here once a run has written an HTML page.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                SectionCard(
                    title = stringResource(R.string.design_media_section_title),
                    subtitle = stringResource(R.string.design_media_section_body),
                ) {
                    ActionButton(
                        label = stringResource(R.string.design_media_open),
                        onClick = { nav.navigate(ProjectMediaRoute(projectId)) },
                    )
                }

                SectionCard(
                    title = "Files",
                    count = files.size.takeIf { it > 0 },
                ) {
                    OdLoadBox(
                        load = filesLoad,
                        emptyTitle = "No files yet",
                        emptyMessage = "A run writes the pages, styles and images it produces here.",
                        skeletonRows = 2,
                        isEmpty = { files.isEmpty() },
                    ) { answer ->
                        val rows = files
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
                                            { nav.navigate(PreviewRoute(projectId, file.path)) }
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
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
                    ) {
                        ActionButton(
                            label = "Manage files",
                            onClick = {
                                nav.navigate(ProjectFilesRoute(projectId)) { launchSingleTop = true }
                            },
                        )
                        ActionButton(
                            label = "Import Figma file",
                            enabled = idle,
                            onClick = { figmaOpen = true },
                        )
                    }
                }

                SectionCard(
                    title = "Conversations",
                    count = conversations.size.takeIf { it > 0 },
                ) {
                    OdLoadBox(
                        load = conversationsLoad,
                        emptyTitle = "No conversations yet",
                        emptyMessage = "Start a run, or create a conversation to keep a transcript.",
                        skeletonRows = 2,
                        isEmpty = { conversations.isEmpty() },
                    ) { answer ->
                        Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
                            conversations.forEach { conversation ->
                                ConversationRow(
                                    conversation = conversation,
                                    busy = conversationActionsState.busy != null,
                                    onOpen = {
                                        nav.navigate(
                                            ConversationDetailRoute(projectId, conversation.id),
                                        ) { launchSingleTop = true }
                                    },
                                    onFollowUp = {
                                        nav.navigate(RunComposerRoute(projectId, conversation.id))
                                    },
                                    onRename = { renameConversation = conversation },
                                    onDelete = { deleteConversation = conversation },
                                )
                            }
                        }
                    }
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
                    ) {
                        ActionButton(
                            label = "New conversation",
                            enabled = conversationActionsState.busy == null,
                            onClick = { newConversationOpen = true },
                        )
                    }
                }

                SectionCard(
                    title = "Post",
                    subtitle = "Send a finished image or video to X, Instagram, TikTok or YouTube through your afg gateway. You approve the post before it goes out.",
                ) {
                    ActionButton(
                        label = "Prepare a post",
                        onClick = {
                            nav.navigate(
                                RunComposerRoute(projectId, latestConversationId, pluginId = PostPlugin.ID),
                            ) { launchSingleTop = true }
                        },
                    )
                }

                SectionCard(
                    title = "Export",
                    subtitle = "Turn this project into a file you can open or send. It is kept in Library.",
                ) {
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

    if (newConversationOpen) {
        NewConversationDialog(
            busy = conversationActionsState.busy != null,
            onDismiss = { newConversationOpen = false },
            onCreate = { title, mode ->
                conversationActions.create(title, mode)
                newConversationOpen = false
            },
        )
    }

    renameConversation?.let { conversation ->
        RenameConversationDialog(
            initialTitle = conversation.title.orEmpty(),
            busy = conversationActionsState.busy != null,
            onDismiss = { renameConversation = null },
            onRename = { title ->
                conversationActions.rename(conversation.id, title)
                renameConversation = null
            },
        )
    }

    deleteConversation?.let { conversation ->
        ConfirmDialog(
            title = "Delete this conversation?",
            message = "\"${conversation.title?.takeIf { it.isNotBlank() } ?: "This conversation"}\" and its " +
                "messages will be removed. Any live run in this conversation is stopped.",
            confirmLabel = "Delete",
            destructive = true,
            onConfirm = {
                conversationActions.delete(conversation.id)
                deleteConversation = null
            },
            onDismiss = { deleteConversation = null },
        )
    }

    if (figmaOpen) {
        FigmaImportDialog(
            api = api,
            projectId = projectId,
            onDismiss = { figmaOpen = false },
            onImported = {
                filesLoad.reload()
                manifestLoad.reload()
            },
            onOpenFiles = {
                nav.navigate(ProjectFilesRoute(projectId)) { launchSingleTop = true }
            },
        )
    }
}

@Composable
private fun ActionButton(label: String, onClick: () -> Unit, enabled: Boolean = true) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
    ) {
        Text(label)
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
            val details = file.details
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

/** One conversation. The row opens its messages; everything else sits in the menu. */
@Composable
private fun ConversationRow(
    conversation: OdConversation,
    busy: Boolean,
    onOpen: () -> Unit,
    onFollowUp: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    val title = conversation.title?.takeIf { it.isNotBlank() } ?: "Untitled conversation"
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = OpdSpacing.touchTarget)
                .clickable(onClickLabel = "Open messages", role = Role.Button, onClick = onOpen)
                .padding(vertical = OpdSpacing.xs),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = listOfNotNull(
                    messageCountLabel(conversation.messageCount),
                    listTime(conversation.updatedAt),
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        OverflowMenu(
            description = "Actions for $title",
            actions = listOf(
                MenuAction("Follow up", onClick = onFollowUp),
                MenuAction("Rename", enabled = !busy, onClick = onRename),
                MenuAction("Delete", enabled = !busy, destructive = true, onClick = onDelete),
            ),
        )
    }
}

/** What the project's own runs say about it, newest first; the project's own status is the fallback. */
private fun runsStatusLabel(runs: List<OdRun>, fallback: String?): String? {
    if (runs.isEmpty()) return projectStatusLabel(fallback)
    val status = runs.maxByOrNull { if (it.updatedAt > 0L) it.updatedAt else it.createdAt }?.status
    if (status.isNullOrBlank()) return projectStatusLabel(fallback)
    val label = projectStatusLabel(status)
    return if (runs.size == 1) label else "$label · ${runs.size} runs"
}

private fun messageCountLabel(count: Int): String = when (count) {
    0 -> "No messages"
    1 -> "1 message"
    else -> "$count messages"
}

private fun projectStatusLabel(status: String?): String = when {
    status.isNullOrBlank() -> "No runs yet"
    status == "queued" -> "A run is queued"
    status == "running" -> "A run is in progress"
    status == "succeeded" -> "Last run succeeded"
    status == "failed" -> "Last run failed"
    status == "canceled" || status == "cancelled" -> "Last run cancelled"
    status == "starting" -> "A run is starting"
    status == "not_started" -> "No runs yet"
    else -> status.replace('_', ' ').replaceFirstChar(Char::uppercase)
}
