package com.opdapk.core.voice.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.voice.Language
import com.opdapk.core.voice.Languages
import com.opdapk.core.voice.LocalVoice
import com.opdapk.core.voice.Packs
import com.opdapk.core.voice.Voice
import com.opdapk.core.voice.VoiceState
import kotlin.math.roundToInt

/** One line for the settings, or null where there is no voice typing. */
@Composable
fun voiceSummary(): String? {
    val voice = LocalVoice.current ?: return null
    val state by voice.languages.state.collectAsState()
    val names = state.choice.mine.joinToString { Languages.label(it) }
    return if (names.isEmpty()) "Speak your prompts. Add a language first" else names
}

/** The page behind [voiceSummary], for something that scrolls. */
@Composable
fun VoicePage() {
    VoiceLanguages(LocalVoice.current ?: return)
}

@Composable
internal fun VoiceLanguages(voice: Voice) {
    val store = voice.languages
    val state by store.state.collectAsState()
    val locales = LocalConfiguration.current.locales
    val languages = remember(locales) { Languages.sorted(List(locales.size()) { locales[it] }) }
    val mine = state.choice.mine
    // A screenful at once and the rest a few at a time, so that a slow phone does not stop to build a hundred rows.
    var shown by remember { mutableIntStateOf(AT_ONCE) }
    LaunchedEffect(Unit) {
        while (shown < languages.size) {
            withFrameNanos { }
            shown += AT_ONCE / 2
        }
    }
    Column(Modifier.fillMaxWidth()) {
        Quiet(
            "Tap the microphone in a prompt and speak. TinyASR turns it into text on this phone: the sound is not stored and not sent anywhere. Only the languages are downloaded, from Hugging Face.",
            Modifier.padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm),
        )
        if (mine.isNotEmpty()) {
            Title("Your languages")
            Column(Modifier.selectableGroup()) {
                if (mine.size > 1) Choice("Automatic", "Hears which of your languages you speak", state.automatic, { store.speak(null) })
                mine.forEach { code -> Added(code, state, voice) }
            }
        }
        Title(if (mine.isEmpty()) "Choose a language" else "Add a language")
        languages.filter { language -> language.codes.none { it in mine } }.take(shown).forEach { language ->
            Available(language, state, { store.add(language) }, { store.cancel(language) })
        }
    }
}

private const val AT_ONCE = 12

@Composable
private fun Added(code: String, state: VoiceState, voice: Voice) {
    val language = Languages.of(code) ?: return
    var open by remember { mutableStateOf(false) }
    Choice(
        language.name, if (language.codes.size > 1) Languages.variant(code) else language.ownName, state.choice.spoken == code, { voice.languages.speak(code) },
    ) {
        if (language.codes.size > 1) {
            Box {
                TextButton(onClick = { open = true }) { Text("Change") }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    language.codes.forEach { other ->
                        DropdownMenuItem(text = { Text(Languages.variant(other)) }, onClick = {
                            open = false
                            voice.languages.write(other)
                        })
                    }
                }
            }
        }
        IconButton(onClick = { voice.languages.remove(language) }) { Icon(Icons.Outlined.DeleteOutline, contentDescription = "Remove ${language.name}") }
    }
}

@Composable
private fun Choice(name: String, about: String?, chosen: Boolean, onChoose: () -> Unit, actions: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(end = OpdSpacing.sm), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).selectable(chosen, role = Role.RadioButton, onClick = onChoose).heightIn(min = 56.dp).padding(start = OpdSpacing.lg, top = OpdSpacing.sm, bottom = OpdSpacing.sm),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(OpdSpacing.md),
        ) {
            RadioButton(chosen, onClick = null)
            Names(name, about)
        }
        actions()
    }
}

@Composable
private fun Available(language: Language, state: VoiceState, onAdd: () -> Unit, onCancel: () -> Unit) {
    val progress = state.loading[language.base]
    val problem = state.problems[language.base]
    Column(Modifier.fillMaxWidth().padding(start = OpdSpacing.lg, end = OpdSpacing.sm, top = OpdSpacing.xs, bottom = OpdSpacing.xs)) {
        Row(Modifier.heightIn(min = OpdSpacing.touchTarget), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
            Names(language.name, language.ownName, Modifier.weight(1f))
            when {
                progress != null -> {
                    Text("${(progress * 100).roundToInt()}%", style = MaterialTheme.typography.bodyMedium)
                    IconButton(onClick = onCancel) { Icon(Icons.Outlined.Close, contentDescription = "Stop downloading ${language.name}") }
                }
                language.pack.name in state.packs -> TextButton(onClick = onAdd) { Text("Add") }
                else -> TextButton(onClick = onAdd) { Text("Download ${megabytes(language, state)} MB") }
            }
        }
        if (progress != null) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().padding(end = OpdSpacing.sm))
        if (problem != null) {
            Text(
                problem, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

/** The first language brings along the two small files that every language needs. */
private fun megabytes(language: Language, state: VoiceState): Int {
    val helpers = if (state.packs.isEmpty()) Packs.speech.size + Packs.detector.size else 0
    return ((language.pack.size + helpers) / 1_000_000f).roundToInt()
}

@Composable
private fun Names(name: String, about: String?, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(name, style = MaterialTheme.typography.bodyLarge)
        if (about != null) Quiet(about)
    }
}

@Composable
private fun Title(text: String) = Text(
    text, style = MaterialTheme.typography.titleMedium,
    modifier = Modifier.padding(start = OpdSpacing.lg, end = OpdSpacing.lg, top = OpdSpacing.lg, bottom = OpdSpacing.xs).semantics { heading() },
)

@Composable
private fun Quiet(text: String, modifier: Modifier = Modifier) =
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier)
