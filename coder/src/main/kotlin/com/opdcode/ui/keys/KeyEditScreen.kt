package com.opdcode.ui.keys

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.components.OpdSegmentedChoice
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdcode.data.KeyDraft
import com.opdcode.data.KeyField
import com.opdcode.data.KeyProblem
import com.opdcode.engine.net.ApiException
import com.opdcode.engine.net.ErrorKind
import com.opdcode.engine.net.explain
import com.opdcode.engine.provider.KeyFinder
import com.opdcode.engine.provider.Preset
import com.opdcode.engine.provider.Presets
import com.opdcode.engine.provider.Protocol
import com.opdcode.ui.common.ConfirmDialog
import com.opdcode.ui.common.LocalGraph
import com.opdcode.ui.common.LocalMessages
import com.opdcode.ui.common.OpdBar
import com.opdcode.ui.common.Quiet
import com.opdcode.ui.common.TemplateCover
import com.opdcode.ui.common.openInBrowser
import kotlinx.coroutines.launch

private const val FIRST_CHOICES = 4
private val PROTOCOLS = listOf(Protocol.CHAT to "Chat completions", Protocol.RESPONSES to "Responses", Protocol.ANTHROPIC to "Messages", Protocol.GEMINI to "Gemini")

/** What a check of the typed key found. [saveAnyway] is false when the key can only be wrong. */
private data class CheckResult(val title: String, val message: String, val saveAnyway: Boolean)

