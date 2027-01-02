package com.opdapk.feature.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.opdapk.core.connect.Problem
import com.opdapk.core.connect.Service
import com.opdapk.core.connect.Transfer
import com.opdapk.core.connect.publish.Draft
import com.opdapk.core.connect.ui.DrivePicker
import com.opdapk.core.connect.ui.PublishActions
import com.opdapk.core.connect.ui.PublishPage
import com.opdapk.core.connect.ui.RepositoryPicker
import com.opdapk.core.connect.ui.ServicePage
import com.opdapk.core.connect.ui.TransferProgress
import com.opdapk.core.connect.ui.isConnected
import com.opdapk.core.connect.ui.rememberPhone
import com.opdapk.core.data.LocalAppGraph
import com.opdapk.core.data.connect.AssetCourier
import com.opdapk.core.data.connect.sharedFileName
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.Asset
import com.opdapk.core.network.GatewayApi
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

/** What can be done with a file and another service, each on a page over the Library. */
internal enum class FilePage(val title: String, val service: Service?) {
    PUBLISH("Publish", null),
    TO_DRIVE("Save to Google Drive", Service.DRIVE),
    TO_GITHUB("Save to GitHub", Service.GITHUB),
    FROM_DRIVE("Add from Google Drive", Service.DRIVE),
}

/**
 * Draws [page]. A service that is not connected yet shows its sign-in first, in the same place, so that
 * nobody has to look for it in Settings and find the way back.
 */
@Composable
internal fun FilePages(
    page: FilePage,
    asset: Asset?,
    api: GatewayApi?,
    onClose: () -> Unit,
    /** A file came into the Library, with the words that say so. */
    onArrived: (asset: String, words: String) -> Unit,
) {
    val graph = LocalAppGraph.current
    var signIn by rememberSaveable { mutableStateOf<String?>(null) }
    val wanted = signIn?.let(Service::of) ?: page.service?.takeIf { isConnected(graph.connections, it) != true }
    val back = { if (signIn != null) signIn = null else onClose() }
    BackHandler(onBack = back)
    if (wanted != null) {
        val connected = isConnected(graph.connections, wanted)
        LaunchedEffect(connected) { if (connected == true) signIn = null }
        return Page(if (signIn != null) wanted.label else page.title, back) { ServicePage(wanted, graph.connections, graph.signIn, rememberPhone()) }
    }
    when {
        page == FilePage.FROM_DRIVE -> FromDrive(onClose, onArrived)
        asset == null || api == null -> Page(page.title, onClose) { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        page == FilePage.PUBLISH -> Publish(asset, api, onClose) { signIn = it.id }
        page == FilePage.TO_DRIVE -> ToDrive(asset, api, onClose)
        else -> ToGitHub(asset, api, onClose)
    }
}

@Composable
private fun Bar(title: String, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = OpdSpacing.sm), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack, modifier = Modifier.size(OpdSpacing.touchTarget)) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back") }
        Text(
            title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(horizontal = OpdSpacing.sm, vertical = OpdSpacing.md).semantics { heading() },
        )
    }
}

/** A column that scrolls, at a width that stays readable on a tablet. */
@Composable
private fun Page(title: String, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) = Column(Modifier.fillMaxSize()) {
    Bar(title, onBack)
    Box(
        Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.lg), content = content,
        )
    }
}

