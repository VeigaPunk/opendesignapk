package com.opdcode.ui.skills

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdcode.engine.skills.SlashCommands
import com.opdcode.ui.common.LocalGraph
import com.opdcode.ui.common.Quiet

/** The skills that fit what is being typed after a slash at the start of a message. Shows nothing at any other time. */
@Composable
fun SlashMenu(text: String, onText: (String) -> Unit, onSkills: () -> Unit, modifier: Modifier = Modifier) {
    val skills by LocalGraph.current.skills.skills.collectAsState()
    val typed = remember(text, skills) { SlashCommands.typing(text, skills) } ?: return
    val fitting = remember(typed, skills) { SlashCommands.matches(typed, skills) }
    if (fitting.isEmpty() && skills.isNotEmpty()) return
    Surface(modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = MaterialTheme.shapes.medium) {
        Column(Modifier.heightIn(max = 232.dp).verticalScroll(rememberScrollState())) {
            fitting.forEach { skill ->
                Entry("/${skill.name}", skill.description) { onText(SlashCommands.complete(text, skill)) }
            }
            if (skills.isEmpty()) Entry("No skills yet", "Write one or add one from the store", onSkills)
        }
    }
}

@Composable
private fun Entry(title: String, about: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = OpdSpacing.touchTarget).padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm)) {
        Text(title, style = MaterialTheme.typography.bodyMedium)
        if (about.isNotBlank()) Quiet(about, maxLines = 1)
    }
}

/** The list behind the Skills chip: a tap puts the skill's command into the message. */
@Composable
fun SkillMenu(open: Boolean, onClose: () -> Unit, onPick: (String) -> Unit, onSkills: () -> Unit) {
    val skills by LocalGraph.current.skills.skills.collectAsState()
    DropdownMenu(open, onClose, Modifier.widthIn(max = 320.dp)) {
        skills.forEach { skill ->
            DropdownMenuItem(
                text = {
                    Column(Modifier.padding(vertical = OpdSpacing.xs)) {
                        Text("/${skill.name}")
                        if (skill.description.isNotBlank()) Quiet(skill.description, maxLines = 2)
                    }
                },
                onClick = {
                    onClose()
                    onPick(skill.name)
                },
            )
        }
        if (skills.isNotEmpty()) HorizontalDivider()
        DropdownMenuItem({ Text(if (skills.isEmpty()) "Add your first skill" else "Edit skills and open the store") }, onClick = {
            onClose()
            onSkills()
        })
    }
}

/** What a text field holds, with its cursor. When something else writes [text], the cursor goes to the end of it, where writing goes on. */
@Composable
fun rememberField(text: String): MutableState<TextFieldValue> {
    val field = remember { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    if (field.value.text != text) field.value = TextFieldValue(text, TextRange(text.length))
    return field
}
