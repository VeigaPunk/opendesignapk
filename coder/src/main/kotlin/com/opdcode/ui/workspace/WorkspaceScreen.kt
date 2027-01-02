package com.opdcode.ui.workspace

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.components.OpdTab
import com.opdcode.data.ThreadInfo
import com.opdcode.data.ThreadState
import com.opdcode.data.threadsOf
import com.opdcode.engine.agent.ChatLog
import com.opdcode.engine.agent.ImageRef
import com.opdcode.engine.agent.ProjectKind
import com.opdcode.engine.files.FileEntry
import com.opdcode.engine.net.ErrorFix
import com.opdcode.engine.preview.Runner
import com.opdcode.run.Notices
import com.opdcode.run.canHaveThreads
import com.opdcode.run.threadState
import com.opdcode.ui.Navigator
import com.opdcode.ui.Screen
import com.opdcode.ui.catalogue.DesignSystemPicker
import com.opdcode.ui.catalogue.TemplatePicker
import com.opdcode.ui.common.ConfirmDialog
import com.opdcode.ui.common.LocalGraph
import com.opdcode.ui.common.LocalMessages
import com.opdcode.ui.common.OpdBar
import com.opdcode.ui.common.TextDialog
import com.opdcode.ui.models.ModelPicker
import com.opdcode.ui.own.UpdateBar
import com.opdcode.ui.projects.Choosing
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class Tab(val label: String) { CHAT("Chat"), PREVIEW("Preview"), CODE("Code"), THREADS("Threads") }

private val WIDE = 840.dp
internal const val PROJECT_GOES = "Its files, versions, threads and chat are removed from this phone. This cannot be undone."
internal const val THREAD_GOES = "Its branch and its chat are removed from this phone. What was not merged is lost. This cannot be undone."
internal const val CHAT_GOES = "Its messages are removed from this phone. This cannot be undone."

