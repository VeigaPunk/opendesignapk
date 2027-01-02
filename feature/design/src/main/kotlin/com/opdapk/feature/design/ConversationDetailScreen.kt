@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.opdapk.feature.design

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import com.opdapk.core.data.LocalAppGraph
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.components.ErrorState
import com.opdapk.core.designsystem.components.SkeletonCardList
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.voice.ui.VoiceButton

/**
 * One conversation's transcript: every message in order, an editor for a message's text, a link
 * from an assistant message to the run that produced it, and a shortcut to follow up.
 */
@Composable
internal fun ConversationDetailScreen(
    projectId: String,
    conversationId: String,
    nav: NavHostController,
) {
    val api = rememberGatewayApi()
    val graph = LocalAppGraph.current
    val viewModel: ConversationDetailViewModel = viewModel(key = "conversation:$projectId:$conversationId") {
        ConversationDetailViewModel(
            projectId = projectId,
            conversationId = conversationId,
            api = { graph.gateway.api?.asConversationApi() },
        )
    }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val conversationsLoad = rememberOdCachedLoad("conversations:$projectId", projectId) { client ->
        client.odGet(OdPaths.projectConversations(projectId))
    }
    val conversation = conversationsLoad.value.conversations().firstOrNull { it.id == conversationId }
    val hasFollowUpBar = api != null && state.messages.isNotEmpty()
    var draft by remember { mutableStateOf("") }

    LaunchedEffect(api) {
        if (api != null) viewModel.load()
    }

    LaunchedEffect(state.messageId) {
        val message = state.message ?: return@LaunchedEffect
        val id = state.messageId
        snackbar.showSnackbar(message)
        viewModel.messageShown(id)
    }

    DesignScaffold(
        title = conversation?.title?.takeIf { it.isNotBlank() } ?: "Conversation",
        onBack = { nav.popBackStack() },
        snackbar = snackbar,
        actions = {
            IconButton(
                onClick = { viewModel.load() },
                enabled = api != null && !state.loading,
                modifier = Modifier.size(OpdSpacing.touchTarget),
            ) {
                Icon(Icons.Outlined.Refresh, contentDescription = "Reload messages")
            }
        },
        bottomBar = {
            // The empty state offers the same action, so the bar waits for a first message.
            if (hasFollowUpBar) {
                Button(
                    onClick = { nav.navigate(RunComposerRoute(projectId, conversationId)) },
                    modifier = Modifier
                        .windowInsetsPadding(
                            WindowInsets.systemBars.union(WindowInsets.displayCutout)
                                .only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom),
                        )
                        .fillMaxWidth()
                        .padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm)
                        .heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text("Follow up")
                }
            }
        },
    ) { modifier ->
        if (api == null) {
            UnpairedState(modifier)
            return@DesignScaffold
        }
        Column(modifier = modifier.fillMaxSize()) {
            when {
                state.loading && state.messages.isEmpty() -> SkeletonCardList(
                    count = 4,
                    modifier = Modifier.padding(OpdSpacing.lg),
                )

                state.error != null && state.messages.isEmpty() -> ErrorState(
                    title = "Messages did not load",
                    message = state.error,
                    onRetry = viewModel::load,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                )

                state.loaded && state.messages.isEmpty() -> EmptyState(
                    title = "No messages yet",
                    message = "Follow up in this conversation to add its first message.",
                    actionLabel = "Follow up",
                    onAction = { nav.navigate(RunComposerRoute(projectId, conversationId)) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                )

                else -> LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentPadding = PaddingValues(
                        start = OpdSpacing.lg,
                        end = OpdSpacing.lg,
                        top = OpdSpacing.sm,
                        bottom = OpdSpacing.lg,
                    ),
                    verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
                ) {
                    state.error?.let { error ->
                        item(key = "error") {
                            ConversationInlineError(error = error, onRetry = viewModel::load)
                        }
                    }
                    items(
                        items = state.messages,
                        key = { message ->
                            message.id.ifBlank { "${message.role}-${message.createdAt ?: 0L}-${message.content.hashCode()}" }
                        },
                    ) { message ->
                        MessageCard(
                            message = message,
                            onEdit = {
                                draft = message.content
                                viewModel.beginEdit(message.id)
                            },
                            onOpenRun = {
                                message.runId?.let { runId ->
                                    nav.navigate(RunDetailRoute(runId, projectId))
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    val editingId = state.editingId
    if (editingId != null) {
        val editing = state.messages.firstOrNull { it.id == editingId }
        if (editing != null) {
            AlertDialog(
                onDismissRequest = { if (!state.saving) viewModel.cancelEdit() },
                title = { Text("Edit message") },
                text = {
                    Column(
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                    ) {
                        OutlinedTextField(
                            value = draft,
                            onValueChange = { draft = it },
                            label = { Text("Message content") },
                            trailingIcon = { VoiceButton(draft, { draft = it }, enabled = !state.saving) },
                            enabled = !state.saving,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 120.dp, max = 280.dp),
                        )
                        state.saveError?.let { error ->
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
                        onClick = { viewModel.saveEdit(editing.id, draft) },
                        enabled = !state.saving && draft.isNotBlank(),
                        modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                    ) {
                        Text(if (state.saving) "Saving…" else "Save")
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = viewModel::cancelEdit,
                        enabled = !state.saving,
                        modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                    ) {
                        Text("Cancel")
                    }
                },
            )
        }
    }
}

@Composable
private fun ConversationInlineError(error: String, onRetry: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.errorContainer,
        shape = MaterialTheme.shapes.small,
    ) {
        Column(
            modifier = Modifier.padding(OpdSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        ) {
            Text(
                text = error,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            TextButton(
                onClick = onRetry,
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text("Try again", color = MaterialTheme.colorScheme.onErrorContainer)
            }
        }
    }
}

@Composable
private fun MessageCard(
    message: OdMessage,
    onEdit: () -> Unit,
    onOpenRun: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = if (message.isUser) {
            MaterialTheme.colorScheme.surfaceContainerHighest
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        shape = MaterialTheme.shapes.small,
    ) {
        Column(modifier = Modifier.padding(start = OpdSpacing.lg, bottom = OpdSpacing.lg)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = OpdSpacing.xs, end = OpdSpacing.xs)
                    .heightIn(min = OpdSpacing.touchTarget),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(text = message.roleLabel, style = MaterialTheme.typography.titleSmall)
                    listTime(message.createdAt)?.let { time ->
                        Text(
                            text = time,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (message.id.isNotBlank()) {
                    IconButton(onClick = onEdit, modifier = Modifier.size(OpdSpacing.touchTarget)) {
                        Icon(
                            Icons.Outlined.Edit,
                            contentDescription = "Edit message from ${message.roleLabel}",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
            Column(
                modifier = Modifier.padding(top = OpdSpacing.xs, end = OpdSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
            ) {
                MessageBody(message)
                if (message.runId != null) {
                    TextButton(
                        onClick = onOpenRun,
                        modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                    ) {
                        val status = message.runStatus?.takeIf { it.isNotBlank() }
                        Text(if (status == null) "Open run" else "Open run · ${status.replace('_', ' ')}")
                    }
                }
            }
        }
    }
}

@Composable
private fun MessageBody(message: OdMessage) {
    if (message.content.isBlank()) {
        Text(
            text = "(empty message)",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    } else if (message.isAssistant) {
        MarkdownBlock(message.content)
    } else {
        Text(message.content, style = MaterialTheme.typography.bodyMedium)
    }
    if (message.producedFiles.isNotEmpty()) {
        Text(
            text = "Files: " + message.producedFiles.take(8).joinToString(", "),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private val CONVERSATION_MODE_CHOICES = listOf(
    "design" to "Design",
    "chat" to "Chat",
    "plan" to "Plan",
)

@Composable
internal fun NewConversationDialog(
    busy: Boolean,
    onDismiss: () -> Unit,
    onCreate: (title: String?, sessionMode: String?) -> Unit,
) {
    var title by remember { mutableStateOf("") }
    var mode by remember { mutableStateOf("design") }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("New conversation") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Title (optional)") },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("Mode", style = MaterialTheme.typography.labelLarge)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
                ) {
                    CONVERSATION_MODE_CHOICES.forEach { (value, label) ->
                        FilterChip(
                            selected = mode == value,
                            onClick = { mode = value },
                            label = { Text(label) },
                            enabled = !busy,
                            modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onCreate(title.trim().takeIf { it.isNotEmpty() }, mode) },
                enabled = !busy,
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text(if (busy) "Creating…" else "Create")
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

@Composable
internal fun RenameConversationDialog(
    initialTitle: String,
    busy: Boolean,
    onDismiss: () -> Unit,
    onRename: (String) -> Unit,
) {
    var title by remember(initialTitle) { mutableStateOf(initialTitle) }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Rename conversation") },
        text = {
            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                label = { Text("Title") },
                singleLine = true,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            Button(
                onClick = { onRename(title) },
                enabled = !busy && title.isNotBlank(),
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text(if (busy) "Saving…" else "Save")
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
