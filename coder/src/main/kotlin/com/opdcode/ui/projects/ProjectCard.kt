package com.opdcode.ui.projects

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.components.OpdCard
import com.opdapk.core.designsystem.components.StatusPill
import com.opdapk.core.designsystem.components.StatusTone
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdcode.data.Project
import com.opdcode.engine.agent.ProjectKind
import com.opdcode.engine.files.FileRuleException
import com.opdcode.run.ActiveRun
import com.opdcode.ui.common.ConfirmDialog
import com.opdcode.ui.common.LocalGraph
import com.opdcode.ui.common.LocalMessages
import com.opdcode.ui.common.ProjectCover
import com.opdcode.ui.common.Quiet
import com.opdcode.ui.common.TextDialog
import com.opdcode.ui.common.timeAgo
import com.opdcode.ui.workspace.CHAT_GOES
import com.opdcode.ui.workspace.PROJECT_GOES
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One project as a picture of its page, with its name, its age and what is going on in it. */
@Composable
fun ProjectCard(project: Project, run: ActiveRun?, modifier: Modifier = Modifier, onOpen: () -> Unit) {
    OpdCard(modifier, onClick = onOpen) {
        Box {
            ProjectCover(project, Modifier.fillMaxWidth().aspectRatio(4f / 3f))
            if (run != null) StatusPill(run.doing, if (run.waiting) StatusTone.Success else StatusTone.Active, Modifier.align(Alignment.BottomStart).padding(OpdSpacing.sm))
        }
        Row(Modifier.padding(start = OpdSpacing.md, top = OpdSpacing.xs, bottom = OpdSpacing.xs), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(project.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (project.pinned) Icon(Icons.Filled.PushPin, contentDescription = "Pinned", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(end = OpdSpacing.xs).size(14.dp))
                    Quiet(timeAgo(project.updated))
                }
            }
            CardMenu(project)
        }
    }
}

/** One chat outside any project: its first words, its age and whether an answer is on its way. */
@Composable
fun ChatRow(chat: Project, run: ActiveRun?, modifier: Modifier = Modifier, onOpen: () -> Unit) {
    OpdCard(modifier, onClick = onOpen) {
        Row(Modifier.padding(start = OpdSpacing.lg, top = OpdSpacing.xs, bottom = OpdSpacing.xs), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(chat.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (chat.pinned) Icon(Icons.Filled.PushPin, contentDescription = "Pinned", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(end = OpdSpacing.xs).size(14.dp))
                    Quiet(run?.doing ?: timeAgo(chat.updated))
                }
            }
            CardMenu(chat)
        }
    }
}

@Composable
private fun CardMenu(project: Project) {
    val graph = LocalGraph.current
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    val chat = project.kind == ProjectKind.CHAT
    var open by remember { mutableStateOf(false) }
    var renaming by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }

    @Composable
    fun entry(text: String, action: () -> Unit) = DropdownMenuItem({ Text(text) }, onClick = {
        open = false
        action()
    })
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Outlined.MoreVert, contentDescription = "Options for ${project.name}") }
        DropdownMenu(open, { open = false }) {
            entry(if (project.pinned) "Unpin" else "Pin to the top") { graph.projects.update(project.id) { it.copy(pinned = !it.pinned) } }
            entry("Rename") { renaming = true }
            if (!chat) entry("Duplicate") {
                scope.launch {
                    val copied = withContext(Dispatchers.IO) {
                        try {
                            graph.projects.duplicate(project.id) != null
                        } catch (e: IOException) {
                            false
                        } catch (e: FileRuleException) {
                            false
                        }
                    }
                    messages(if (copied) "${project.name} duplicated" else "The phone could not copy this project")
                }
            }
            entry("Delete") { deleting = true }
        }
    }
    if (renaming) TextDialog(if (chat) "Rename chat" else "Rename project", "Name", project.name, "Rename", { renaming = false }) { name -> graph.projects.update(project.id) { it.copy(name = name) } }
    if (deleting) {
        ConfirmDialog(
            "Delete ${project.name}?", if (chat) CHAT_GOES else PROJECT_GOES, "Delete",
            {
                graph.deleteProject(project.id)
                messages("${project.name} deleted")
            },
            { deleting = false }, destructive = true,
        )
    }
}
