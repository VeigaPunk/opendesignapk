package com.opdcode.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Policy
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.components.OpdSegmentedChoice
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.voice.ui.voiceSummary
import com.opdcode.BuildConfig
import com.opdcode.data.ThemeMode
import com.opdcode.engine.search.SearchService
import com.opdcode.ui.common.ActionRow
import com.opdcode.ui.common.LocalGraph
import com.opdcode.ui.common.LocalMessages
import com.opdcode.ui.common.OpdBar
import com.opdcode.ui.common.Quiet
import com.opdcode.ui.common.SectionTitle
import com.opdcode.ui.common.SwitchRow
import com.opdcode.ui.common.openInBrowser
import com.opdcode.ui.connect.SERVICES
import com.opdcode.ui.own.OwnCodeRow

private val THEMES = listOf(ThemeMode.DARK to "Dark", ThemeMode.LIGHT to "Light", ThemeMode.SYSTEM to "System")

@Composable
fun SettingsScreen(
    onBack: () -> Unit, onKeys: () -> Unit, onConnections: () -> Unit, onSkills: () -> Unit, onWebSearch: () -> Unit, onVoice: () -> Unit, onOwnCode: () -> Unit,
    onLicences: () -> Unit,
) {
    val graph = LocalGraph.current
    val messages = LocalMessages.current
    val context = LocalContext.current
    val settings by graph.settings.settings.collectAsState()
    val keys by graph.keys.keys.collectAsState()
    val skills by graph.skills.skills.collectAsState()
    val connected by graph.connections.state.collectAsState()
    LaunchedEffect(Unit) { graph.connections.load() }
    val scroll = rememberScrollState()
    val source = graph.catalogue.index.source
    Scaffold(topBar = { OpdBar("Settings", scroll.canScrollBackward, onBack) }, contentWindowInsets = WindowInsets.safeDrawing) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(scroll), horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.widthIn(max = 720.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
                ActionRow(Icons.Outlined.Key, "Keys and usage", if (keys.isEmpty()) "None yet" else keys.joinToString { it.label }, onKeys)
                ActionRow(
                    Icons.Outlined.Hub, "Connections",
                    connected?.services?.filter { it in SERVICES }?.sorted()?.joinToString { it.label }?.ifEmpty { null } ?: "GitHub and Google Drive", onConnections,
                )
                ActionRow(Icons.Outlined.AutoStories, "Skills", if (skills.isEmpty()) "Your own instructions, and a store of public ones" else skills.joinToString { "/${it.name}" }, onSkills)
                ActionRow(
                    Icons.Outlined.TravelExplore, "Web search",
                    (settings.searchWith ?: SearchService.entries.first(graph.searchKeys::has)).let { service ->
                        if (!settings.webSearch) "Off" else if (graph.searchKeys.has(service)) "On, with ${service.label}" else "Needs a key for ${service.label}"
                    },
                    onWebSearch,
                )
                SwitchRow(
                    "Threads and subagents",
                    if (settings.helpers) "The model may split a project's work into threads on branches of their own, and give parts of it to subagents. Several models working at once use your keys faster." else "The model does all work itself, one step after the other. You can still start threads.",
                    settings.helpers,
                ) { on -> graph.settings.update { it.copy(helpers = on) } }
                val voice = voiceSummary()
                if (voice != null) ActionRow(Icons.Outlined.Mic, "Voice typing", voice, onVoice)
                OwnCodeRow(onOwnCode)

                SectionTitle("Permissions", Modifier.padding(horizontal = OpdSpacing.lg))
                SwitchRow(
                    "Always allow everything",
                    if (settings.allowEverything) {
                        "The model changes and deletes things on GitHub, and reads and saves in Google Drive, without asking. Projects may use the network unless you block it in their menu."
                    } else {
                        "The model asks before it changes anything on GitHub or uses Google Drive. Projects reach the network only when you allow it in their menu."
                    },
                    settings.allowEverything,
                ) { on -> graph.settings.update { it.copy(allowEverything = on) } }

                SectionTitle("Theme", Modifier.padding(horizontal = OpdSpacing.lg))
                OpdSegmentedChoice(
                    THEMES.map { it.second }, THEMES.indexOfFirst { it.first == settings.theme },
                    { index -> graph.settings.update { it.copy(theme = THEMES[index].first) } }, Modifier.padding(horizontal = OpdSpacing.lg),
                )

                SectionTitle("Text", Modifier.padding(horizontal = OpdSpacing.lg))
                OpdSegmentedChoice(
                    listOf("Easy to read", "Code font"), if (settings.mono) 1 else 0,
                    { index -> graph.settings.update { it.copy(mono = index == 1) } }, Modifier.padding(horizontal = OpdSpacing.lg),
                )

                if (settings.withoutTools.isNotEmpty()) {
                    ActionRow(
                        Icons.Outlined.Refresh, "Try tools again",
                        "Models that said they cannot use tools will try using them again",
                    ) { graph.settings.retryTools() }
                }

                SectionTitle("Privacy", Modifier.padding(horizontal = OpdSpacing.lg))
                Paragraph(
                    "The app has no server, no account and no analytics. Your requests, attached pictures and the project's files go from this phone straight to the provider whose model you picked. " +
                        "What the provider keeps is up to its own terms.",
                )
                Paragraph(
                    "Keys are encrypted with a key that never leaves this phone's secure storage. They are left out of backups, never written to a log, and sent only to the address shown in Keys. " +
                        "Previewed pages cannot reach them.",
                )
                Paragraph(
                    "GitHub and Google Drive are used only when you connect them. Their sign-ins are encrypted the same way and go only to GitHub and Google. " +
                        "What the model reads there on your behalf goes to its provider, like the rest of the chat.",
                )
                Paragraph(
                    "When the model searches the web, its queries go to the search service chosen under Web search, and what it finds becomes part of the chat. " +
                        "Automatic can fall back to the free searches of Parallel and Exa when nothing else is set up or answers.",
                )

                Paragraph(
                    "What you search for in the skill store goes to skills.sh, and skills are fetched from there or from GitHub. Your own skills stay on this phone, " +
                        "and go to the provider of your model together with the requests that use them.",
                )
                if (voice != null) {
                    Paragraph("Voice typing works on this phone. The sound is not stored and not sent anywhere; the text goes where the rest of the prompt goes. Languages are downloaded from Hugging Face when you add them.")
                }

                SectionTitle("About", Modifier.padding(horizontal = OpdSpacing.lg))
                Paragraph(
                    "OPD Code ${BuildConfig.VERSION_NAME}, built on Open Design's open-source design systems and templates. It is an independent app, not made or endorsed by Open Design. " +
                        "Design systems named after a company are aesthetic inspiration, not official or affiliated.",
                )
                ActionRow(Icons.Outlined.Code, "Open Design's source", source) { if (!openInBrowser(context, source)) messages("No browser is installed") }
                ActionRow(Icons.Outlined.Policy, "Open-source licences", "Everything this app is made of", onLicences)
                Quiet("Bundled content from commit ${graph.catalogue.index.commit.take(12)}", Modifier.padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.md))
            }
        }
    }
}

@Composable
private fun Paragraph(text: String) {
    Text(
        text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.xs),
    )
}
