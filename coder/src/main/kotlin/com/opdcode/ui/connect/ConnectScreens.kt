package com.opdcode.ui.connect

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.opdapk.core.connect.GitHub
import com.opdapk.core.connect.Outcome
import com.opdapk.core.connect.Problem
import com.opdapk.core.connect.Service
import com.opdapk.core.connect.Transfer
import com.opdapk.core.connect.ui.ConnectionList
import com.opdapk.core.connect.ui.DrivePicker
import com.opdapk.core.connect.ui.RepositoryPicker
import com.opdapk.core.connect.ui.ServicePage
import com.opdapk.core.connect.ui.SwitchRow
import com.opdapk.core.connect.ui.TransferProgress
import com.opdapk.core.connect.ui.isConnected
import com.opdapk.core.connect.ui.rememberPhone
import com.opdapk.core.designsystem.components.OpdSegmentedChoice
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdcode.connect.PushPlan
import com.opdcode.data.ProjectLinks
import com.opdcode.ui.common.LocalGraph
import com.opdcode.ui.common.LocalMessages
import com.opdcode.ui.common.OpdBar
import com.opdcode.ui.common.Quiet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What this app connects to. */
val SERVICES = listOf(Service.GITHUB, Service.DRIVE)

/** A bar and a column that scrolls, at a width that stays readable on a tablet. */
@Composable
private fun Page(title: String, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {}, margin: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    val scroll = rememberScrollState()
    Scaffold(topBar = { OpdBar(title, scroll.canScrollBackward, onBack, actions = actions) }, contentWindowInsets = WindowInsets.safeDrawing) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding().verticalScroll(scroll), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = if (margin) OpdSpacing.lg else 0.dp, vertical = OpdSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.lg), content = content,
            )
        }
    }
}

@Composable
fun ConnectionsScreen(onBack: () -> Unit, onOpen: (Service) -> Unit) {
    val graph = LocalGraph.current
    val settings by graph.settings.settings.collectAsState()
    Page("Connections", onBack, margin = false) {
        ConnectionList(graph.connections, SERVICES, onOpen)
        Quiet(
            "While an account is connected, the model can use it in your projects. " + if (settings.allowEverything) {
                "It does so without asking, because “Always allow everything” is on in Settings."
            } else {
                "It asks you before it changes anything on GitHub, saves to Drive or looks into your Drive."
            },
            Modifier.padding(horizontal = OpdSpacing.lg),
        )
    }
}

@Composable
fun ConnectionScreen(service: Service, onBack: () -> Unit) {
    val graph = LocalGraph.current
    Page(service.label, onBack) { ServicePage(service, graph.connections, graph.signIn, rememberPhone()) }
}

/** Shows [content] once [service] is connected, and the sign-in until then, so that nobody has to look for it. */
@Composable
private fun Connected(service: Service, title: String, onBack: () -> Unit, content: @Composable () -> Unit) {
    val graph = LocalGraph.current
    if (isConnected(graph.connections, service) == true) content() else Page(title, onBack) { ServicePage(service, graph.connections, graph.signIn, rememberPhone()) }
}

@Composable
private fun Line(label: String, value: String, enabled: Boolean, hint: String? = null, onChange: (String) -> Unit) = OutlinedTextField(
    value = value, onValueChange = onChange, enabled = enabled, singleLine = true, modifier = Modifier.fillMaxWidth(), label = { Text(label) },
    supportingText = if (hint == null) null else ({ Text(hint) }), keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
)

