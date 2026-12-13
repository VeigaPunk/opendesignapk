package com.opdapk.feature.design

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.navigation.NavHostController
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.OdProject
import com.opdapk.core.model.OdProjectDetail
import com.opdapk.core.model.objects
import com.opdapk.core.model.string
import com.opdapk.core.network.GatewayApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.io.IOException

/** What the OS file picker offers; some providers only offer the generic binary type. */
private val ARCHIVE_TYPES = arrayOf("application/zip", "application/octet-stream", "*/*")

/** How often a read reports the bytes it already took in. */
private const val READ_REPORT_BYTES = 512L * 1024

/**
 * Import a Claude Design archive. Picking a ZIP starts the read immediately, shows how many bytes
 * were taken in, then uploads through the paired client; the gateway and this screen both cap the
 * archive at [OdHttp.MAX_ZIP_BYTES], and an oversized file is named by its actual size.
 */
@Composable
internal fun ImportZipDialog(
    api: GatewayApi?,
    onDismiss: () -> Unit,
    onOpenProject: (OdProject) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<ZipImport>(ZipImport.Idle) }
    var picked by rememberSaveable { mutableStateOf<Uri?>(null) }

    fun start(uri: Uri) {
        val client = api
        if (client == null) {
            state = ZipImport.Failed("This phone is not paired with a gateway.")
            return
        }
        picked = uri
        state = ZipImport.Reading(0)
        scope.launch {
            try {
                val bytes = readArchive(context, uri) { read -> state = ZipImport.Reading(read) }
                state = ZipImport.Uploading(bytes.size.toLong())
                val answer = OdHttp.postBytes(client, OdPaths.IMPORT_ZIP, bytes, "application/zip")
                val project = (answer as? JsonObject)?.let(::OdProjectDetail)?.project
                state = if (project == null || project.id.isBlank()) {
                    ZipImport.Failed("The archive was accepted, but the gateway's answer did not name the project.")
                } else {
                    ZipImport.Done(project)
                }
            } catch (e: ZipTooLarge) {
                state = ZipImport.Failed(
                    "That archive is ${formatBytes(e.bytes)}. The import limit is " +
                        "${formatBytes(OdHttp.MAX_ZIP_BYTES)}, so choose a smaller ZIP.",
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                state = ZipImport.Failed(importReadFailure(e))
            }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) start(uri)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Import a ZIP") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
                when (val current = state) {
                    is ZipImport.Idle -> {
                        Text(
                            if (api == null) {
                                "Pair this phone with a gateway before importing a project."
                            } else {
                                "Choose a Claude Design ZIP archive. It is sent to the computer running " +
                                    "the design service and opened as a new project."
                            },
                        )
                        picked?.let { uri ->
                            Text(
                                text = "Selected: ${uri.lastPathSegment ?: uri}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    is ZipImport.Reading -> {
                        Text("Reading the archive… ${formatBytes(current.bytes)} taken in")
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }

                    is ZipImport.Uploading -> {
                        Text("Sending ${formatBytes(current.bytes)} to the design service…")
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }

                    is ZipImport.Done -> Text(
                        "Imported \"${current.project.name.ifBlank { "Untitled project" }}\".",
                    )

                    is ZipImport.Failed -> Text(
                        text = current.message,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            when (val current = state) {
                is ZipImport.Done -> Button(
                    onClick = { onOpenProject(current.project) },
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text("Open project")
                }

                is ZipImport.Reading, is ZipImport.Uploading -> TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text("Cancel")
                }

                is ZipImport.Failed, is ZipImport.Idle -> Button(
                    onClick = { picker.launch(ARCHIVE_TYPES) },
                    enabled = api != null,
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text(if (state is ZipImport.Failed) "Choose another" else "Choose ZIP")
                }
            }
        },
        dismissButton = {
            when (state) {
                is ZipImport.Reading, is ZipImport.Uploading -> Unit
                else -> TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text(if (state is ZipImport.Done) "Done" else "Close")
                }
            }
        },
    )
}

/** The import states that decide the dialog's copy and actions. */
private sealed interface ZipImport {
    data object Idle : ZipImport
    data class Reading(val bytes: Long) : ZipImport
    data class Uploading(val bytes: Long) : ZipImport
    data class Done(val project: OdProject) : ZipImport
    data class Failed(val message: String) : ZipImport
}

/** Thrown when a picked archive is larger than the gateway will take. */
private class ZipTooLarge(val bytes: Long) : Exception()

/**
 * A message for a picked file the app cannot read. Providers refuse an open with a
 * [SecurityException] or a [FileNotFoundException] whose own message is an AOSP sentence naming
 * permissions and package names ("Permission Denial: opening provider … requires …"), so those
 * two are mapped to what the person can do about it and the technical text never reaches the UI.
 */
internal fun importReadFailure(error: Throwable): String = when (error) {
    is SecurityException -> "This app cannot read that file. Pick it again from a folder this app can open."
    is FileNotFoundException -> "That file could not be opened. It may have moved or been deleted."
    else -> describe(error)
}

/**
 * Reads [uri] into memory while enforcing the import cap, reporting how much was read at a coarse
 * interval so the dialog's number moves without a snapshot write per buffer. Runs on IO; the
 * progress callback hops back to the main thread.
 */
private suspend fun readArchive(
    context: Context,
    uri: Uri,
    onProgress: (Long) -> Unit,
): ByteArray = withContext(Dispatchers.IO) {
    val resolver = context.contentResolver
    val declared = runCatching { resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } }.getOrNull()
    if (declared != null && declared > OdHttp.MAX_ZIP_BYTES) throw ZipTooLarge(declared)
    val stream = resolver.openInputStream(uri) ?: throw IOException("That file could not be opened.")
    stream.use { input ->
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        var reported = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > OdHttp.MAX_ZIP_BYTES) throw ZipTooLarge(total)
            output.write(buffer, 0, read)
            if (total - reported >= READ_REPORT_BYTES) {
                reported = total
                withContext(Dispatchers.Main) { onProgress(total) }
            }
        }
        withContext(Dispatchers.Main) { onProgress(total) }
        output.toByteArray()
    }
}

