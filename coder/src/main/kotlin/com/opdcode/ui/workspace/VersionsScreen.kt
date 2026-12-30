package com.opdcode.ui.workspace

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.History
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.components.OpdCard
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdcode.engine.files.FileRuleException
import com.opdcode.engine.files.Version
import com.opdcode.engine.files.VersionChange
import com.opdcode.ui.common.ConfirmDialog
import com.opdcode.ui.common.LocalGraph
import com.opdcode.ui.common.LocalMessages
import com.opdcode.ui.common.OpdBar
import com.opdcode.ui.common.Quiet
import com.opdcode.ui.common.timeAgo
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun VersionsScreen(projectId: String, onBack: () -> Unit) {
    val graph = LocalGraph.current
    val messages = LocalMessages.current
    val session = remember(projectId) { graph.runs.session(projectId) }
    val run by session.run.collectAsState()
    val revision by session.filesRevision.collectAsState()
    var problem by remember { mutableStateOf<String?>(null) }
    val versions by produceState<List<Pair<Version, VersionChange>>?>(null, revision) {
        val loaded: Result<List<Pair<Version, VersionChange>>> = withContext(Dispatchers.IO) {
            try {
                Result.success(session.versions.list().reversed().map { it to session.versions.changes(it) })
            } catch (e: FileRuleException) {
                Result.failure(e)
            } catch (e: IOException) {
                Result.failure(e)
            }
        }
        problem = loaded.exceptionOrNull()?.let { it.message.orEmpty().ifBlank { "The versions could not be read." } }
        value = loaded.getOrNull()
    }
    LaunchedEffect(problem) { problem?.let { messages(it) } }
    var going by remember { mutableStateOf<Version?>(null) }
    val list = rememberLazyListState()

    Scaffold(topBar = { OpdBar("Versions", list.canScrollBackward, onBack) }, contentWindowInsets = WindowInsets.safeDrawing) { padding ->
        val failed = problem
        if (failed != null) {
            EmptyState("Versions could not be read", failed, Icons.Outlined.History, modifier = Modifier.padding(padding).fillMaxSize())
            return@Scaffold
        }
        val shown = versions ?: return@Scaffold
        if (shown.isEmpty()) {
            EmptyState(
                "No versions yet", "Every request that changes files saves a version here, and so do your own edits.",
                Icons.Outlined.History, modifier = Modifier.padding(padding).fillMaxSize(),
            )
            return@Scaffold
        }
        LazyColumn(
            state = list, modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(OpdSpacing.lg, OpdSpacing.md, OpdSpacing.lg, OpdSpacing.xxl), verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        ) {
            items(shown, key = { it.first.id }) { (version, change) ->
                OpdCard {
                    Column(Modifier.padding(start = OpdSpacing.lg, top = OpdSpacing.md, end = OpdSpacing.sm, bottom = OpdSpacing.xs)) {
                        Text(version.label, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Quiet(changeText(change))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Quiet(timeAgo(version.time), Modifier.weight(1f))
                            if (version.id == shown.first().first.id) {
                                Quiet("Latest", Modifier.padding(OpdSpacing.md))
                            } else {
                                TextButton(onClick = { going = version }, enabled = !run.running, modifier = Modifier.heightIn(min = OpdSpacing.touchTarget)) { Text("Go back to this") }
                            }
                        }
                    }
                }
            }
        }
    }
    going?.let { version ->
        ConfirmDialog(
            "Go back to this version?", "The files become what they were then. What you have now stays in this list.", "Go back",
            onDismiss = { going = null }, onConfirm = { session.restore(version.id) { messages(it) } },
        )
    }
}

internal fun changeText(change: VersionChange): String {
    fun part(paths: List<String>, verb: String) = when (paths.size) {
        0 -> null
        1, 2 -> "$verb ${paths.joinToString(" and ")}"
        else -> "$verb ${paths.size} files"
    }
    return listOfNotNull(part(change.added, "Added"), part(change.changed, "changed"), part(change.removed, "removed"))
        .joinToString(", ").replaceFirstChar { it.uppercase() }.ifEmpty { "No changes" }
}
