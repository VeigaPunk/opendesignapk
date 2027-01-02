package com.opdcode.ui.projects

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Casino
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.components.OpdSegmentedChoice
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.voice.ui.VoiceButton
import com.opdcode.AppGraph
import com.opdcode.data.ModelRef
import com.opdcode.data.projectName
import com.opdcode.engine.agent.ProjectKind
import com.opdcode.engine.assets.Template
import com.opdcode.engine.files.FileRuleException
import com.opdcode.engine.files.ProjectZip
import com.opdcode.engine.skills.SlashCommands
import com.opdcode.run.ofProject
import com.opdcode.ui.catalogue.DesignSystemPicker
import com.opdcode.ui.catalogue.TemplatePicker
import com.opdcode.ui.common.LocalGraph
import com.opdcode.ui.common.LocalMessages
import com.opdcode.ui.common.OpdBar
import com.opdcode.ui.common.Quiet
import com.opdcode.ui.common.SearchField
import com.opdcode.ui.common.TemplateCover
import com.opdcode.ui.models.ModelPicker
import com.opdcode.ui.skills.SlashMenu
import com.opdcode.ui.skills.rememberField
import com.opdcode.ui.usage.UsageStrip
import com.opdcode.ui.workspace.ChoiceChips
import com.opdcode.ui.workspace.rememberNotificationRequest
import java.io.IOException
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The choices a project starts with. */
enum class Choosing { NOTHING, MODEL, SYSTEM, TEMPLATE }

/** With fewer projects than this the list is short enough to look through. */
private const val SEARCH_FROM = 7

/** The latest chats; the others are one tap away, so that they do not push the projects off the screen. */
private const val CHATS_SHOWN = 3

/** The grid keeps half of the side margin and every card the other half, so the gaps between cards come out even. */
private val EDGE = OpdSpacing.sm
private val SIDE = OpdSpacing.sm

/**
 * The first screen: ask something or say what to make, start from a picture of something close to it, or go
 * on with a chat or a project. What is typed opens a chat outside any project unless the person picks what to
 * build, and everything a new project needs has a sensible default, so one sentence is enough.
 */
