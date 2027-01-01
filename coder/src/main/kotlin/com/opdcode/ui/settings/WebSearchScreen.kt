package com.opdcode.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdcode.data.SearchKey
import com.opdcode.engine.search.SearchAnswer
import com.opdcode.engine.search.SearchFailed
import com.opdcode.engine.search.SearchQuery
import com.opdcode.engine.search.SearchService
import com.opdcode.ui.common.LocalGraph
import com.opdcode.ui.common.LocalMessages
import com.opdcode.ui.common.OpdBar
import com.opdcode.ui.common.Quiet
import com.opdcode.ui.common.SectionTitle
import com.opdcode.ui.common.SwitchRow
import com.opdcode.ui.common.openInBrowser
import kotlinx.coroutines.launch

/** What a trial search came to. */
private sealed interface Trial {
    data object Running : Trial
    class Done(val answer: SearchAnswer) : Trial
    class Failed(val reason: SearchFailed) : Trial
}

/** Whether the model may search the web, with whom, and a search to see that it works. */
@Composable
fun WebSearchScreen(onBack: () -> Unit, onAddPass: () -> Unit) {
    val graph = LocalGraph.current
    val messages = LocalMessages.current
    val settings by graph.settings.settings.collectAsState()
    val searchKeys by graph.searchKeys.keys.collectAsState()
    val keys by graph.keys.keys.collectAsState()
    val scroll = rememberScrollState()
    var asking by rememberSaveable { mutableStateOf<SearchService?>(null) }
    // Read again whenever a key changes, in either place.
    val ready = remember(searchKeys, keys) { SearchService.entries.filter(graph.searchKeys::has) }

    fun choose(service: SearchService?) = graph.settings.update { it.copy(searchWith = service) }

    Scaffold(topBar = { OpdBar("Web search", scroll.canScrollBackward, onBack) }, contentWindowInsets = WindowInsets.safeDrawing) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(scroll), horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.widthIn(max = 720.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
                SwitchRow(
                    "Let the model search the web",
                    "It looks things up while it works, several questions at once, and can link its sources. Its queries go to the search service.",
                    settings.webSearch,
                ) { on -> graph.settings.update { it.copy(webSearch = on) } }

                if (settings.webSearch) {
                    SectionTitle("Search with", Modifier.padding(horizontal = OpdSpacing.lg))
                    Column(Modifier.selectableGroup()) {
                        ServiceRow("Automatic", "${ready.first().label} first, then the next one that is set up if it cannot answer", settings.searchWith == null) { choose(null) }
                        SearchService.entries.forEach { service ->
                            val key = searchKeys[service]
                            ServiceRow(
                                service.label, stateOf(service, service in ready, key), settings.searchWith == service,
                                action = if (!service.ownKey || key == null) null else ({ TextButton(onClick = { asking = service }) { Text("Change key") } }),
                            ) {
                                when {
                                    service in ready -> choose(service)
                                    service.ownKey -> asking = service
                                    else -> onAddPass()
                                }
                            }
                        }
                    }
                    SectionTitle("Try it", Modifier.padding(horizontal = OpdSpacing.lg))
                    TrySearch()
                }
            }
        }
    }

    asking?.let { service ->
        KeyDialog(
            service, searchKeys[service], onDismiss = { asking = null },
            onRemove = {
                graph.searchKeys.save(service, "")
                if (settings.searchWith == service) choose(null)
                messages("${service.label} key removed")
            },
        )
    }
}

private fun stateOf(service: SearchService, ready: Boolean, key: SearchKey?): String = when {
    key != null -> "${service.about}${if (key.hint.isEmpty()) "" else ", ending in ${key.hint}"}"
    ready -> service.about
    service == SearchService.OMP_PASS -> "${service.about}. Tap to add your omp pass key."
    else -> "${service.about}. Tap to add it."
}

@Composable
private fun ServiceRow(title: String, subtitle: String, selected: Boolean, action: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 56.dp).padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(OpdSpacing.lg),
    ) {
        RadioButton(selected, onClick = null)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Quiet(subtitle)
        }
        action?.invoke()
    }
}

@Composable
private fun TrySearch() {
    val graph = LocalGraph.current
    val messages = LocalMessages.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var words by rememberSaveable { mutableStateOf("latest stable Kotlin release") }
    var trial by remember { mutableStateOf<Trial?>(null) }
    Column(Modifier.padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.xs), verticalArrangement = Arrangement.spacedBy(OpdSpacing.md)) {
        OutlinedTextField(words, { words = it }, Modifier.fillMaxWidth(), label = { Text("Search for") }, singleLine = true)
        Button(
            enabled = words.isNotBlank() && trial != Trial.Running,
            onClick = {
                trial = Trial.Running
                scope.launch {
                    // A service that refused a while ago gets another chance, as something may have been put right since.
                    graph.search.forgetProblems()
                    trial = try {
                        Trial.Done(graph.search.search(SearchQuery.of(words), count = 5, characters = 5_000))
                    } catch (e: SearchFailed) {
                        Trial.Failed(e)
                    }
                }
            },
        ) { Text(if (trial == Trial.Running) "Searching…" else "Try a search") }
        when (val state = trial) {
            null, Trial.Running -> {}
            is Trial.Failed -> Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                Text("The search failed", color = MaterialTheme.colorScheme.error)
                state.reason.problems.ifEmpty { null }?.forEach { Quiet(it.toString()) } ?: Quiet(state.reason.message.orEmpty())
            }
            is Trial.Done -> {
                val answer = state.answer
                Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                    Text("Answered by ${answer.service.label}")
                    answer.problems.forEach { Quiet(it.toString()) }
                    if (answer.hits.isEmpty()) Quiet("Nothing matches these words.")
                }
                answer.hits.forEach { hit ->
                    Column(
                        Modifier.fillMaxWidth().clickable(role = Role.Button) { if (!openInBrowser(context, hit.url)) messages("No browser is installed") }
                            .heightIn(min = 48.dp).padding(vertical = OpdSpacing.xs),
                    ) {
                        Text(hit.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2)
                        Quiet(hit.url, maxLines = 1)
                    }
                }
            }
        }
    }
}

/** Asks for a search key. What is typed is not kept when the screen goes away. */
@Composable
private fun KeyDialog(service: SearchService, saved: SearchKey?, onDismiss: () -> Unit, onRemove: () -> Unit) {
    val graph = LocalGraph.current
    val messages = LocalMessages.current
    val context = LocalContext.current
    var secret by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("${service.label} key") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
                OutlinedTextField(
                    secret, { secret = it; problem = null }, Modifier.fillMaxWidth(), label = { Text("Key") }, singleLine = true,
                    isError = problem != null, supportingText = { Text(problem ?: "Encrypted on this phone and sent only to ${service.label}.") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
                )
                TextButton(onClick = { if (!openInBrowser(context, service.keysUrl.orEmpty())) messages("No browser is installed") }) { Text("Get a key") }
                if (saved != null) {
                    TextButton(onClick = {
                        onDismiss()
                        onRemove()
                    }) { Text("Remove this key", color = MaterialTheme.colorScheme.error) }
                }
            }
        },
        confirmButton = {
            Button(enabled = secret.isNotBlank(), onClick = {
                problem = graph.searchKeys.save(service, secret)
                if (problem == null) {
                    graph.search.forgetProblems()
                    graph.settings.update { it.copy(searchWith = service) }
                    onDismiss()
                }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
