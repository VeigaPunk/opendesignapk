package com.opdcode.ui.own

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.opdapk.core.connect.Service
import com.opdapk.core.connect.Transfer
import com.opdapk.core.connect.ui.isConnected
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdcode.own.OwnSource
import com.opdcode.own.ReadyUpdate
import com.opdcode.ui.common.ActionRow
import com.opdcode.ui.common.ConfirmDialog
import com.opdcode.ui.common.LocalGraph
import com.opdcode.ui.common.LocalMessages
import com.opdcode.ui.common.OpdBar
import com.opdcode.ui.common.Quiet
import com.opdcode.ui.common.SectionTitle
import com.opdcode.ui.common.openInBrowser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TRANSFER = "own code"

/** The way to [OwnCodeScreen] from Settings. */
@Composable
fun OwnCodeRow(onOpen: () -> Unit) {
    val ready by LocalGraph.current.own.ready.collectAsState()
    ActionRow(Icons.Outlined.AutoFixHigh, "Change this app", ready?.let { "Version ${it.version} is ready to install" } ?: "Let the model rebuild OPD Code itself", onOpen)
}

/** Above a chat while a new version waits. Nothing otherwise. */
@Composable
fun UpdateBar() {
    val own = LocalGraph.current.own
    val messages = LocalMessages.current
    val ready by own.ready.collectAsState()
    val message by own.message.collectAsState()
    LaunchedEffect(message) {
        message?.let(messages::invoke)
        own.message.value = null
    }
    ready?.let { Waiting(it) }
}

@Composable
private fun Waiting(update: ReadyUpdate) {
    val own = LocalGraph.current.own
    val busy by own.busy.collectAsState()
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }) {
        Row(
            Modifier.padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(OpdSpacing.md),
        ) {
            Column(Modifier.weight(1f)) {
                Text("A new version is ready", style = MaterialTheme.typography.titleSmall)
                Text(update.what, style = MaterialTheme.typography.bodySmall, maxLines = 3)
            }
            Button(onClick = own::install, enabled = !busy, modifier = Modifier.heightIn(min = 48.dp)) { Text(if (busy) "Installing…" else "Install") }
        }
    }
}

