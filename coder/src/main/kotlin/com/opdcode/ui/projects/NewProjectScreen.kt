package com.opdcode.ui.projects

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.components.OpdSegmentedChoice
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdcode.AppGraph
import com.opdcode.data.ModelRef
import com.opdcode.data.projectName
import com.opdcode.engine.agent.ProjectKind
import com.opdcode.engine.files.FileRuleException
import com.opdcode.engine.files.ProjectZip
import com.opdcode.ui.catalogue.DesignSystemPicker
import com.opdcode.ui.catalogue.TemplatePicker
import com.opdcode.ui.common.LocalGraph
import com.opdcode.ui.common.LocalMessages
import com.opdcode.ui.common.OpdBar
import com.opdcode.ui.common.Quiet
import com.opdcode.ui.models.ModelPicker
import com.opdcode.ui.workspace.ChoiceChips
import com.opdcode.ui.workspace.rememberNotificationRequest
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The choices a project starts with. */
enum class Choosing { NOTHING, MODEL, SYSTEM, TEMPLATE }

@Composable
fun NewProjectScreen(onBack: () -> Unit, onCreated: (String) -> Unit, onAddKey: () -> Unit) {
    val graph = LocalGraph.current
    val messages = LocalMessages.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    val askForNotifications = rememberNotificationRequest()
    var request by rememberSaveable { mutableStateOf("") }
    var kind by rememberSaveable { mutableStateOf(ProjectKind.WEB) }
    var system by rememberSaveable { mutableStateOf<String?>(null) }
    var template by rememberSaveable { mutableStateOf<String?>(null) }
    val firstModel = remember { usableModel(graph) }
    var keyId by rememberSaveable { mutableStateOf(firstModel?.keyId) }
    var modelId by rememberSaveable { mutableStateOf(firstModel?.modelId) }
    var choosing by rememberSaveable { mutableStateOf(Choosing.NOTHING) }
    var startAfterModel by rememberSaveable { mutableStateOf(false) }
    val model = keyId?.let { key -> modelId?.let { ModelRef(key, it) } }

    fun start(with: ModelRef) {
        val project = graph.projects.create(projectName(request), system.ifWeb(kind), template.ifWeb(kind), with, kind)
        graph.settings.used(with)
        graph.runs.session(project.id).send(request.trim())
        askForNotifications()
        onCreated(project.id)
    }

    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val project = graph.projects.create(fileName(context, uri), system.ifWeb(kind), template.ifWeb(kind), model, kind)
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
                }
            }
            problem?.let { messages(it) }
            if (graph.projects.get(project.id) != null) onCreated(project.id)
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
            onBack = { choosing = Choosing.NOTHING }, onAddKey = onAddKey,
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
                choosing = Choosing.NOTHING
            },
            onBack = { choosing = Choosing.NOTHING },
        )
        Choosing.NOTHING -> Unit
    }

    Scaffold(topBar = { OpdBar("New project", scroll.canScrollBackward, onBack) }, contentWindowInsets = WindowInsets.safeDrawing) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(scroll), horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.md),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
            ) {
                OpdSegmentedChoice(KINDS.map { it.second }, KINDS.indexOfFirst { it.first == kind }, { kind = KINDS[it].first })
                OutlinedTextField(
                    value = request, onValueChange = { request = it }, modifier = Modifier.fillMaxWidth(), minLines = 5, maxLines = 12,
                    label = { Text("What should it be?") },
                    supportingText = {
                        Text(
                            if (kind == ProjectKind.WEB) "Say who it is for, what is on it and how it should feel."
                            else "Any language: a script, a game, a bot, an app, a library. Python and JavaScript also run on this phone.",
                        )
                    },
                    keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences),
                )
                ChoiceChips(
                    model = model, system = system, template = template, wrap = true, web = kind == ProjectKind.WEB,
                    onModel = {
                        startAfterModel = false
                        choosing = Choosing.MODEL
                    },
                    onSystem = { choosing = Choosing.SYSTEM }, onTemplate = { choosing = Choosing.TEMPLATE },
                )
                graph.catalogue.template(template)?.takeIf { request.isBlank() && kind == ProjectKind.WEB }?.let { chosen ->
                    Starter(chosen.starter) { request = chosen.starter }
                }
                if (kind == ProjectKind.CODE && request.isBlank()) IDEAS.forEach { idea -> Starter(idea) { request = idea } }
                Button(
                    onClick = {
                        if (model != null) {
                            start(model)
                        } else {
                            startAfterModel = true
                            choosing = Choosing.MODEL
                        }
                    },
                    enabled = request.isNotBlank(), modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                ) { Text(if (model == null) "Pick a model and build" else "Build it") }
                TextButton(
                    onClick = { onCreated(graph.projects.create("New project", system.ifWeb(kind), template.ifWeb(kind), model, kind).id) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = OpdSpacing.touchTarget),
                ) { Text("Start with an empty project") }
                TextButton(
                    onClick = { import.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = OpdSpacing.touchTarget),
                ) { Text("Import a project from a zip file") }
            }
        }
    }
}

private val KINDS = listOf(ProjectKind.WEB to "Website", ProjectKind.CODE to "Any code")
private val IDEAS = listOf(
    "A Python script that reads expenses from a CSV file, adds them up per month and draws a chart",
    "A Kotlin Android app that reminds me to drink water",
)

/** Design choices belong to websites; a code project starts without them. */
private fun String?.ifWeb(kind: ProjectKind): String? = takeIf { kind == ProjectKind.WEB }

@Composable
private fun Starter(text: String, onUse: () -> Unit) {
    Column {
        Quiet("For example: $text")
        TextButton(onClick = onUse) { Text("Use this text", style = MaterialTheme.typography.labelLarge) }
    }
}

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
