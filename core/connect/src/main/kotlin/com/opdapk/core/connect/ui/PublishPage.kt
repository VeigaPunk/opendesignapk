package com.opdapk.core.connect.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.opdapk.core.connect.Connections
import com.opdapk.core.connect.Media
import com.opdapk.core.connect.Phone
import com.opdapk.core.connect.Problem
import com.opdapk.core.connect.Service
import com.opdapk.core.connect.Transfer
import com.opdapk.core.connect.publish.Audience
import com.opdapk.core.connect.publish.Channel
import com.opdapk.core.connect.publish.Draft
import com.opdapk.core.connect.publish.Publication
import com.opdapk.core.connect.publish.Step
import com.opdapk.core.designsystem.components.OpdCard
import com.opdapk.core.designsystem.theme.OpdSpacing

/** What a tap on this page asks the app for. */
interface PublishActions {
    fun change(draft: Draft)

    /** Shows the sign-in of a platform that is not connected yet. */
    fun connect(service: Service)
    fun publish(services: List<Service>)
    fun cancel(service: Service)

    /** Forgets that [service] had this file, so that it can go there once more. */
    fun again(service: Service)
}

private const val MUSIC = "https://www.tiktok.com/legal/page/global/music-usage-confirmation/en"

/** The words for a post and the platforms it goes to, all at once. Belongs into something that scrolls. */
@Composable
fun PublishPage(
    draft: Draft,
    media: Media,
    /** The app knows that a model made the file, so nobody can say otherwise here. */
    madeByModel: Boolean,
    source: String,
    connections: Connections,
    transfers: Map<Service, Transfer>,
    phone: Phone,
    actions: PublishActions,
    modifier: Modifier = Modifier,
) {
    val connected by connections.state.collectAsState()
    val records by connections.publisher.records.collectAsState()
    LaunchedEffect(Unit) {
        connections.load()
        connections.publisher.load()
    }
    val accounts = connected
    val posts = records
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(OpdSpacing.lg)) {
        if (accounts == null || posts == null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            return@Column
        }
        val here = posts.filter { it.source == source }.associateBy { it.service }
        fun free(service: Service) = transfers[service] !is Transfer.Running && here[service.id]?.finished != true
        val limits = Service.platforms.associateWith(Channel::limitsOf)
        // A picture is offered only to those that take one.
        val platforms = if (media.mime.startsWith("image/")) Service.platforms.filter { limits.getValue(it).images } else Service.platforms
        val chosen = platforms.filter { it.id in draft.chosen && accounts.account(it) != null && free(it) }

        OutlinedTextField(
            value = draft.title, onValueChange = { actions.change(draft.copy(title = it)) }, modifier = Modifier.fillMaxWidth(), label = { Text("Title") },
            maxLines = 3, keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences),
        )
        OutlinedTextField(
            value = draft.description, onValueChange = { actions.change(draft.copy(description = it)) }, modifier = Modifier.fillMaxWidth(), label = { Text("Description") },
            minLines = 3, maxLines = 10, keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences),
        )
        OutlinedTextField(
            value = draft.tags, onValueChange = { actions.change(draft.copy(tags = it)) }, modifier = Modifier.fillMaxWidth(), label = { Text("Tags") },
            supportingText = { Text("Separated by commas. Platforms without a field for tags leave them out.") },
        )

        Text("Where to", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        if (platforms.size < Service.platforms.size) Quiet("This app sends pictures to ${names(platforms)}, and videos to all ${Service.platforms.size} platforms.")
        Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
            platforms.forEach { service ->
                val account = accounts.account(service)
                PlatformCard(
                    service, account?.label, service in chosen, draft, limits.getValue(service).audiences, if (service in chosen) draft.problem(service, media) else null,
                    transfers[service], here[service.id], phone, actions,
                )
            }
        }

        val forKids = chosen.filter { limits.getValue(it).asksKids }
        if (forKids.isNotEmpty()) SwitchRow("Made for children", "${names(forKids)} has to know.", draft.madeForKids) { actions.change(draft.copy(madeForKids = it)) }
        val unlabelled = if (draft.synthetic) chosen.filterNot { limits.getValue(it).labelsSynthetic } else emptyList()
        SwitchRow(
            "Made with AI",
            if (madeByModel) "A model made this file, so platforms with a label for that get it." else "Platforms with a label for that get it.",
            draft.synthetic, enabled = !madeByModel,
        ) { actions.change(draft.copy(synthetic = it)) }
        // What a model made never goes out without the person having said so once.
        val asks = unlabelled.isNotEmpty() || madeByModel && chosen.isNotEmpty()
        if (asks) {
            Row(
                Modifier.fillMaxWidth().toggleable(draft.disclosed, role = Role.Checkbox) { actions.change(draft.copy(disclosed = it)) }.heightIn(min = 56.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(OpdSpacing.md),
            ) {
                Checkbox(draft.disclosed, onCheckedChange = null)
                Text(
                    if (unlabelled.isEmpty()) "I know that this will be labelled as made with AI." else "There is no label for it on ${names(unlabelled)}. My text says that this was made with AI.",
                    style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f),
                )
            }
        }
        if (Service.TIKTOK in chosen) {
            Quiet("By posting, you agree to TikTok's Music Usage Confirmation.")
            TextButton(onClick = { phone.open(MUSIC) }) { Text("Read it") }
        }
        Button(
            onClick = { actions.publish(chosen) }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            enabled = chosen.isNotEmpty() && chosen.all { draft.problem(it, media) == null } && (!asks || draft.disclosed),
        ) { Text(if (chosen.isEmpty()) "Publish" else "Publish to ${names(chosen)}") }
    }
}

