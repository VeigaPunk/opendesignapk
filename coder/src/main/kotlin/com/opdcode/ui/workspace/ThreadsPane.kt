package com.opdcode.ui.workspace

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.CallSplit
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.components.OpdCard
import com.opdapk.core.designsystem.components.StatusPill
import com.opdapk.core.designsystem.components.StatusTone
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdcode.data.Project
import com.opdcode.data.ThreadInfo
import com.opdcode.data.ThreadState
import com.opdcode.run.ActiveRun
import com.opdcode.run.threadState
import com.opdcode.ui.common.ActionRow
import com.opdcode.ui.common.Quiet
import com.opdcode.ui.common.timeAgo

/** The order of the groups: what needs the person comes first. */
private val GROUPS = listOf(ThreadState.READY, ThreadState.WAITING, ThreadState.WORKING, ThreadState.LANDING, ThreadState.IDLE, ThreadState.RESOLVED)

internal fun label(state: ThreadState): String = when (state) {
    ThreadState.WORKING -> "Working"
    ThreadState.WAITING -> "Waiting on you"
    ThreadState.READY -> "Ready for review"
    ThreadState.LANDING -> "Pull request open"
    ThreadState.IDLE -> "Idle"
    ThreadState.RESOLVED -> "Resolved"
}

private fun tone(state: ThreadState): StatusTone = when (state) {
    ThreadState.READY, ThreadState.LANDING -> StatusTone.Success
    ThreadState.WAITING -> StatusTone.Active
    else -> StatusTone.Neutral
}

internal fun fileCount(count: Int): String = if (count == 1) "1 file changed" else "$count files changed"

/** All threads of a project by what they need, and the way to start one. */
@Composable
fun ThreadsPane(threads: List<Project>, active: List<ActiveRun>, model: String, onOpen: (String) -> Unit, onStart: (String) -> Unit, onModel: () -> Unit, modifier: Modifier = Modifier) {
    var writing by rememberSaveable { mutableStateOf(false) }
    var resolved by rememberSaveable { mutableStateOf(false) }
    if (threads.isEmpty()) {
        EmptyState(
            "No threads yet", "A thread works on one thing by itself, next to this chat and on its own copy of the files. You look at its changes and merge them. Ask for several things in Chat, or start one here.",
            Icons.AutoMirrored.Outlined.CallSplit, "New thread", { writing = true }, modifier.fillMaxSize(),
        )
    } else {
        val groups = threads.groupBy { it.threadState(active) }
        LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(OpdSpacing.lg, OpdSpacing.md, OpdSpacing.lg, OpdSpacing.xxl), verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
            item(key = "new") {
                Button(onClick = { writing = true }, modifier = Modifier.heightIn(min = OpdSpacing.touchTarget)) {
                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.padding(end = OpdSpacing.sm).size(18.dp))
                    Text("New thread")
                }
            }
            GROUPS.forEach { state ->
                val group = groups[state] ?: return@forEach
                item(key = "group-$state") {
                    Row(Modifier.fillMaxWidth().padding(top = OpdSpacing.md), verticalAlignment = Alignment.CenterVertically) {
                        Text(label(state), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f).semantics { heading() })
                        if (state == ThreadState.RESOLVED) TextButton(onClick = { resolved = !resolved }) { Text(if (resolved) "Hide" else "Show ${group.size}") } else Quiet("${group.size}")
                    }
                }
                if (state != ThreadState.RESOLVED || resolved) {
                    items(group, key = { it.id }) { thread -> ThreadCard(thread, active, Modifier.animateItem(), pill = false) { onOpen(thread.id) } }
                }
            }
            item(key = "model") { ActionRow(Icons.Outlined.Memory, "Model for new threads", model, onModel) }
        }
    }
    if (writing) NewThread({ writing = false }, onStart)
}

/** One thread: what it is, how it stands and what it has changed. [words] takes the place of its last line. */
@Composable
internal fun ThreadCard(thread: Project, active: List<ActiveRun>, modifier: Modifier = Modifier, words: String? = null, pill: Boolean = true, onOpen: () -> Unit) {
    val info = thread.thread ?: return
    val state = thread.threadState(active)
    val run = active.firstOrNull { it.projectId == thread.id }
    val line = words ?: run?.doing ?: if (info.state == ThreadState.WORKING) "The app was closed before this was done" else info.note
    OpdCard(modifier, onClick = onOpen) {
        Column(Modifier.padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.md), verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
                Text(thread.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (pill) StatusPill(label(state), tone(state))
            }
            if (line.isNotBlank()) Text(line, style = MaterialTheme.typography.bodyMedium, maxLines = if (words == null) 2 else 6, overflow = TextOverflow.Ellipsis)
            Quiet(info.branch, maxLines = 1)
            Quiet(listOfNotNull(if (info.changed > 0) fileCount(info.changed) else null, timeAgo(thread.updated)).joinToString(" · "), maxLines = 1)
        }
    }
}

@Composable
private fun NewThread(onDismiss: () -> Unit, onStart: (String) -> Unit) {
    var task by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New thread") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.md)) {
                Quiet("It starts from the files as they are now and cannot see this chat.")
                OutlinedTextField(
                    task, { task = it }, Modifier.fillMaxWidth(), label = { Text("What should it do?") }, minLines = 3, maxLines = 8,
                    keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences),
                )
            }
        },
        confirmButton = {
            Button(
                enabled = task.isNotBlank(),
                onClick = {
                    onDismiss()
                    onStart(task.trim())
                },
            ) { Text("Start") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** The line above a thread's chat: its branch, what differs on it and the way to review that. */
@Composable
internal fun BranchBar(info: ThreadInfo, state: ThreadState, onReview: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.padding(start = OpdSpacing.lg, end = OpdSpacing.sm, top = OpdSpacing.xs, bottom = OpdSpacing.xs).heightIn(min = OpdSpacing.touchTarget),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(OpdSpacing.md),
        ) {
            Icon(Icons.AutoMirrored.Outlined.CallSplit, contentDescription = "Branch", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
            Column(Modifier.weight(1f)) {
                Text(info.branch, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                Quiet(
                    when {
                        state == ThreadState.RESOLVED && !info.worktree -> info.note.ifBlank { "Resolved" } + ". Write here to go on with the newest files."
                        state == ThreadState.WORKING || info.changed == 0 -> label(state)
                        else -> "${label(state)} · ${fileCount(info.changed)}"
                    },
                )
            }
            if (info.worktree) TextButton(onClick = onReview) { Text("Review") }
        }
    }
}