@Composable
private fun Quiet(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

private val DraftSaver = Saver<Draft, String>(save = { Json.encodeToString(Draft.serializer(), it) }, restore = { Json.decodeFromString(Draft.serializer(), it) })

@Composable
private fun Publish(asset: Asset, api: GatewayApi, onClose: () -> Unit, onSignIn: (Service) -> Unit) {
    val graph = LocalAppGraph.current
    val courier = graph.courier
    val scope = rememberCoroutineScope()
    val all by graph.transfers.state.collectAsStateWithLifecycle()
    var draft by rememberSaveable(asset.id, stateSaver = DraftSaver) { mutableStateOf(courier.drafts[asset.id] ?: Draft(synthetic = asset.requiresDisclosure)) }
    val media = remember(asset) { courier.media(asset) }

    fun change(next: Draft) {
        draft = next
        courier.drafts[asset.id] = next
    }

    val actions = object : PublishActions {
        override fun change(draft: Draft) = change(draft)

        override fun connect(service: Service) {
            // A sign-in that has ended is in the way of a new one.
            scope.launch {
                graph.connections.signOut(service)
                onSignIn(service)
            }
        }

        override fun publish(services: List<Service>) = services.forEach { courier.publish(api, asset, it, draft) }

        override fun cancel(service: Service) = graph.transfers.forget(AssetCourier.publishing(asset.id, service))

        override fun again(service: Service) {
            graph.transfers.forget(AssetCourier.publishing(asset.id, service))
            scope.launch { graph.connections.publisher.forget(service, asset.id) }
        }
    }
    Page(FilePage.PUBLISH.title, onClose) {
        Text(asset.name.ifBlank { sharedFileName(asset) }, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        PublishPage(
            draft, media, asset.requiresDisclosure, asset.id, graph.connections,
            Service.platforms.mapNotNull { service -> all[AssetCourier.publishing(asset.id, service)]?.let { service to it } }.toMap(), rememberPhone(), actions,
        )
        Quiet("The phone sends the file itself, straight to each platform. You can leave this page while it does.")
    }
}

@Composable
private fun ToDrive(asset: Asset, api: GatewayApi, onClose: () -> Unit) {
    val graph = LocalAppGraph.current
    val name = AssetCourier.saving(asset.id, Service.DRIVE)
    val all by graph.transfers.state.collectAsStateWithLifecycle()
    val transfer = all[name]
    Page(FilePage.TO_DRIVE.title, onClose) {
        Text(sharedFileName(asset), style = MaterialTheme.typography.titleMedium)
        Quiet("It goes into the folder ${graph.connections.appName} in your Drive, where only you can see it until you share it.")
        TransferProgress(transfer, rememberPhone()) { graph.transfers.forget(name) }
        Button(
            onClick = { graph.courier.saveToDrive(api, asset) }, enabled = transfer !is Transfer.Running, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
        ) { Text(if (transfer is Transfer.Done) "Save it once more" else "Save") }
    }
}

@Composable
private fun ToGitHub(asset: Asset, api: GatewayApi, onClose: () -> Unit) {
    val graph = LocalAppGraph.current
    val name = AssetCourier.saving(asset.id, Service.GITHUB)
    val all by graph.transfers.state.collectAsStateWithLifecycle()
    val transfer = all[name]
    val busy = transfer is Transfer.Running
    val last = remember { graph.courier.lastTarget }
    var picking by rememberSaveable { mutableStateOf(false) }
    var repository by rememberSaveable { mutableStateOf(last?.repository) }
    var branch by rememberSaveable { mutableStateOf(last?.branch.orEmpty()) }
    var path by rememberSaveable { mutableStateOf(sharedFileName(asset)) }
    var acknowledged by rememberSaveable { mutableStateOf(false) }
    if (picking) {
        BackHandler { picking = false }
        return Column(Modifier.fillMaxSize()) {
            Bar("Pick a repository") { picking = false }
            RepositoryPicker(graph.connections.github, onlyMine = true, onPick = {
                repository = it.name
                branch = it.branch
                picking = false
            }, Modifier.imePadding())
        }
    }
    val target = repository
    fun save(overwrite: Boolean) {
        if (target != null) graph.courier.saveToGitHub(api, asset, target, branch.trim(), path.trim().trim('/'), overwrite, acknowledged)
    }

    Page(FilePage.TO_GITHUB.title, onClose) {
        OutlinedButton(onClick = { picking = true }, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text(target ?: "Pick a repository") }
        if (target != null) {
            Line("Save as", path, !busy, "Folders go in front, such as media/${sharedFileName(asset)}") { path = it }
            Line("Branch", branch, !busy, "A branch that does not exist yet is made. Leave it empty for the main one.") { branch = it.filterNot(Char::isWhitespace) }
        }
        if (asset.requiresDisclosure) {
            Row(
                Modifier.fillMaxWidth().toggleable(acknowledged, enabled = !busy, role = Role.Checkbox) { acknowledged = it }.heightIn(min = 56.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(OpdSpacing.md),
            ) {
                Checkbox(acknowledged, onCheckedChange = null)
                Text("I know that this file was made with AI. The commit says so.", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            }
        }
        TransferProgress(transfer, rememberPhone()) { graph.transfers.forget(name) }
        Button(
            onClick = { save(overwrite = false) }, enabled = !busy && target != null && path.isNotBlank() && (acknowledged || !asset.requiresDisclosure),
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
        ) { Text("Save") }
        if (transfer is Transfer.Failed && transfer.problem == Problem.CONFLICT) {
            TextButton(onClick = { save(overwrite = true) }, modifier = Modifier.heightIn(min = OpdSpacing.touchTarget)) { Text("Replace it with this file") }
        }
    }
}

@Composable
private fun Line(label: String, value: String, enabled: Boolean, hint: String, onChange: (String) -> Unit) = OutlinedTextField(
    value = value, onValueChange = onChange, enabled = enabled, singleLine = true, modifier = Modifier.fillMaxWidth(), label = { Text(label) },
    supportingText = { Text(hint) }, keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
)

/** A picker, and in its place the transfer once a file was picked. Leaves by itself when that worked. */
@Composable
private fun FromDrive(onClose: () -> Unit, onArrived: (asset: String, words: String) -> Unit) {
    val graph = LocalAppGraph.current
    val all by graph.transfers.state.collectAsStateWithLifecycle()
    val transfer = all[AssetCourier.BRINGING_IN]
    val forget = { graph.transfers.forget(AssetCourier.BRINGING_IN) }
    LaunchedEffect(transfer) {
        if (transfer is Transfer.Done) {
            forget()
            transfer.outcome.opens?.let { onArrived(it, transfer.outcome.text) } ?: onClose()
        }
    }
    if (transfer == null) {
        Column(Modifier.fillMaxSize()) {
            Bar(FilePage.FROM_DRIVE.title, onClose)
            DrivePicker(
                graph.connections.drive, accepts = { file -> file.mime.substringBefore('/') in listOf("image", "video", "audio") }, onPick = graph.courier::bringIn,
                Modifier.imePadding(),
            )
        }
    } else {
        Page(FilePage.FROM_DRIVE.title, onClose) {
            TransferProgress(transfer, rememberPhone(), forget)
            if (transfer is Transfer.Failed) Button(onClick = forget, modifier = Modifier.heightIn(min = 52.dp)) { Text("Pick again") }
        }
    }
}