private fun names(services: List<Service>): String = when (services.size) {
    0 -> ""
    1 -> services[0].label
    2, 3 -> services.dropLast(1).joinToString(", ") { it.label } + " and " + services.last().label
    else -> "${services.size} platforms"
}

@Composable
private fun PlatformCard(
    service: Service, account: String?, chosen: Boolean, draft: Draft, audiences: List<Audience>, problem: String?, transfer: Transfer?, record: Publication?, phone: Phone, actions: PublishActions,
) {
    val running = transfer is Transfer.Running
    val finished = !running && record?.finished == true
    OpdCard {
        val open = account == null || running || finished
        Row(
            Modifier.fillMaxWidth().then(
                if (open) Modifier else Modifier.toggleable(chosen, role = Role.Switch) { on -> actions.change(draft.copy(chosen = if (on) draft.chosen + service.id else draft.chosen - service.id)) },
            ).heightIn(min = 64.dp).padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(OpdSpacing.md),
        ) {
            Icon(service.icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Column(Modifier.weight(1f)) {
                Text(service.label, style = MaterialTheme.typography.titleSmall)
                if (account != null) Text(account, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            when {
                account == null -> OutlinedButton(onClick = { actions.connect(service) }, modifier = Modifier.heightIn(min = OpdSpacing.touchTarget)) { Text("Connect") }
                !running && !finished -> Switch(chosen, onCheckedChange = null)
            }
        }
        if (account == null && transfer == null) return@OpdCard
        Column(Modifier.padding(start = OpdSpacing.lg, end = OpdSpacing.lg, bottom = OpdSpacing.md), verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
            when {
                running -> TransferProgress(transfer, phone) { actions.cancel(service) }
                record != null && finished -> Posted(service, record, phone, actions)
                else -> {
                    if (chosen) {
                        AudienceChoice(service, draft, audiences, actions)
                        problem?.let { Problem(it) }
                    }
                    if (transfer is Transfer.Failed) {
                        Problem(transfer.message)
                        if (transfer.problem == Problem.UNCERTAIN) OutlinedButton(onClick = { actions.again(service) }) { Text("It is not there, let me post it again") }
                        if (transfer.problem == Problem.SIGNED_OUT) OutlinedButton(onClick = { actions.connect(service) }) { Text("Sign in again") }
                    } else if (record != null) {
                        Quiet("An upload from earlier was not finished. It goes on when you publish.")
                    }
                }
            }
        }
    }
}

@Composable
private fun Posted(service: Service, record: Publication, phone: Phone, actions: PublishActions) {
    Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        Text(if (record.step == Step.DRAFT) "Waiting as a draft" else "Published", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        record.note?.let { Quiet(it) }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
        record.link?.let { link -> OutlinedButton(onClick = { phone.open(link) }, modifier = Modifier.heightIn(min = OpdSpacing.touchTarget)) { Text("Open") } }
        TextButton(onClick = { actions.again(service) }, modifier = Modifier.heightIn(min = OpdSpacing.touchTarget)) { Text("Post once more") }
    }
}

@Composable
private fun AudienceChoice(service: Service, draft: Draft, audiences: List<Audience>, actions: PublishActions) {
    var open by remember { mutableStateOf(false) }
    val picked = draft.audience(service)
    if (audiences.size == 1) return Quiet("Visible to: ${audiences[0].label.lowercase()}")
    Box {
        OutlinedButton(onClick = { open = true }, modifier = Modifier.heightIn(min = OpdSpacing.touchTarget)) {
            Text(picked?.label ?: "Who can see it?")
            Icon(Icons.Outlined.ArrowDropDown, contentDescription = null)
        }
        DropdownMenu(open, { open = false }) {
            audiences.forEach { audience ->
                DropdownMenuItem({ Text(audience.label) }, onClick = {
                    open = false
                    actions.change(draft.copy(audiences = draft.audiences + (service.id to audience)))
                })
            }
        }
    }
}

/** A line that is on or off, tapped anywhere. */
@Composable
fun SwitchRow(title: String, about: String, on: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(on, enabled = enabled, role = Role.Switch, onValueChange = onChange).heightIn(min = 56.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(OpdSpacing.lg),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(about, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(on, onCheckedChange = null, enabled = enabled)
    }
}