/** What the app needs before it can change itself, the way into its source, and the version that waits. */
@Composable
fun OwnCodeScreen(onBack: () -> Unit, onConnect: () -> Unit, onOpen: (String) -> Unit) {
    val graph = LocalGraph.current
    val messages = LocalMessages.current
    val context = LocalContext.current
    val own = graph.own
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    val connected = isConnected(graph.connections, Service.GITHUB)
    val projects by graph.projects.projects.collectAsState()
    val project = remember(projects) { own.build.project() }
    val ready by own.ready.collectAsState()
    val transfers by graph.cloud.transfers.state.collectAsState()
    val transfer = transfers[TRANSFER]
    var looks by remember { mutableIntStateOf(0) }
    val hasKey by produceState<Boolean?>(null, looks) { value = withContext(Dispatchers.IO) { own.key.load() != null } }
    // Bytes of the picked file, until the password opened it or the person gave up. Never in the saved state.
    var file by remember { mutableStateOf<ByteArray?>(null) }
    var removing by rememberSaveable { mutableStateOf(false) }
    var again by rememberSaveable { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val bytes = withContext(Dispatchers.IO) { runCatching { context.contentResolver.openInputStream(uri)?.use { input -> input.readNBytesUpTo(KEY_FILE_LIMIT) } }.getOrNull() }
            if (bytes == null) messages("This file could not be read as a key file") else file = bytes
        }
    }
    fun bringIn() = graph.cloud.start(TRANSFER, "Bringing in the app's source") { progress -> own.build.bringIn(progress) }
    LaunchedEffect(transfer) {
        if (transfer is Transfer.Done) {
            graph.cloud.transfers.forget(TRANSFER)
            transfer.outcome.opens?.let(onOpen)
        }
    }

    Scaffold(topBar = { OpdBar("Change this app", scroll.canScrollBackward, onBack) }, contentWindowInsets = WindowInsets.safeDrawing) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(scroll), horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.widthIn(max = 720.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
                UpdateBar()
                Quiet(
                    "Ask for a change to OPD Code in any chat. The model edits the app's own source, GitHub compiles and tests it, this phone signs it, and you get an Install button. " +
                        "Your keys, projects and chats stay.",
                    Modifier.padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm),
                )

                SectionTitle("Set up once", Modifier.padding(horizontal = OpdSpacing.lg))
                ActionRow(if (connected == true) Icons.Outlined.Check else Icons.Outlined.Hub, "GitHub", if (connected == true) "Connected" else "Connect the account that owns ${OwnSource.REPOSITORY}", onConnect)
                ActionRow(
                    if (hasKey == true) Icons.Outlined.Check else Icons.Outlined.Key, "Signing key",
                    if (hasKey == true) "Kept in this phone's secure storage. Tap to remove it." else "Pick the .p12 file with the key that signs the app. Without it Android refuses the update.",
                ) { if (hasKey == true) removing = true else pick.launch(arrayOf("*/*")) }

                SectionTitle("The app's source", Modifier.padding(horizontal = OpdSpacing.lg))
                when (transfer) {
                    is Transfer.Running -> Column(Modifier.padding(horizontal = OpdSpacing.lg), verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
                        Text(transfer.what)
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    is Transfer.Failed -> Text(transfer.message, Modifier.padding(horizontal = OpdSpacing.lg), color = MaterialTheme.colorScheme.error)
                    else -> Unit
                }
                if (project != null) ActionRow(Icons.Outlined.Code, "Open it", "Go on with your own version of the app") { onOpen(project) }
                ActionRow(
                    Icons.Outlined.Refresh, if (project == null) "Bring it in" else "Start again from the newest source",
                    if (project == null) "Makes a project of it, with a branch of its own on GitHub" else "Makes a second project. Changes that are only in the first one are not in it.",
                ) {
                    when {
                        connected != true -> messages("Connect GitHub first")
                        transfer is Transfer.Running -> Unit
                        project == null -> bringIn()
                        else -> again = true
                    }
                }

                if (ready != null) TextButton(onClick = own::discard, Modifier.padding(horizontal = OpdSpacing.sm)) { Text("Throw the waiting version away") }
                SectionTitle("If a version does not start", Modifier.padding(horizontal = OpdSpacing.lg))
                Quiet(
                    "Install the newest release over it. It has the same signature, so your keys, projects and chats stay. Keep this address somewhere else too: ${OwnSource.RELEASES}",
                    Modifier.padding(horizontal = OpdSpacing.lg),
                )
                ActionRow(Icons.Outlined.Code, "Releases", OwnSource.RELEASES) { if (!openInBrowser(context, OwnSource.RELEASES)) messages("No browser is installed") }
            }
        }
    }

    file?.let { bytes ->
        PasswordDialog(onDismiss = { file = null }) { password ->
            withContext(Dispatchers.IO) { own.key.import(bytes, password) }.also {
                if (it == null) {
                    file = null
                    looks++
                    messages("The key is in this phone's secure storage. You can delete the file now.")
                }
            }
        }
    }
    if (removing) {
        ConfirmDialog("Remove the signing key?", "The app can then no longer make updates of itself on this phone, until you add the file again.", "Remove", {
            own.key.remove()
            looks++
        }, { removing = false }, destructive = true)
    }
    if (again) ConfirmDialog("Start again?", "The newest source comes in as another project. The one you have stays.", "Start again", ::bringIn, { again = false })
}

private const val KEY_FILE_LIMIT = 1_000_000

/** Null when there is more than [limit], which no key file has. */
private fun java.io.InputStream.readNBytesUpTo(limit: Int): ByteArray? {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(16 * 1024)
    while (true) {
        val count = read(buffer)
        if (count < 0) return out.toByteArray()
        out.write(buffer, 0, count)
        if (out.size() > limit) return null
    }
}

/** Asks for the password of a key file. [onOpen] returns what is wrong, or null. What is typed is not kept. */
@Composable
private fun PasswordDialog(onDismiss: () -> Unit, onOpen: suspend (String) -> String?) {
    val scope = rememberCoroutineScope()
    var password by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Password of the key file") },
        text = {
            OutlinedTextField(
                password, { password = it; problem = null }, Modifier.fillMaxWidth(), label = { Text("Password") }, singleLine = true, isError = problem != null,
                supportingText = { Text(problem ?: "Used once to open the file, and not kept.") }, visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
            )
        },
        confirmButton = {
            Button(enabled = password.isNotEmpty() && !busy, onClick = {
                busy = true
                scope.launch {
                    // A password that was copied often brings a line break along.
                    problem = onOpen(password.trim())
                    busy = false
                }
            }) { Text("Add the key") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
