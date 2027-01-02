package com.opdcode.ui.skills

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.theme.OpdFontFamily
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdcode.engine.files.FileRuleException
import com.opdcode.engine.files.ProjectPath
import com.opdcode.engine.net.AppJson
import com.opdcode.engine.skills.Skill
import com.opdcode.engine.skills.SkillFile
import com.opdcode.engine.skills.SkillOffer
import com.opdcode.engine.skills.SkillShop
import com.opdcode.ui.common.ActionRow
import com.opdcode.ui.common.ConfirmDialog
import com.opdcode.ui.common.LocalGraph
import com.opdcode.ui.common.LocalMessages
import com.opdcode.ui.common.OpdBar
import com.opdcode.ui.common.SectionTitle
import com.opdcode.ui.common.SwitchRow
import com.opdcode.ui.common.TextDialog
import com.opdcode.ui.workspace.CopyButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Android keeps about a megabyte for the state of the whole app; a longer draft only lives as long as the screen. */
private const val MOST_SAVED = 100_000
private val DRAFT = Saver<Skill, String>(
    save = { skill -> AppJson.encodeToString(Skill.serializer(), skill).takeIf { it.length <= MOST_SAVED } },
    restore = { AppJson.decodeFromString(Skill.serializer(), it) },
)

/** Writes a new skill, or changes the one called [name]. A new one can also come from a link, which leads to [onOffer]. */
@Composable
fun EditSkillScreen(name: String?, onBack: () -> Unit, onOffer: (SkillOffer) -> Unit = {}) {
    val graph = LocalGraph.current
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    val skills by graph.skills.skills.collectAsState()
    val stored = skills.firstOrNull { it.name == name } ?: Skill("", "", "")
    // Keyed by what is stored, for the moment after a restart when the skills are still being read.
    var draft by rememberSaveable(stored, stateSaver = DRAFT) { mutableStateOf(stored) }
    var file by rememberSaveable { mutableStateOf<String?>(null) }
    var problem by rememberSaveable { mutableStateOf<String?>(null) }
    var leaving by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    var adding by rememberSaveable { mutableStateOf(false) }
    var link by rememberSaveable { mutableStateOf("") }
    val dirty = draft != stored

    fun change(next: Skill) {
        draft = next
        problem = null
    }

    /** A link pasted into an empty form is meant for the field above, wherever it lands. */
    fun isLink(text: String): Boolean {
        if (name != null || dirty || text.trim().any { it.isWhitespace() } || SkillShop.link(text) == null) return false
        link = text.trim()
        return true
    }
    fun back() = if (file != null) file = null else if (dirty) leaving = true else onBack()
    fun save() {
        val skill = draft.copy(name = Skill.cleanName(draft.name), description = draft.description.trim())
        scope.launch {
            val wrong = withContext(Dispatchers.IO) { graph.skills.save(skill, name) }
            problem = wrong
            if (wrong == null) {
                messages("Saved. Type /${skill.name} in a message to use it.")
                onBack()
            }
        }
    }
    BackHandler(enabled = dirty || file != null, onBack = ::back)

    val path = file?.takeIf { it in draft.files }
    val scroll = rememberScrollState()
    Scaffold(
        topBar = {
            OpdBar(path ?: if (name == null) "New skill" else "/$name", scroll.canScrollBackward, ::back, small = true) {
                if (path != null) {
                    IconButton(onClick = {
                        file = null
                        change(draft.copy(files = draft.files - path))
                    }) { Icon(Icons.Outlined.Delete, contentDescription = "Remove this file") }
                } else {
                    if (draft.instructions.isNotBlank()) CopyButton("the skill as a SKILL.md file") { SkillFile.write(draft) }
                    if (name != null) IconButton(onClick = { deleting = true }) { Icon(Icons.Outlined.Delete, contentDescription = "Delete this skill") }
                    Button(onClick = ::save, enabled = dirty, modifier = Modifier.padding(horizontal = OpdSpacing.sm)) { Text("Save") }
                }
            }
        },
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding().verticalScroll(scroll), horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (path != null) {
                OutlinedTextField(
                    draft.files.getValue(path), { change(draft.copy(files = draft.files + (path to it))) }, Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(OpdSpacing.lg),
                    minLines = 12, textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = OpdFontFamily), label = { Text("Text") },
                    keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false),
                )
                return@Column
            }
            Column(Modifier.widthIn(max = 720.dp).fillMaxWidth()) {
                // Gone once something is written, as going to a ready skill would leave that behind.
                if (name == null && !dirty) LinkField(link, { link = it }, skills, onOffer)
                Column(Modifier.padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm), verticalArrangement = Arrangement.spacedBy(OpdSpacing.md)) {
                    problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    OutlinedTextField(
                        draft.name, { if (!isLink(it)) change(draft.copy(name = it)) }, Modifier.fillMaxWidth(), label = { Text("Name") }, prefix = { Text("/") }, singleLine = true,
                        supportingText = {
                            val clean = Skill.cleanName(draft.name)
                            Text(if (clean.isEmpty() || clean == draft.name) "What you type to use it, such as /landing-page" else "Saved as /$clean")
                        },
                        keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false),
                    )
                    OutlinedTextField(
                        draft.description, { change(draft.copy(description = it)) }, Modifier.fillMaxWidth(), label = { Text("When to use it") }, maxLines = 6,
                        supportingText = { Text("The model compares this with what you ask for") }, keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences),
                    )
                }
                SwitchRow("Let the model pick it by itself", "When off, it is used only when you type its name", draft.automatic) { change(draft.copy(automatic = it)) }
                Column(Modifier.padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm)) {
                    OutlinedTextField(
                        draft.instructions,
                        onValueChange = { text ->
                            if (isLink(text)) return@OutlinedTextField
                            // A whole SKILL.md pasted here fills in the other fields too.
                            val pasted = if (draft.instructions.isBlank()) SkillFile.parse(text) else null
                            change(
                                if (pasted == null) draft.copy(instructions = text)
                                else pasted.copy(name = pasted.name.ifEmpty { draft.name }, description = pasted.description.ifEmpty { draft.description }, files = draft.files, source = draft.source),
                            )
                        },
                        Modifier.fillMaxWidth(), label = { Text("Instructions") }, minLines = 10,
                        supportingText = { Text("What the model should do, step by step. You can paste a whole SKILL.md here.") }, keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences),
                    )
                }
                SectionTitle("Files", Modifier.padding(horizontal = OpdSpacing.lg))
                draft.files.keys.forEach { entry ->
                    Row(
                        Modifier.fillMaxWidth().clickable(onClickLabel = "Edit") { file = entry }.heightIn(min = OpdSpacing.touchTarget).padding(horizontal = OpdSpacing.lg),
                        verticalAlignment = Alignment.CenterVertically,
                    ) { Text(entry, style = MaterialTheme.typography.bodyMedium) }
                }
                ActionRow(Icons.Outlined.Add, "Add a file", "For longer texts that the instructions refer to by name") { adding = true }
            }
        }
    }
    if (leaving) ConfirmDialog("Discard your changes?", if (name == null) "This skill is not saved yet." else "The skill stays as it was.", "Discard", onBack, { leaving = false }, destructive = true)
    if (deleting && name != null) {
        ConfirmDialog("Delete /$name?", "It is removed from this phone. This cannot be undone.", "Delete", {
            scope.launch {
                withContext(Dispatchers.IO) { graph.skills.delete(name) }
                messages("/$name deleted")
                onBack()
            }
        }, { deleting = false }, destructive = true)
    }
    if (adding) {
        TextDialog("Add a file", "Name, such as references/checklist.md", "", "Add", { adding = false }, problem = { fileProblem(it, draft) }) { typed ->
            val added = ProjectPath.normalise(typed)
            change(draft.copy(files = draft.files + (added to "")))
            file = added
        }
    }
}

private fun fileProblem(name: String, skill: Skill): String? = try {
    val path = ProjectPath.normalise(name)
    if (path in skill.files) "There already is a file with this name." else if (!ProjectPath.isText(path)) "A skill holds only text files." else null
} catch (e: FileRuleException) {
    e.message
}