@Composable
fun WorkspaceScreen(projectId: String, navigator: Navigator) {
    val graph = LocalGraph.current
    val messages = LocalMessages.current
    val context = LocalContext.current
    val projects by graph.projects.projects.collectAsState()
    val project = projects.firstOrNull { it.id == projectId }
    if (project == null) {
        // A screen that is on its way out does not take the next one along.
        LaunchedEffect(Unit) { if (Screen.Workspace(projectId) in navigator.stack) navigator.reset(Screen.Projects) }
        return
    }
    val session = remember(projectId) { graph.runs.session(projectId) }
    val log by session.chat.collectAsState()
    val run by session.run.collectAsState()
    val settings by graph.settings.settings.collectAsState()
    val revision by session.filesRevision.collectAsState()
    val lists by graph.models.lists.collectAsState()
    val files by produceState(emptyList<FileEntry>(), session, revision) { value = withContext(Dispatchers.IO) { session.files.list() } }

    val active by graph.runs.active.collectAsState()
    val threads = remember(projects) { projects.threadsOf(projectId) }
    val info = project.thread
    val offers = remember(files) { Runner.offers(files.map { it.path }) }

    // A chat outside any project has nothing to preview until something is made in it.
    val chatOnly = project.kind == ProjectKind.CHAT && files.isEmpty()

    var tab by rememberSaveable { mutableStateOf(Tab.CHAT) }
    var text by rememberSaveable { mutableStateOf("") }
    var imageNames by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var choosing by rememberSaveable { mutableStateOf(Choosing.NOTHING) }
    var choosingForThreads by rememberSaveable { mutableStateOf(false) }
    var restyle by rememberSaveable { mutableStateOf<String?>(null) }
    var full by rememberSaveable { mutableStateOf(false) }
    var confirmingNewChat by rememberSaveable { mutableStateOf(false) }
    var selecting by rememberSaveable { mutableStateOf(false) }
    // What was unticked, so that parts that arrive meanwhile are in the selection.
    var unticked by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val items = remember(log, run.running) { chatItems(log ?: ChatLog(), run.running) }
    val copyable = remember(items) { items.copyable() }
    val ticked = copyable.filter { it.key !in unticked }
    val copy = rememberCopy()
    val tabStates = rememberSaveableStateHolder()
    val images = imageNames.map { ImageRef(it, "image/jpeg") }
    val askForNotifications = rememberNotificationRequest()
    val scope = graph.scope
    val controller = remember(session) {
        PreviewController(context, session.server) { picture ->
            // Drawn on the main thread, as a view must be; packed and written off it.
            scope.launch(Dispatchers.IO) {
                val jpeg = ByteArrayOutputStream().also { picture.compress(Bitmap.CompressFormat.JPEG, 86, it) }.toByteArray()
                graph.projects.setCover(projectId, jpeg)
            }
        }
    }
    DisposableEffect(controller) { onDispose { controller.destroy() } }
    LaunchedEffect(projectId, run.running) { Notices(context).clear(projectId) }

    if (choosingForThreads) {
        return ModelPicker(
            project.threadModel ?: project.model,
            onPick = { ref ->
                graph.projects.update(projectId) { it.copy(threadModel = ref) }
                choosingForThreads = false
            },
            onBack = { choosingForThreads = false }, onAddKey = { navigator.open(Screen.EditKey(null)) }, onOpenKeys = { navigator.open(Screen.Keys) },
        )
    }
    when (choosing) {
        Choosing.MODEL -> return ModelPicker(
            project.model,
            onPick = { ref ->
                graph.projects.update(projectId) { it.copy(model = ref) }
                graph.settings.used(ref)
                choosing = Choosing.NOTHING
            },
            onBack = { choosing = Choosing.NOTHING }, onAddKey = { navigator.open(Screen.EditKey(null)) },
            onOpenKeys = { navigator.open(Screen.Keys) },
        )
        Choosing.SYSTEM -> return DesignSystemPicker(
            project.designSystem,
            onPick = { id ->
                if (id != project.designSystem) restyle = graph.catalogue.system(id)?.name
                graph.projects.update(projectId) { it.copy(designSystem = id) }
                choosing = Choosing.NOTHING
            },
            onBack = { choosing = Choosing.NOTHING },
        )
        Choosing.TEMPLATE -> return TemplatePicker(
            project.template,
            onPick = { id ->
                graph.projects.update(projectId) { it.copy(template = id) }
                choosing = Choosing.NOTHING
            },
            onBack = { choosing = Choosing.NOTHING },
        )
        Choosing.NOTHING -> Unit
    }

    fun send(message: String) {
        if (project.model == null) {
            text = message
            choosing = Choosing.MODEL
            return
        }
        session.send(message.trim(), images)
        text = ""
        imageNames = emptyList()
        restyle = null
        tab = Tab.CHAT
        askForNotifications()
    }

    /** A chat is kept and a new one opened; in a project the files stay, so there the messages are cleared. */
    fun newChat() {
        if (!chatOnly) {
            confirmingNewChat = true
            return
        }
        val next = graph.projects.create("", null, null, project.model, ProjectKind.CHAT)
        navigator.back()
        navigator.open(Screen.Workspace(next.id))
    }

    fun startThread(task: String) {
        if ((project.threadModel ?: project.model) == null) {
            choosingForThreads = true
            return
        }
        askForNotifications()
        scope.launch(Dispatchers.IO) { graph.threads.start(projectId, task) }
    }

    fun fix(what: ErrorFix) = when (what) {
        ErrorFix.RETRY -> if (project.model == null) choosing = Choosing.MODEL else session.resume()
        ErrorFix.PICK_MODEL -> choosing = Choosing.MODEL
        ErrorFix.OPEN_KEYS -> navigator.open(project.model?.let { Screen.EditKey(it.keyId) }?.takeIf { key -> graph.keys.keys.value.any { it.id == key.keyId } } ?: Screen.Keys)
        ErrorFix.NEW_CHAT -> newChat()
    }

    fun copyChat(parts: List<ChatItem>) {
        if (copy(transcript(parts))) {
            selecting = false
            messages(if (parts.size == copyable.size) "The whole chat is copied" else if (parts.size == 1) "1 message copied" else "${parts.size} messages copied")
        }
    }

    val sharing = rememberSharing(session, project.name)
    BackHandler(enabled = tab != Tab.CHAT) { if (tab != Tab.PREVIEW || !controller.goBack()) tab = Tab.CHAT }
    BackHandler(enabled = selecting && copyable.isNotEmpty() && tab == Tab.CHAT) { selecting = false }
    BackHandler(enabled = full) { if (!controller.goBack()) full = false }

    if (full && controller.page != null) {
        FullScreenPage(controller) { full = false }
        return
    }

    Scaffold(
        topBar = {
            OpdBar(project.name, scrolled = false, onBack = navigator::back, small = true) {
                if (copyable.isNotEmpty() && !selecting) {
                    IconButton(onClick = {
                        unticked = emptyList()
                        selecting = true
                        tab = Tab.CHAT
                    }) { Icon(Icons.Outlined.SelectAll, contentDescription = "Select all messages") }
                }
                ProjectMenu(project.name, project.mayUseNetwork(settings), busy = run.running, hasFiles = files.isNotEmpty(), sharing,
                    onRename = { name -> graph.projects.update(projectId) { it.copy(name = name) } },
                    onOpen = navigator::open, projectId = projectId,
                    onNetwork = { allowed ->
                        graph.projects.update(projectId) { it.copy(allowNetwork = allowed, blockNetwork = !allowed) }
                        controller.load(revision)
                    },
                    onCopyChat = if (copyable.isEmpty()) null else ({ copyChat(copyable) }),
                    onNewChat = ::newChat, chatOnly = chatOnly, thread = info,
                    onResolve = { done -> scope.launch { if (done) graph.threads.resolve(projectId) else graph.threads.reopen(projectId) } },
                    onDelete = {
                        if (info == null) navigator.reset(Screen.Projects) else navigator.back()
                        graph.deleteProject(projectId)
                        messages("${project.name} deleted")
                    })
            }
        },
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        val chat: @Composable (Modifier) -> Unit = { modifier ->
            Column(modifier.imePadding()) {
                UpdateBar()
                ChatPane(
                    session, items, run, graph.catalogue.template(project.template)?.starter, Modifier.weight(1f),
                    onStarter = { text = it }, onFix = { fix(it) },
                    onUndo = { turn -> session.undo(turn) { messages(it) } },
                    result = if (offers.isEmpty()) null else if (project.kind == ProjectKind.CODE) "Open it" else "See the page",
                    onResult = { tab = Tab.PREVIEW }, chatOnly = chatOnly,
                    selected = if (selecting) ticked.map { it.key }.toSet() else null,
                    onSelect = { key -> unticked = if (key in unticked) unticked - key else unticked + key },
                    threads = threads, active = active, onThread = { navigator.open(Screen.Workspace(it)) },
                )
                if (selecting && copyable.isNotEmpty()) {
                    SelectionBar(
                        ticked.size, copyable.size, onAll = { all -> unticked = if (all) emptyList() else copyable.map { it.key } },
                        onCopy = { copyChat(ticked) }, onClose = { selecting = false },
                    )
                    return@Column
                }
                val model = remember(project.model, lists) { project.model?.let(graph.models::find) }
                Composer(
                    session, run, text, { text = it }, images, { added -> imageNames = added.map { it.name } }, canSee = model != null && model.vision != false,
                    suggestions = if (run.running || run.pause != null || offers.isEmpty() || log?.turns.isNullOrEmpty()) emptyList() else suggestions(project.kind, restyle), chatOnly = chatOnly,
                    onSkills = { navigator.open(Screen.Skills) },
                    chips = {
                        ChoiceChips(
                            project.model, project.designSystem, project.template, enabled = !run.running, web = project.kind == ProjectKind.WEB,
                            onModel = { choosing = Choosing.MODEL }, onSystem = { choosing = Choosing.SYSTEM }, onTemplate = { choosing = Choosing.TEMPLATE },
                            onSkill = { text = "/$it $text" }, onSkills = { navigator.open(Screen.Skills) },
                        )
                    },
                ) {
                    if (run.question != null) {
                        session.answer(text.trim())
                        text = ""
                    } else {
                        send(text)
                    }
                }
            }
        }
        val preview: @Composable (Modifier) -> Unit = { modifier -> PreviewPane(controller, files, revision, run.running, { path -> session.files.readText(path) }, ::send, onFull = { full = true }, modifier) }
        val code: @Composable (Modifier) -> Unit = { modifier ->
            CodePane(session, files, revision, run.running, sharing::shareFile, onShow = { path ->
                controller.open(revision, path)
                tab = Tab.PREVIEW
            }, modifier)
        }

        val sides = listOfNotNull(Tab.PREVIEW, Tab.CODE, Tab.THREADS.takeIf { project.canHaveThreads })
        val beside: @Composable (Tab, Modifier) -> Unit = { which, modifier ->
            when (which) {
                Tab.CHAT -> chat(modifier)
                Tab.PREVIEW -> preview(modifier)
                Tab.CODE -> code(modifier)
                Tab.THREADS -> ThreadsPane(
                    threads, active, remember(project.threadModel, project.model, lists) { (project.threadModel ?: project.model)?.let { graph.models.find(it).name } ?: "Pick a model" },
                    onOpen = { navigator.open(Screen.Workspace(it)) }, onStart = ::startThread, onModel = { choosingForThreads = true }, modifier,
                )
            }
        }
        val open = threads.count { it.thread?.state != ThreadState.RESOLVED }

        Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
            if (info != null) BranchBar(info, project.threadState(active)) { navigator.open(Screen.Review(projectId)) }
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                // A thread that was merged has no files until it goes on.
                if (chatOnly || info?.worktree == false) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) { chat(Modifier.widthIn(max = WIDE).fillMaxSize()) }
                } else if (maxWidth >= WIDE) {
                    Row(Modifier.fillMaxSize()) {
                        chat(Modifier.width(400.dp).fillMaxHeight())
                        VerticalDivider()
                        Column(Modifier.weight(1f)) {
                            val side = tab.takeIf { it in sides } ?: Tab.PREVIEW
                            Tabs(sides, side, project.kind, open) { tab = it }
                            tabStates.SaveableStateProvider(side.name) { beside(side, Modifier) }
                        }
                    }
                } else {
                    Column(Modifier.fillMaxSize()) {
                        Tabs(listOf(Tab.CHAT) + sides, tab, project.kind, open) { tab = it }
                        Box(Modifier.weight(1f)) { tabStates.SaveableStateProvider(tab.name) { beside(tab, if (tab == Tab.CHAT) Modifier.fillMaxSize() else Modifier) } }
                    }
                }
            }
        }
    }
    if (confirmingNewChat) ConfirmDialog("Start a new chat?", "The messages are cleared. Files and versions stay.", "Start new", {
        selecting = false
        session.newChat()
    }, { confirmingNewChat = false })
}

