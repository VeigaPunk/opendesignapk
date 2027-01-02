package com.opdcode.ui.workspace

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.theme.OpdFontFamily
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdcode.data.ThreadState
import com.opdcode.engine.files.DiffLine
import com.opdcode.engine.files.FileDiff
import com.opdcode.engine.files.FileRuleException
import com.opdcode.run.threadState
import com.opdcode.ui.Navigator
import com.opdcode.ui.Screen
import com.opdcode.ui.common.ConfirmDialog
import com.opdcode.ui.common.LocalGraph
import com.opdcode.ui.common.LocalMessages
import com.opdcode.ui.common.OpdBar
import com.opdcode.ui.common.Quiet
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** More lines of one file than this are left to the Code tab. */
private const val MOST_LINES = 400

/** With more files than this, each opens with a tap. */
private const val OPEN_AT_FIRST = 3

/** What a thread changed since its branch started, and what can be done with it. */
@Composable
fun ReviewScreen(threadId: String, navigator: Navigator) {
    val graph = LocalGraph.current
    val messages = LocalMessages.current
    val projects by graph.projects.projects.collectAsState()
    val active by graph.runs.active.collectAsState()
    val thread = projects.firstOrNull { it.id == threadId }
    val info = thread?.thread
    if (info == null) {
        LaunchedEffect(Unit) { if (navigator.current == Screen.Review(threadId)) navigator.back() }
        return
    }
    val session = remember(threadId) { graph.runs.session(threadId) }
    val revision by session.filesRevision.collectAsState()
    val files by produceState<List<FileDiff>?>(null, revision) {
        value = try {
            graph.threads.changes(threadId)
        } catch (e: FileRuleException) {
            messages(e.message.orEmpty())
            emptyList()
        } catch (e: IOException) {
            messages("The phone could not read this: ${e.message}")
            emptyList()
        }
    }
    val linked by produceState(false, info.parent) { value = withContext(Dispatchers.IO) { graph.cloud.links(info.parent).github != null } }
    var busy by remember { mutableStateOf(false) }
    var conflicts by rememberSaveable { mutableStateOf<List<String>?>(null) }
    var discarding by rememberSaveable { mutableStateOf(false) }
    var toggled by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val state = thread.threadState(active)
    val idle = !busy && state != ThreadState.WORKING && active.none { it.projectId == threadId }
    val list = rememberLazyListState()

    /** Goes on when the screen is closed meanwhile; [work] gives what to say, or null. */
    fun act(work: suspend () -> String?) {
        busy = true
        graph.scope.launch(Dispatchers.Main) {
            val said = try {
                work()
            } catch (e: FileRuleException) {
                e.message
            } catch (e: IOException) {
                "The phone could not save this: ${e.message}"
            }
            busy = false
            said?.let { messages(it) }
        }
    }

    fun back() {
        if (navigator.current == Screen.Review(threadId)) navigator.back()
    }

    fun merge() = act {
        val end = graph.threads.merge(threadId)
        if (end.conflicts.isEmpty()) {
            back()
            end.text
        } else {
            conflicts = end.conflicts
            null
        }
    }

    fun update() = act {
        val left = graph.threads.update(threadId)
        if (left.isEmpty()) "This thread has the project's newest files now" else {
            back()
            "The thread is settling ${left.joinToString()}"
        }
    }

    Scaffold(
        topBar = {
            OpdBar("Review changes", list.canScrollBackward, navigator::back, small = true) {
                ReviewMenu(
                    enabled = idle && info.worktree, hasChanges = !files.isNullOrEmpty(), linked = linked, onUpdate = ::update,
                    onPush = { navigator.open(Screen.Push(threadId)) }, onDiscard = { discarding = true },
                )
            }
        },
        bottomBar = {
            if (!files.isNullOrEmpty()) {
                Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                    Row(
                        Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)).padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.md),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(OpdSpacing.md),
                    ) {
                        Quiet(if (idle || busy) "Merging puts these changes into the project's files and resolves the thread." else "The thread is still working.", Modifier.weight(1f))
                        Button(onClick = ::merge, enabled = idle, modifier = Modifier.heightIn(min = OpdSpacing.touchTarget)) { Text("Merge") }
                    }
                }
            }
        },
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        val shown = files
        if (shown == null) {
            LinearProgressIndicator(Modifier.padding(padding).fillMaxWidth())
            return@Scaffold
        }
        if (shown.isEmpty()) {
            EmptyState("Nothing to review", "The files on ${info.branch} are the same as when the branch started.", Icons.Outlined.Check, modifier = Modifier.padding(padding).fillMaxSize())
            return@Scaffold
        }
        LazyColumn(state = list, modifier = Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(bottom = OpdSpacing.xxl)) {
            item {
                Column(Modifier.padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm)) {
                    Text(thread.name, style = MaterialTheme.typography.titleMedium)
                    Quiet("${info.branch} · ${fileCount(shown.size)} · +${shown.sumOf { it.added }} −${shown.sumOf { it.removed }}")
                }
            }
            shown.forEach { file ->
                val open = (shown.size <= OPEN_AT_FIRST) != (file.path in toggled)
                item(key = file.path) { FileHead(file, open) { toggled = if (file.path in toggled) toggled - file.path else toggled + file.path } }
                if (open) {
                    val lines = file.lines
                    if (lines == null) {
                        item { Quiet("This file has no text to compare.", Modifier.padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm)) }
                    } else {
                        items(lines.take(MOST_LINES)) { DiffRow(it) }
                        if (lines.size > MOST_LINES) item { Quiet("${lines.size - MOST_LINES} more lines. The Code tab has the whole file.", Modifier.padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm)) }
                    }
                }
            }
        }
    }
    conflicts?.let { paths ->
        ConfirmDialog(
            "Both sides changed the same lines", "Nothing was merged. The project's files changed in the same place as this thread: ${paths.joinToString()}. The thread can bring both together; then merge it again.",
            "Let the thread settle it", ::update, { conflicts = null },
        )
    }
    if (discarding) {
        ConfirmDialog("Discard these changes?", "The files on ${info.branch} are removed and the thread is resolved. Its chat stays. This cannot be undone.", "Discard", {
            act {
                graph.threads.discard(threadId)
                back()
                "The changes of “${thread.name}” are discarded"
            }
        }, { discarding = false }, destructive = true)
    }
}