/** Sends the project's files to a repository, a new one or one that exists. */
@Composable
fun PushScreen(projectId: String, onBack: () -> Unit) = Connected(Service.GITHUB, "Push to GitHub", onBack) {
    val graph = LocalGraph.current
    val project = remember(projectId) { graph.projects.get(projectId) } ?: return@Connected
    val name = "push $projectId"
    val transfers by graph.cloud.transfers.state.collectAsState()
    val transfer = transfers[name]
    val busy = transfer is Transfer.Running
    // Null until the last target was read from the disk; then the fields start with it.
    val links by produceState<ProjectLinks?>(null, projectId, busy) { if (!busy) value = withContext(Dispatchers.IO) { graph.cloud.links(projectId) } }
    var picking by rememberSaveable { mutableStateOf(false) }
    var new by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var newName by rememberSaveable { mutableStateOf(GitHub.repositoryName(project.name)) }
    var private by rememberSaveable { mutableStateOf(true) }
    var repository by rememberSaveable { mutableStateOf<String?>(null) }
    var branch by rememberSaveable { mutableStateOf<String?>(null) }
    // A thread goes to its own branch to be looked at there.
    var message by rememberSaveable { mutableStateOf(if (project.thread == null) "" else project.name) }
    var pullRequest by rememberSaveable { mutableStateOf(project.thread != null) }
    val known = links ?: return@Connected Page("Push to GitHub", onBack) { LinearProgressIndicator(Modifier.fillMaxWidth()) }

    if (picking) {
        Scaffold(topBar = { OpdBar("Pick a repository", scrolled = false, onBack = { picking = false }) }, contentWindowInsets = WindowInsets.safeDrawing) { padding ->
            RepositoryPicker(graph.connections.github, onlyMine = true, onPick = {
                repository = it.name
                branch = known.github?.takeIf { last -> last.repository == it.name }?.branch ?: it.branch
                picking = false
            }, Modifier.padding(padding).consumeWindowInsets(padding).imePadding())
        }
        return@Connected
    }

    val create = new ?: (known.github == null)
    val target = repository ?: known.github?.repository
    val into = branch ?: known.github?.branch.orEmpty()
    fun push(overwrite: Boolean) {
        val plan = PushPlan(if (create) newName else target.orEmpty(), create, private, if (create) "" else into, message.trim(), pullRequest && !create, overwrite)
        graph.cloud.start(name, "Pushing to GitHub") { graph.cloud.push(projectId, plan) }
    }
    LaunchedEffect(transfer) {
        if (transfer is Transfer.Done) {
            new = null
            repository = null
            branch = null
            message = ""
        }
    }

    Page("Push to GitHub", onBack) {
        OpdSegmentedChoice(listOf("New repository", "Existing one"), if (create) 0 else 1, { new = it == 0 })
        if (create) {
            Line("Name", newName, !busy, "It becomes ${GitHub.repositoryName(newName)} in your account") { newName = it }
            SwitchRow("Private", "Only you and people you invite can see it", private, !busy) { private = it }
        } else {
            OutlinedButton(onClick = { picking = true }, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text(target ?: "Pick a repository") }
            if (target != null) {
                Line("Branch", into, !busy, "A branch that does not exist yet is made. Leave it empty for the main one.") { branch = it.filterNot(Char::isWhitespace) }
                SwitchRow("Open a pull request", "When the branch is not the repository's main one", pullRequest, !busy) { pullRequest = it }
            }
        }
        OutlinedTextField(
            value = message, onValueChange = { message = it }, enabled = !busy, modifier = Modifier.fillMaxWidth(), minLines = 2, maxLines = 6,
            label = { Text("What changed") }, placeholder = { Text("Update from OPD Code") }, keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences),
        )
        TransferProgress(transfer, rememberPhone(), onCancel = null)
        Button(
            onClick = { push(overwrite = false) }, enabled = !busy && (if (create) newName.isNotBlank() else target != null), modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
        ) { Text(if (create) "Create it and push" else "Push") }
        if (transfer is Transfer.Failed && transfer.problem == Problem.CONFLICT && !create) {
            TextButton(onClick = { push(overwrite = true) }, modifier = Modifier.heightIn(min = OpdSpacing.touchTarget)) { Text("Replace them with the files on this phone") }
        }
        Quiet("Only files that changed are sent. Files that are in the repository but were never in this project stay as they are.")
    }
}