@Composable
private fun Tabs(tabs: List<Tab>, selected: Tab, kind: ProjectKind, threads: Int, onSelect: (Tab) -> Unit) {
    PrimaryTabRow(selectedTabIndex = tabs.indexOf(selected)) {
        tabs.forEach { tab -> OpdTab(selected = tab == selected, onClick = { onSelect(tab) }, label = if (tab == Tab.PREVIEW && kind == ProjectKind.CODE) "Run" else if (tab == Tab.THREADS && threads > 0) "${tab.label} $threads" else tab.label) }
    }
}

@Composable
private fun rememberSharing(session: com.opdcode.run.ProjectSession, name: String): Sharing {
    val context = LocalContext.current
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    val sharing = remember(session, name) { Sharing(context, session, name, scope) { messages(it) } }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri: Uri? -> uri?.let(sharing::saveZip) }
    sharing.pickPlace = { save.launch(it) }
    return sharing
}

@Composable
private fun ProjectMenu(
    name: String, allowNetwork: Boolean, busy: Boolean, hasFiles: Boolean, sharing: Sharing, onRename: (String) -> Unit, onOpen: (Screen) -> Unit, projectId: String,
    onNetwork: (Boolean) -> Unit, onCopyChat: (() -> Unit)?, onNewChat: () -> Unit, onDelete: () -> Unit, chatOnly: Boolean, thread: ThreadInfo?, onResolve: (Boolean) -> Unit,
) {
    val what = if (thread != null) "thread" else if (chatOnly) "chat" else "project"
    var open by remember { mutableStateOf(false) }
    var renaming by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    var allowing by rememberSaveable { mutableStateOf(false) }

    @Composable
    fun entry(text: String, enabled: Boolean = true, action: () -> Unit) = DropdownMenuItem({ Text(text) }, enabled = enabled, onClick = {
        open = false
        action()
    })
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Outlined.MoreVert, contentDescription = "${what.replaceFirstChar { it.uppercase() }} menu") }
        DropdownMenu(open, { open = false }) {
            if (thread?.worktree == true) {
                entry("Review changes") { onOpen(Screen.Review(projectId)) }
                HorizontalDivider()
            }
            if (!chatOnly && thread?.worktree != false) {
                entry("Save as zip", hasFiles && !busy) { sharing.pickPlace(sharing.zipName) }
                entry("Share as zip", hasFiles && !busy) { sharing.shareZip() }
                entry("Push to GitHub", hasFiles && !busy) { onOpen(Screen.Push(projectId)) }
                entry("Save to Google Drive", hasFiles && !busy) { onOpen(Screen.SaveToDrive(projectId)) }
                entry("Add a file from Drive", !busy) { onOpen(Screen.FromDrive(projectId)) }
                HorizontalDivider()
                entry("Versions") { onOpen(Screen.Versions(projectId)) }
                entry(if (allowNetwork) "Block network access" else "Allow network access", !busy) { if (allowNetwork) onNetwork(false) else allowing = true }
                HorizontalDivider()
            }
            entry("Copy the whole chat", onCopyChat != null) { onCopyChat?.invoke() }
            // The messages of a thread say what it is for.
            if (thread == null) entry("New chat", !busy) { onNewChat() }
            entry("Rename") { renaming = true }
            if (thread != null) (thread.state == ThreadState.RESOLVED).let { resolved -> entry(if (resolved) "Reopen" else "Mark as resolved") { onResolve(!resolved) } }
            entry("Delete $what") { deleting = true }
        }
    }
    if (renaming) TextDialog("Rename $what", "Name", name, "Rename", { renaming = false }, onConfirm = onRename)
    if (allowing) {
        ConfirmDialog(
            "Allow network access?",
            "Pages and programs of this project may then load pictures and data from any website, and send data there. Your keys stay out of reach either way.",
            "Allow", { onNetwork(true) }, { allowing = false },
        )
    }
    if (deleting) ConfirmDialog("Delete $name?", if (thread != null) THREAD_GOES else if (chatOnly) CHAT_GOES else PROJECT_GOES, "Delete", onDelete, { deleting = false }, destructive = true)
}