@Composable
private fun ReviewMenu(enabled: Boolean, hasChanges: Boolean, linked: Boolean, onUpdate: () -> Unit, onPush: () -> Unit, onDiscard: () -> Unit) {
    var open by remember { mutableStateOf(false) }

    @Composable
    fun entry(text: String, enabled: Boolean, action: () -> Unit) = DropdownMenuItem({ Text(text) }, enabled = enabled, onClick = {
        open = false
        action()
    })
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Outlined.MoreVert, contentDescription = "Branch menu") }
        DropdownMenu(open, { open = false }) {
            entry("Update from the project", enabled, onUpdate)
            entry(if (linked) "Push and open a pull request" else "Push to GitHub", enabled && hasChanges, onPush)
            entry("Discard the changes", enabled && hasChanges, onDiscard)
        }
    }
}

@Composable
private fun FileHead(file: FileDiff, open: Boolean, onToggle: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(top = OpdSpacing.sm).background(scheme.surfaceContainer).clickable(role = Role.Button, onClickLabel = if (open) "Hide" else "Show", onClick = onToggle)
            .heightIn(min = OpdSpacing.touchTarget).padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
    ) {
        Column(Modifier.weight(1f)) {
            Text(file.path, style = MaterialTheme.typography.bodyMedium)
            Quiet(
                when (file.kind) {
                    FileDiff.Kind.ADDED -> "New file"
                    FileDiff.Kind.CHANGED -> "Changed"
                    FileDiff.Kind.REMOVED -> "Deleted"
                } + if (file.lines == null) "" else " · +${file.added} −${file.removed}",
            )
        }
        Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, contentDescription = null, modifier = Modifier.size(20.dp), tint = scheme.onSurfaceVariant)
    }
}

@Composable
private fun DiffRow(line: DiffLine) {
    val scheme = MaterialTheme.colorScheme
    val (sign, back) = when (line.kind) {
        DiffLine.Kind.ADDED -> "+" to scheme.primary.copy(alpha = 0.16f)
        DiffLine.Kind.REMOVED -> "−" to scheme.error.copy(alpha = 0.16f)
        DiffLine.Kind.SAME -> " " to Color.Transparent
        DiffLine.Kind.GAP -> "⋯" to scheme.surfaceContainerLow
    }
    val style = MaterialTheme.typography.bodySmall.copy(fontFamily = OpdFontFamily)
    Row(Modifier.fillMaxWidth().background(back).padding(end = OpdSpacing.sm)) {
        Text(if (line.number > 0) "${line.number}" else "", style = style, color = scheme.onSurfaceVariant, textAlign = TextAlign.End, modifier = Modifier.width(44.dp))
        Text(sign, style = style, color = scheme.onSurfaceVariant, textAlign = TextAlign.Center, modifier = Modifier.width(20.dp))
        Text(line.text.trimEnd('\r').ifEmpty { " " }, style = style, modifier = Modifier.weight(1f))
    }
}