@Composable
fun HomeScreen(
    onOpen: (String) -> Unit, onSettings: () -> Unit, onKeys: () -> Unit, onAddKey: () -> Unit, onGitHub: () -> Unit, onDrive: () -> Unit,
    onSkills: () -> Unit,
) {
    val graph = LocalGraph.current
    val messages = LocalMessages.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val grid = rememberLazyGridState()
    val askForNotifications = rememberNotificationRequest()
    val all by graph.projects.projects.collectAsState()
    // A thread is shown inside its project.
    val projects = remember(all) { all.filter { it.thread == null } }
    val active by graph.runs.active.collectAsState()
    val keys by graph.keys.keys.collectAsState()

    var request by rememberSaveable { mutableStateOf("") }
    var kind by rememberSaveable { mutableStateOf(ProjectKind.CHAT) }
    var system by rememberSaveable { mutableStateOf<String?>(null) }
    var template by rememberSaveable { mutableStateOf<String?>(null) }
    var keyId by rememberSaveable { mutableStateOf<String?>(null) }
    var modelId by rememberSaveable { mutableStateOf<String?>(null) }
    var choosing by rememberSaveable { mutableStateOf(Choosing.NOTHING) }
    var startAfterModel by rememberSaveable { mutableStateOf(false) }
    var search by rememberSaveable { mutableStateOf("") }
    var allChats by rememberSaveable { mutableStateOf(false) }
    // Until one is picked here, the model used last; a key added a moment ago counts too.
    val model = keyId?.takeIf { id -> keys.any { it.id == id && it.enabled } }?.let { key -> modelId?.let { ModelRef(key, it) } } ?: remember(keys) { usableModel(graph) }

    /** A project is not named after the skill it starts with, unless there is nothing else. */
    fun nameOf(text: String): String {
        val called = SlashCommands.read(text, graph.skills.skills.value)
        return called.rest.ifEmpty { called.skills.firstOrNull()?.name?.replace('-', ' ') ?: text }
    }

    fun start(with: ModelRef) {
        val project = graph.projects.create(projectName(nameOf(request)), system.ifWeb(kind), template.ifWeb(kind), with, kind)
        graph.settings.used(with)
        graph.runs.session(project.id).send(request.trim())
        request = ""
        template = null
        askForNotifications()
        onOpen(project.id)
    }

    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val project = graph.projects.create(fileName(context, uri), system.ifWeb(kind), template.ifWeb(kind), model, kind.orWeb())
        scope.launch {
            val problem = withContext(Dispatchers.IO) {
                try {
                    val input = context.contentResolver.openInputStream(uri) ?: throw IOException("the file could not be opened")
                    val folder = graph.projects.folder(project.id)
                    val result = input.use { ProjectZip.import(it, folder.files) }
                    folder.versions.save("Imported")
                    if (result.skipped.isEmpty()) null else "Imported ${result.imported} files. Skipped ${result.skipped.size} with unsafe names."
                } catch (e: FileRuleException) {
                    graph.deleteProject(project.id)
                    e.message
                } catch (e: IOException) {
                    graph.deleteProject(project.id)
                    "This file could not be read: ${e.message}"
                } catch (e: RuntimeException) {
                    graph.deleteProject(project.id)
                    "This file could not be imported: ${e.message.orEmpty()}"
                }
            }
            problem?.let { messages(it) }
            if (graph.projects.get(project.id) != null) onOpen(project.id)
        }
    }

    when (choosing) {
        Choosing.MODEL -> return ModelPicker(
            model,
            onPick = {
                keyId = it.keyId
                modelId = it.modelId
                choosing = Choosing.NOTHING
                if (startAfterModel) start(it)
            },
            onBack = { choosing = Choosing.NOTHING }, onAddKey = onAddKey, onOpenKeys = onKeys,
        )
        Choosing.SYSTEM -> return DesignSystemPicker(
            system,
            onPick = {
                system = it
                choosing = Choosing.NOTHING
            },
            onBack = { choosing = Choosing.NOTHING },
        )
        Choosing.TEMPLATE -> return TemplatePicker(
            template,
            onPick = {
                template = it
                if (it != null) kind = ProjectKind.WEB
                choosing = Choosing.NOTHING
            },
            onBack = { choosing = Choosing.NOTHING },
        )
        Choosing.NOTHING -> Unit
    }

    /** Takes a template with its example request, unless the person has already written their own. */
    fun take(next: Template) {
        val own = request.isNotBlank() && graph.catalogue.index.templates.none { it.starter == request }
        if (template == next.id) {
            template = null
            if (!own) request = ""
        } else {
            template = next.id
            kind = ProjectKind.WEB
            if (!own) request = next.starter
        }
    }

    /** Fills in an example nobody had to think of, and never the one that is already there. */
    fun surprise() {
        if (kind == ProjectKind.WEB) another(graph.catalogue.index.templates, template?.let(graph.catalogue::template))?.let(::take)
        else another(IDEAS, request)?.let { request = it }
    }

    val written = request.isNotBlank() && request !in IDEAS && graph.catalogue.index.templates.none { it.starter == request }
    val (chats, built) = projects.partition { it.kind == ProjectKind.CHAT }
    val words = search.trim().lowercase().split(' ')
    val shown = built.filter { project -> words.all { it in project.name.lowercase() } }
    Scaffold(
        topBar = {
            OpdBar("OPD Code", grid.canScrollBackward, onBack = null) {
                IconButton(onClick = onSettings) { Icon(Icons.Outlined.Settings, contentDescription = "Settings and keys") }
                HomeMenu(
                    onEmpty = { onOpen(graph.projects.create("New project", system.ifWeb(kind), template.ifWeb(kind), model, kind.orWeb()).id) },
                    onImport = { import.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) },
                    onGitHub = onGitHub, onDrive = onDrive,
                )
            }
        },
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        LazyVerticalGrid(
            columns = GridCells.Adaptive(156.dp), state = grid, modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(),
            contentPadding = PaddingValues(start = EDGE, end = EDGE, bottom = OpdSpacing.xxl),
        ) {
            wide("compose") {
                Centered {
                    Text(
                        if (kind == ProjectKind.CHAT) "What is on your mind?" else "What should we make?", style = MaterialTheme.typography.headlineLarge,
                        modifier = Modifier.padding(top = OpdSpacing.sm, bottom = OpdSpacing.lg).semantics { heading() },
                    )
                    Request(request, { request = it }, kind, { kind = it }, onSurprise = if (written || kind == ProjectKind.CHAT) null else ::surprise, canStart = request.isNotBlank(), onSkills = onSkills, onStart = {
                        if (model != null) {
                            start(model)
                        } else {
                            startAfterModel = true
                            choosing = Choosing.MODEL
                        }
                    }) {
                        ChoiceChips(
                            model = model, system = system, template = template, web = kind == ProjectKind.WEB,
                            onModel = {
                                startAfterModel = false
                                choosing = Choosing.MODEL
                            },
                            onSystem = { choosing = Choosing.SYSTEM }, onTemplate = { choosing = Choosing.TEMPLATE },
                            onSkill = { request = "/$it $request" }, onSkills = onSkills,
                            surface = MaterialTheme.colorScheme.surfaceContainer,
                        )
                    }
                }
            }
            if (kind != ProjectKind.CODE) {
                wide("templates") {
                    Column(Modifier.bleed(EDGE)) {
                        ShelfTitle("Start from a template", "See all") { choosing = Choosing.TEMPLATE }
                        TemplateShelf(graph.catalogue.index.templates, template, ::take)
                    }
                }
            } else {
                wide("ideas") {
                    Centered {
                        Text("Try one of these", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = OpdSpacing.xl, bottom = OpdSpacing.sm).semantics { heading() })
                        Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) { IDEAS.forEach { idea -> Idea(idea) { request = idea } } }
                    }
                }
            }
            if (keys.any { it.enabled }) wide("usage") { UsageStrip(onKeys, Modifier.padding(start = SIDE, end = SIDE, top = OpdSpacing.xl)) }
            if (chats.isNotEmpty()) {
                wide("chats") {
                    Row(Modifier.fillMaxWidth().padding(start = SIDE, top = OpdSpacing.xl, bottom = OpdSpacing.sm), verticalAlignment = Alignment.CenterVertically) {
                        Text("Your chats", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f).semantics { heading() })
                        if (chats.size > CHATS_SHOWN) TextButton(onClick = { allChats = !allChats }) { Text(if (allChats) "Show fewer" else "Show all ${chats.size}") }
                    }
                }
                items(if (allChats) chats else chats.take(CHATS_SHOWN), key = { it.id }, span = { GridItemSpan(maxLineSpan) }) { chat ->
                    ChatRow(chat, active.firstOrNull { it.projectId == chat.id }, Modifier.animateItem().padding(horizontal = SIDE, vertical = OpdSpacing.xs)) { onOpen(chat.id) }
                }
            }
            if (built.isNotEmpty()) {
                wide("projects") {
                    Column(Modifier.padding(horizontal = SIDE)) {
                        Text("Your projects", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = OpdSpacing.xl, bottom = OpdSpacing.md).semantics { heading() })
                        if (built.size >= SEARCH_FROM) SearchField(search, { search = it }, "Search projects", Modifier.padding(bottom = OpdSpacing.md))
                        if (shown.isEmpty()) Quiet("No project has that name.")
                    }
                }
                items(shown, key = { it.id }) { project ->
                    ProjectCard(project, active.ofProject(project.id), Modifier.animateItem().padding(OpdSpacing.sm)) { onOpen(project.id) }
                }
            }
        }
    }
}