/**
 * Import a folder that already exists on the computer running the design service. This is an
 * advanced action: the path is read there, never on the phone, so it has to be absolute for that
 * machine.
 */
@Composable
internal fun ImportFolderScreen(nav: NavHostController) {
    val api = rememberGatewayApi()
    val scope = rememberCoroutineScope()
    var path by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var imported by remember { mutableStateOf<FolderImport?>(null) }
    val bottomBar = rememberBottomBarPadding()

    fun submit() {
        val client = api ?: return
        val target = path.trim()
        if (target.isEmpty()) {
            error = "Type the folder's absolute path."
            return
        }
        if (!target.isHostAbsolutePath()) {
            error = "That path is not absolute. Start it at the computer's disk root, for example " +
                "/srv/project."
            return
        }
        error = null
        imported = null
        busy = true
        scope.launch {
            try {
                val answer = client.odPost(
                    OdPaths.IMPORT_FOLDER,
                    JsonObject(mapOf("baseDir" to JsonPrimitive(target))),
                )
                val root = answer as? JsonObject
                val project = root?.let(::OdProjectDetail)?.project
                imported = if (project == null || project.id.isBlank()) {
                    null
                } else {
                    FolderImport(
                        id = project.id,
                        name = project.name.ifBlank { "Untitled project" },
                        entry = root.string("entryFile"),
                        files = root.objects("files").size,
                    )
                }
                if (imported == null) {
                    error = "The folder was read, but the gateway's answer did not name the project."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = describe(e)
            } finally {
                busy = false
            }
        }
    }

    DesignScaffold(
        title = "Import folder",
        onBack = { nav.popBackStack() },
    ) { content ->
        if (api == null) {
            EmptyState(
                title = "Not paired",
                message = "Pair this phone with a design gateway to import a folder.",
                modifier = Modifier.fillMaxSize().then(content),
            )
            return@DesignScaffold
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .then(content)
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.md)
                .padding(bottom = bottomBar),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.lg),
        ) {
            SectionCard(
                title = "Where the folder lives",
                subtitle = "This is an advanced import for folders on the design computer, not on this phone.",
            ) {
                Text(
                    "The design service reads the folder itself, so the path must be absolute on that " +
                        "computer: it starts at the disk root, not at this phone's storage. Type the same " +
                        "path you would use there, such as /srv/project/landing-page.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }

            OutlinedTextField(
                value = path,
                onValueChange = {
                    path = it
                    if (error != null) error = null
                },
                label = { Text("Absolute path on the design computer") },
                placeholder = { Text("/srv/project/landing-page") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().heightIn(min = OpdSpacing.touchTarget),
            )

            if (busy) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            error?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            Button(
                onClick = ::submit,
                enabled = path.isNotBlank() && !busy,
                modifier = Modifier.fillMaxWidth().heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text(if (busy) "Importing…" else "Import folder")
            }

            imported?.let { result ->
                SectionCard(
                    title = "Imported",
                    subtitle = "The folder is now a project on the design service.",
                ) {
                    KeyValue("Project", result.name)
                    KeyValue("Entry file", result.entry)
                    if (result.files > 0) KeyValue("Files", result.files.toString())
                    Button(
                        onClick = { nav.navigate(ProjectDetailRoute(result.id)) { launchSingleTop = true } },
                        modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                    ) {
                        Text("Open project")
                    }
                }
            }
        }
    }
}

/** What a folder import produced, for the confirmation card. */
private class FolderImport(
    val id: String,
    val name: String,
    val entry: String?,
    val files: Int,
)

/**
 * Absolute on the host as a POSIX path, the only shape the gateway forwards: it starts at `/`.
 * A leading `//` is refused too, since a Windows host would read it as a network share; drive
 * letters, backslashes, control characters and over-long paths never leave the phone.
 */
internal fun String.isHostAbsolutePath(): Boolean {
    val text = trim()
    return text.startsWith("/") &&
        !text.startsWith("//") &&
        text.length <= MAX_HOST_PATH_LENGTH &&
        '\\' !in text &&
        text.none { it.isISOControl() }
}

/** The gateway refuses a folder path longer than this. */
private const val MAX_HOST_PATH_LENGTH = 4096