/** Adds or changes one key. On first run it is the whole introduction to the app. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun KeyEditScreen(keyId: String?, firstRun: Boolean, onBack: (() -> Unit)?, onSaved: () -> Unit, onSkip: (() -> Unit)?) {
    val graph = LocalGraph.current
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    val context = LocalContext.current
    val existing = remember(keyId) { graph.keys.keys.value.firstOrNull { it.id == keyId } }

    var presetId by rememberSaveable { mutableStateOf(existing?.presetId ?: Presets.all.first().id) }
    val preset = Presets.of(presetId)
    // The key is typed text of this screen only: it is never put into saved state, which Android writes to disk.
    var secret by remember { mutableStateOf("") }
    var label by rememberSaveable { mutableStateOf(existing?.label.orEmpty()) }
    var address by rememberSaveable { mutableStateOf(existing?.baseUrl ?: preset.baseUrl) }
    var protocol by rememberSaveable { mutableStateOf(existing?.protocol ?: preset.protocol) }
    var showDetails by rememberSaveable { mutableStateOf(existing != null) }
    var problem by remember { mutableStateOf<KeyProblem?>(null) }
    var result by remember { mutableStateOf<CheckResult?>(null) }
    var imported by remember { mutableStateOf(emptyList<ImportedKey>()) }
    var checking by remember { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }

    fun choose(next: Preset) {
        presetId = next.id
        address = next.baseUrl
        protocol = next.protocol
        problem = null
        result = null
    }

    /** Takes what was pasted or typed; a key that says whose it is also picks its provider. */
    fun enter(text: String) {
        // A key keeps no spaces, but several lines are several keys until the paste has been read.
        secret = text.filterNot(Char::isWhitespace)
        problem = null
        result = null
        if (existing == null) KeyFinder.presetOf(secret)?.takeIf { it != presetId && !preset.customAddress }?.let { choose(Presets.of(it)) }
    }

    fun draft() = KeyDraft(keyId, presetId, label, protocol, address, secret)

    fun attempt(action: () -> Unit) {
        problem = null
        try {
            action()
        } catch (e: KeyProblem) {
            problem = e
            if (e.field == KeyField.ADDRESS) showDetails = true
        }
    }

    fun save() = attempt {
        val key = graph.keys.save(draft())
        if (existing != null && (existing.baseUrl != key.baseUrl || existing.protocol != key.protocol)) graph.settings.retryTools(key.id)
        graph.refreshModels(key.id)
        graph.refreshUsage(key.id)
        messages("${key.label} saved")
        onSaved()
    }

    fun check() = attempt {
        val target = graph.keys.target(draft())
        result = null
        checking = true
        scope.launch {
            result = try {
                val models = graph.client.models(target)
                graph.client.checkKey(target)
                checking = false
                if (models.isEmpty() && preset.fallbackModels.isEmpty()) {
                    CheckResult("Connected, but no models were listed", "You can still save it and type a model name yourself.", true)
                } else {
                    save()
                    null
                }
            } catch (e: ApiException) {
                val text = e.error.explain(if (preset.customAddress) "the server" else preset.name)
                if (e.error.kind == ErrorKind.NOT_FOUND) {
                    CheckResult("There is no model list at this address", "Check the address. If it is right, save it and type a model name yourself.", true)
                } else {
                    CheckResult(text.title.replaceFirstChar(Char::uppercase), text.message, e.error.kind != ErrorKind.BLOCKED_ADDRESS)
                }
            } finally {
                checking = false
            }
        }
    }

    fun paste() {
        val found = KeyFinder.find(clipboardText(context))
        imported = emptyList()
        when {
            found.isEmpty() -> messages("There is no key on the clipboard. Copy it at the provider first.")
            found.size == 1 -> {
                val key = found.single()
                key.presetId?.let { choose(Presets.of(it)) }
                secret = key.secret
                // Without a provider to be sure of, the person still has to choose before the key goes anywhere.
                if (key.presetId != null) check() else messages("Choose whose key this is, then check it.")
            }
            else -> {
                checking = true
                scope.launch {
                    try {
                        val results = importKeys(graph, found)
                        if (results.all { it.saved }) {
                            messages("${results.size} keys saved")
                            onSaved()
                        } else {
                            imported = results
                        }
                    } finally {
                        checking = false
                    }
                }
            }
        }
    }

    // The answer appears under a long form, often behind the keyboard.
    LaunchedEffect(result) { if (result != null) scroll.animateScrollTo(scroll.maxValue) }

    Scaffold(
        topBar = {
            OpdBar(if (firstRun) "OPD Code" else if (existing == null) "Add a key" else existing.label, scroll.canScrollBackward, onBack)
        },
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(scroll),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.md),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
            ) {
                if (firstRun) {
                    Introduction()
                    Gallery()
                }
                if (existing == null) {
                    FilledTonalButton(onClick = ::paste, enabled = !checking, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                        Icon(Icons.Outlined.ContentPaste, contentDescription = null, modifier = Modifier.size(20.dp))
                        Text("Paste a copied key", modifier = Modifier.padding(start = OpdSpacing.sm))
                    }
                    Quiet("The app recognises the provider and checks the key. A whole .env file works too.")
                    if (imported.isNotEmpty()) ImportResults(imported, onSaved)
                }
                if (existing == null) ProviderChoice(preset, ::choose)
                preset.note?.let { Quiet(it) }
                if (preset.customAddress) AddressField(address, problem) {
                    address = it
                    problem = null
                    result = null
                }

                OutlinedTextField(
                    value = secret,
                    onValueChange = ::enter,
                    modifier = Modifier.fillMaxWidth(), singleLine = true,
                    label = {
                        Text(
                            when {
                                existing?.sealed != null -> "New key (leave empty to keep the saved one)"
                                preset.needsKey -> "${preset.name} key"
                                else -> "Key, if it needs one"
                            },
                        )
                    },
                    isError = problem?.field == KeyField.SECRET,
                    supportingText = {
                        Text(
                            when {
                                problem?.field == KeyField.SECRET -> problem?.message.orEmpty()
                                secret.length >= 12 -> "${secret.length} characters, ends in ${secret.takeLast(4)}"
                                existing != null && existing.hint.isNotEmpty() -> "Saved key ends in ${existing.hint}"
                                else -> "Encrypted on this phone and sent only to ${address.substringAfter("://").substringBefore('/').ifEmpty { "your server" }}"
                            },
                        )
                    },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
                )
                preset.keysUrl?.let { url -> KeyPageLink("Get a key from ${preset.name}", url) }
                // Someone who edits a saved key has an account already.
                if (existing == null) preset.signUpUrl?.let { url -> SignUpLink(preset.name, url) }

                DetailsToggle(if (preset.customAddress) "Name and request format" else "Name and address", showDetails) { showDetails = !showDetails }
                if (showDetails) {
                    OutlinedTextField(
                        value = label, onValueChange = { label = it }, modifier = Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text("Name") }, placeholder = { Text(if (preset.baseUrl.isEmpty()) "Left empty, the server's address" else preset.name) },
                        supportingText = { Text("Tells two keys of one provider apart") },
                    )
                    if (!preset.customAddress) AddressField(address, problem) {
                        address = it
                        problem = null
                        result = null
                    }
                    if (preset.customAddress) {
                        Text("Request format", style = MaterialTheme.typography.labelLarge)
                        OpdSegmentedChoice(PROTOCOLS.map { it.second }, PROTOCOLS.indexOfFirst { it.first == protocol }, { protocol = PROTOCOLS[it].first })
                    }
                }

                result?.let { ResultCard(it, onSave = ::save) }
                Button(onClick = ::check, enabled = !checking, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                    if (checking) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("Checking", modifier = Modifier.padding(start = OpdSpacing.md))
                    } else {
                        Text(if (firstRun) "Check key and start" else "Check and save")
                    }
                }
                if (existing != null) {
                    TextButton(onClick = { deleting = true }, modifier = Modifier.fillMaxWidth().heightIn(min = OpdSpacing.touchTarget)) {
                        Text("Delete this key", color = MaterialTheme.colorScheme.error)
                    }
                }
                if (onSkip != null) {
                    TextButton(onClick = onSkip, modifier = Modifier.fillMaxWidth().heightIn(min = OpdSpacing.touchTarget)) { Text("Look around first") }
                }
            }
        }
    }

    if (deleting && existing != null) {
        ConfirmDialog(
            "Delete ${existing.label}?", "The key is removed from this phone. It keeps working at the provider until you revoke it there.",
            "Delete", destructive = true, onDismiss = { deleting = false },
            onConfirm = {
                graph.deleteKey(existing.id)
                messages("Key deleted")
                onSaved()
            },
        )
    }
}