private fun LazyGridScope.wide(key: String, content: @Composable () -> Unit) = item(key = key, span = { GridItemSpan(maxLineSpan) }) { content() }

/** Lets a row that scrolls sideways reach the screen's edges in spite of the grid's margin. */
private fun Modifier.bleed(by: Dp) = layout { measurable, constraints ->
    val extra = by.roundToPx()
    val wide = measurable.measure(constraints.copy(minWidth = constraints.maxWidth + 2 * extra, maxWidth = constraints.maxWidth + 2 * extra))
    layout(constraints.maxWidth, wide.height) { wide.place(-extra, 0) }
}

/** Keeps text and fields at a readable width on a tablet. */
@Composable
private fun Centered(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = SIDE)) { content() }
    }
}

/** The one thing this screen is for: a sentence, the choices that shape it, and the button. */
@Composable
private fun Request(
    text: String, onText: (String) -> Unit, kind: ProjectKind, onKind: (ProjectKind) -> Unit, onSurprise: (() -> Unit)?, canStart: Boolean,
    onSkills: () -> Unit, onStart: () -> Unit, chips: @Composable () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var field by rememberField(text)
    Surface(color = scheme.surfaceContainer, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
        Column {
            TextField(
                value = field,
                onValueChange = {
                    field = it
                    if (it.text != text) onText(it.text)
                },
                modifier = Modifier.fillMaxWidth(), minLines = 3, maxLines = 10,
                placeholder = {
                    Text(
                        when (kind) {
                            ProjectKind.CHAT -> "Ask anything, or say what to build"
                            ProjectKind.WEB -> "Describe a page or an app: who it is for, what is on it, how it should feel"
                            ProjectKind.CODE -> "Describe a script, a game, a bot or a library, in any language"
                        },
                    )
                },
                trailingIcon = {
                    Column {
                        // Gone once the person has written something of their own, so a tap cannot replace it.
                        onSurprise?.let { IconButton(onClick = it) { Icon(Icons.Outlined.Casino, contentDescription = "Surprise me with an idea") } }
                        VoiceButton(text, onText)
                    }
                },
                textStyle = MaterialTheme.typography.bodyLarge,
                keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                ),
            )
            SlashMenu(text, onText, onSkills, Modifier.padding(horizontal = OpdSpacing.md, vertical = OpdSpacing.xs))
            Box(Modifier.padding(horizontal = OpdSpacing.md)) { chips() }
            Row(
                Modifier.fillMaxWidth().padding(OpdSpacing.md), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(OpdSpacing.md),
            ) {
                OpdSegmentedChoice(KINDS.map { it.second }, KINDS.indexOfFirst { it.first == kind }, { onKind(KINDS[it].first) }, Modifier.weight(1f), track = scheme.surfaceContainerHigh)
                FilledIconButton(onClick = onStart, enabled = canStart, modifier = Modifier.size(56.dp)) {
                    Icon(Icons.Outlined.ArrowUpward, contentDescription = if (kind == ProjectKind.CHAT) "Send" else "Build it")
                }
            }
        }
    }
}