/** Saves the project as a zip in Drive. */
@Composable
fun SaveToDriveScreen(projectId: String, onBack: () -> Unit) = Connected(Service.DRIVE, "Save to Google Drive", onBack) {
    val graph = LocalGraph.current
    val project = remember(projectId) { graph.projects.get(projectId) } ?: return@Connected
    val name = "save $projectId"
    val transfers by graph.cloud.transfers.state.collectAsState()
    val transfer = transfers[name]
    Page("Save to Google Drive", onBack) {
        Text("${project.name}.zip", style = MaterialTheme.typography.titleMedium)
        Quiet("All files of the project go as one zip into the folder ${graph.connections.appName} in your Drive. The next time replaces it, and Drive keeps the older versions for 30 days.")
        TransferProgress(transfer, rememberPhone()) { graph.cloud.transfers.forget(name) }
        Button(
            onClick = { graph.cloud.start(name, "Saving to Google Drive") { progress -> graph.cloud.saveToDrive(projectId, progress) } },
            enabled = transfer !is Transfer.Running, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
        ) { Text("Save") }
    }
}

/** A repository as a new project. */
@Composable
fun FromGitHubScreen(onOpen: (String) -> Unit, onBack: () -> Unit) = Connected(Service.GITHUB, "Bring in from GitHub", onBack) {
    val graph = LocalGraph.current
    Import("from github", "Bring in from GitHub", onOpen, onBack) { modifier ->
        RepositoryPicker(graph.connections.github, onlyMine = false, onPick = { repository ->
            graph.cloud.start("from github", "Bringing in ${repository.name}") { graph.cloud.bringIn(repository) }
        }, modifier)
    }
}

/** A zip from Drive as a new project, or any file into the project [projectId]. */
@Composable
fun FromDriveScreen(projectId: String?, onOpen: (String) -> Unit, onBack: () -> Unit) {
    val title = if (projectId == null) "Bring in a zip from Drive" else "Add a file from Drive"
    Connected(Service.DRIVE, title, onBack) {
        val graph = LocalGraph.current
        val name = "from drive ${projectId.orEmpty()}"
        Import(name, title, onOpen, onBack) { modifier ->
            DrivePicker(graph.connections.drive, accepts = { file -> projectId != null || file.name.endsWith(".zip", ignoreCase = true) || "zip" in file.mime }, onPick = { file ->
                graph.cloud.start(name, "Getting ${file.name}") { progress ->
                    if (projectId == null) graph.cloud.bringIn(file, progress) else graph.cloud.bringInto(projectId, file, null, progress).also { graph.runs.session(projectId).editFiles({}) {} }
                }
            }, modifier)
        }
    }
}

/** A picker, and in its place the transfer once something was picked. Leaves by itself when that worked. */
@Composable
private fun Import(name: String, title: String, onOpen: (String) -> Unit, onBack: () -> Unit, picker: @Composable (Modifier) -> Unit) {
    val graph = LocalGraph.current
    val messages = LocalMessages.current
    val transfers by graph.cloud.transfers.state.collectAsState()
    val transfer = transfers[name]
    fun leave(outcome: Outcome) {
        graph.cloud.transfers.forget(name)
        messages(outcome.text)
        outcome.opens?.let(onOpen) ?: onBack()
    }
    LaunchedEffect(transfer) { if (transfer is Transfer.Done) leave(transfer.outcome) }
    if (transfer == null) {
        Scaffold(topBar = { OpdBar(title, scrolled = false, onBack) }, contentWindowInsets = WindowInsets.safeDrawing) { padding -> picker(Modifier.padding(padding).consumeWindowInsets(padding).imePadding()) }
    } else {
        Page(title, onBack) {
            TransferProgress(transfer, rememberPhone()) { graph.cloud.transfers.forget(name) }
            if (transfer is Transfer.Failed) Button(onClick = { graph.cloud.transfers.forget(name) }, modifier = Modifier.heightIn(min = 52.dp)) { Text("Pick again") }
        }
    }
}