@Composable
private fun Introduction() {
    Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
        Text(
            "Describe it. Watch it get built on your phone.",
            style = MaterialTheme.typography.headlineLarge, modifier = Modifier.semantics { heading() },
        )
        Text(
            "A website, a script, an app: anything made of code. Bring your own key. Requests go straight from this phone to the provider, which bills you; there is no account and no server in between.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** What comes out of the app, before anything is asked of the person. */
@Composable
private fun Gallery() {
    Row(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) { contentDescription = "Examples: a habit app, a waitlist page, a conference page and a meditation app" },
        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
    ) {
        listOf("gamified-app", "waitlist-page", "web-prototype-taste-brutalist", "mobile-onboarding").chunked(2).forEachIndexed { index, column ->
            Column(Modifier.weight(1f).padding(top = if (index == 0) 0.dp else OpdSpacing.xl), verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
                column.forEach { TemplateCover(it, Modifier.fillMaxWidth().aspectRatio(4f / 3f).clip(MaterialTheme.shapes.medium)) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProviderChoice(selected: Preset, onChoose: (Preset) -> Unit) {
    var all by rememberSaveable { mutableStateOf(false) }
    val shown = Presets.all.filterIndexed { index, preset -> all || index < FIRST_CHOICES || preset.id == selected.id }
    Text("Provider", style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
        shown.forEach { preset ->
            FilterChip(selected = preset.id == selected.id, onClick = {
                all = false
                onChoose(preset)
            }, label = { Text(preset.name) })
        }
        if (!all) FilterChip(selected = false, onClick = { all = true }, label = { Text("${Presets.all.size - shown.size} more") })
    }
}

@Composable
private fun AddressField(address: String, problem: KeyProblem?, onChange: (String) -> Unit) {
    val wrong = problem?.takeIf { it.field == KeyField.ADDRESS }
    OutlinedTextField(
        value = address, onValueChange = onChange, modifier = Modifier.fillMaxWidth(), singleLine = true,
        label = { Text("Server address") }, placeholder = { Text("https://api.example.com/v1") },
        isError = wrong != null, supportingText = wrong?.let { { Text(it.message) } },
        keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Uri),
    )
}

@Composable
private fun KeyPageLink(title: String, url: String) {
    val context = LocalContext.current
    val messages = LocalMessages.current
    TextButton(onClick = { if (!openInBrowser(context, url)) messages("No browser is installed. The address is $url") }) {
        Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
        Text(title, modifier = Modifier.padding(start = OpdSpacing.sm))
    }
}

/** The maker's referral link, always with the words that say so. */
@Composable
private fun SignUpLink(name: String, url: String) {
    Column {
        KeyPageLink("No $name account yet? Create one", url)
        Quiet(
            "This is an affiliate link: the maker of this app earns a commission if you subscribe. " +
                "It costs you nothing extra, and the app works the same with any provider.",
        )
    }
}

/** What became of each key when several were pasted at once. */
@Composable
private fun ImportResults(results: List<ImportedKey>, onDone: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Column(Modifier.padding(OpdSpacing.lg), verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
            results.forEach { key ->
                Column {
                    Text(key.name, style = MaterialTheme.typography.titleSmall)
                    Text(
                        key.outcome, style = MaterialTheme.typography.bodySmall,
                        color = if (key.saved) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                    )
                }
            }
            if (results.any { it.saved }) OutlinedButton(onClick = onDone) { Text("Go on") }
        }
    }
}

@Composable
private fun DetailsToggle(title: String, open: Boolean, onToggle: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = if (open) "Hide" else "Show", onClick = onToggle)
            .heightIn(min = OpdSpacing.touchTarget),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
        Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, contentDescription = null)
    }
}

@Composable
private fun ResultCard(result: CheckResult, onSave: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Column(Modifier.padding(OpdSpacing.lg), verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
            Text(result.title, style = MaterialTheme.typography.titleSmall)
            Text(result.message, style = MaterialTheme.typography.bodyMedium)
            if (result.saveAnyway) OutlinedButton(onClick = onSave) { Text("Save anyway", color = MaterialTheme.colorScheme.onErrorContainer) }
        }
    }
}