@Composable
private fun ShelfTitle(title: String, action: String, onAction: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = EDGE + SIDE, end = OpdSpacing.sm, top = OpdSpacing.lg), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f).semantics { heading() })
        TextButton(onClick = onAction) { Text(action) }
    }
}

@Composable
private fun TemplateShelf(templates: List<Template>, selected: String?, onPick: (Template) -> Unit) {
    // The most telling pictures first; the full list keeps the catalogue's order.
    val shelf = remember(templates) { templates.sortedBy { template -> SHELF.indexOf(template.id).let { if (it < 0) SHELF.size else it } } }
    LazyRow(contentPadding = PaddingValues(horizontal = EDGE + SIDE, vertical = OpdSpacing.xs), horizontalArrangement = Arrangement.spacedBy(OpdSpacing.md)) {
        items(shelf, key = { it.id }) { template ->
            val chosen = template.id == selected
            Surface(
                onClick = { onPick(template) }, color = Color.Transparent, shape = MaterialTheme.shapes.medium,
                modifier = Modifier.width(196.dp).semantics { this.selected = chosen },
            ) {
                Column {
                    TemplateCover(
                        template.id,
                        Modifier.fillMaxWidth().aspectRatio(4f / 3f).clip(MaterialTheme.shapes.medium)
                            .border(if (chosen) 3.dp else 1.dp, if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.medium),
                    )
                    Text(
                        template.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = OpdSpacing.xs, vertical = OpdSpacing.sm),
                    )
                }
            }
        }
    }
}

@Composable
private fun Idea(text: String, onUse: () -> Unit) {
    Surface(onClick = onUse, shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.heightIn(min = OpdSpacing.touchTarget).padding(OpdSpacing.lg))
    }
}

@Composable
private fun HomeMenu(onEmpty: () -> Unit, onImport: () -> Unit, onGitHub: () -> Unit, onDrive: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Outlined.MoreVert, contentDescription = "More ways to start") }
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem({ Text("Start with an empty project") }, onClick = {
                open = false
                onEmpty()
            })
            DropdownMenuItem({ Text("Import a project from a zip file") }, onClick = {
                open = false
                onImport()
            })
            DropdownMenuItem({ Text("Bring in a repository from GitHub") }, onClick = {
                open = false
                onGitHub()
            })
            DropdownMenuItem({ Text("Bring in a zip from Google Drive") }, onClick = {
                open = false
                onDrive()
            })
        }
    }
}

private val KINDS = listOf(ProjectKind.CHAT to "Chat", ProjectKind.WEB to "Website", ProjectKind.CODE to "Any code")
private val SHELF = listOf("gamified-app", "waitlist-page", "simple-deck", "webgl-experience", "magazine-poster", "motion-frames", "mobile-onboarding", "web-prototype-taste-brutalist", "mobile-app", "kami-landing", "dashboard", "contact-widget")
private val IDEAS = listOf(
    "A Python script that reads expenses from a CSV file, adds them up per month and draws a chart",
    "A snake game in JavaScript that keeps the high score",
    "A Kotlin Android app that reminds me to drink water",
)

/** One of [all] at random, but not [now]. */
internal fun <T> another(all: List<T>, now: T?, random: Random = Random.Default): T? = all.filter { it != now }.randomOrNull(random)

/** Design choices belong to websites; a code project or a chat starts without them. */
private fun String?.ifWeb(kind: ProjectKind): String? = takeIf { kind == ProjectKind.WEB }

/** What starts without a request is a project, never an empty chat. */
private fun ProjectKind.orWeb(): ProjectKind = if (this == ProjectKind.CHAT) ProjectKind.WEB else this

/** The model used last, unless its key is gone or off. */
private fun usableModel(graph: AppGraph): ModelRef? {
    val enabled = graph.keys.keys.value.filter { it.enabled }.map { it.id }.toSet()
    return graph.settings.settings.value.recents.firstOrNull { it.keyId in enabled }
}

private fun fileName(context: android.content.Context, uri: Uri): String {
    val columns = arrayOf(android.provider.OpenableColumns.DISPLAY_NAME)
    val name = runCatching {
        context.contentResolver.query(uri, columns, null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()
    return name?.substringBeforeLast('.')?.ifBlank { null } ?: "Imported project"
}
