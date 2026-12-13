package com.opdapk.feature.pipeline

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.Asset
import com.opdapk.core.model.Platform
import com.opdapk.core.model.UploadSurface
import com.opdapk.core.model.obj
import com.opdapk.core.model.string
import com.opdapk.core.network.GatewayException

/**
 * The last step: a dry run by default, a live run only behind an explicit confirmation, and every
 * way out — upload or Android share — behind the same disclosure gate, so a synthetic asset never
 * leaves the app before the acknowledgement. Nothing here says a video was published.
 */
@Composable
internal fun PublishStep(
    state: PipelineUiState,
    onSurface: (String) -> Unit,
    onPrivacy: (String) -> Unit,
    onDryRun: () -> Unit,
    onExecute: () -> Unit,
    onShare: () -> Unit,
    onAcknowledge: () -> Unit,
    onDismissDisclosure: () -> Unit,
) {
    val platform = state.platform
    val asset = state.publishAsset
    var confirmExecute by remember { mutableStateOf(false) }
    var askDisclosureFor by remember { mutableStateOf<DisclosureRequest?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.lg)) {
        Card(
            shape = MaterialTheme.shapes.medium,
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(OpdSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
            ) {
                Text(
                    text = "Upload through the gateway",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { heading() },
                )
                if (asset == null || platform == null) {
                    MessageRow("Pick an asset and a platform first.", Tone.INFO)
                    return@Column
                }
                Text(
                    text = "${asset.name.ifBlank { "The selected asset" }} → ${platform.name}",
                    style = MaterialTheme.typography.bodyMedium,
                )
                when {
                    state.attachedMetadataAssetId != null ->
                        MessageRow("The metadata document from the previous step is attached.", Tone.OK)
                    state.metadataAssetId != null -> MessageRow(
                        "The metadata document was written for an earlier file, so it is not attached. " +
                            "Run the Metadata step again for this file.",
                        Tone.INFO,
                    )
                    // The title still travels from the Metadata step's field; only the document is missing.
                    else -> MessageRow(
                        "No metadata document is attached, so the upload carries no description, tags or declared disclosure.",
                        Tone.INFO,
                    )
                }

                Text("Transport", style = MaterialTheme.typography.labelLarge)
                if (!platform.hasAnyTransport()) {
                    MessageRow(
                        "${platform.name} has no working transport on this gateway. The upload will be refused; use the web uploader instead.",
                        Tone.ERROR,
                    )
                }
                platform.transportRows().forEach { row ->
                    TransportChoice(
                        row = row,
                        selected = state.selection.surface == row.id,
                        onSelect = { if (row.available) onSurface(row.id) },
                    )
                }
                Text(
                    text = transportExplanation(state.selection.surface),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                if (state.selection.surface == UploadSurface.API.wire && platform.id == "vimeo") {
                    Text("Privacy", style = MaterialTheme.typography.labelLarge)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                    ) {
                        listOf("nobody", "unlisted", "anybody", "contacts", "disable", "users").forEach { value ->
                            FilterChip(
                                selected = state.selection.privacy == value,
                                onClick = { onPrivacy(value) },
                                label = { Text(value) },
                                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                            )
                        }
                    }
                }

                if (state.disclosurePending) {
                    MessageRow(
                        "This asset is AI-generated. Acknowledge ${platform.name}'s disclosure step before an upload or a share.",
                        Tone.INFO,
                    )
                    OutlinedButton(
                        onClick = {
                            askDisclosureFor = DisclosureRequest(platform, asset)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = OpdSpacing.touchTarget),
                    ) {
                        Text("Read the disclosure step")
                    }
                } else if (state.acknowledged) {
                    MessageRow("Disclosure step acknowledged for ${platform.name}.", Tone.OK)
                }

                state.upload.job?.let { job -> com.opdapk.core.designsystem.components.JobProgressCard(job = job) }
                state.upload.message?.takeIf { state.upload.job == null }?.let { message ->
                    MessageRow(message, if (state.upload.failed) Tone.ERROR else Tone.INFO)
                }
                val outcome = state.upload.job?.takeIf { it.isTerminal }?.let { PipelineResults.upload(it) }
                outcome?.let { OutcomeView(it) }
                state.upload.job?.takeIf { it.isFailed() }?.let { UploadFailureCard(it) }

                if (!state.verifiedForUpload) {
                    MessageRow(
                        "Upload for real needs a passing Verify of this file for ${platform.name}. " +
                            "Run Verify first; a dry run works without it.",
                        Tone.INFO,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                ) {
                    Button(
                        onClick = {
                            if (state.disclosurePending) {
                                askDisclosureFor = DisclosureRequest(platform, asset)
                            } else {
                                onDryRun()
                            }
                        },
                        enabled = !state.upload.isActive && platform.hasAnyTransport(),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = OpdSpacing.touchTarget),
                    ) {
                        Text("Dry run")
                    }
                    OutlinedButton(
                        onClick = {
                            if (state.disclosurePending) {
                                askDisclosureFor = DisclosureRequest(platform, asset)
                            } else {
                                confirmExecute = true
                            }
                        },
                        enabled = !state.upload.isActive && platform.hasAnyTransport() && state.verifiedForUpload,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = OpdSpacing.touchTarget),
                    ) {
                        Text("Upload for real")
                    }
                }
                Text(
                    text = "A dry run sends nothing. A real upload hands the file to the transport above; it still does not publish anything.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Card(
            shape = MaterialTheme.shapes.medium,
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(OpdSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
            ) {
                Text(
                    text = "Share to an app on this device",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { heading() },
                )
                if (platform == null || asset == null) {
                    MessageRow("Pick an asset and a platform first.", Tone.INFO)
                } else if (PipelineShare.webOnly.contains(platform.id)) {
                    MessageRow(
                        "${platform.name} has no Android share target. Upload in the signed-in web uploader instead; this app does not push the file anywhere.",
                        Tone.INFO,
                    )
                    PipelineShare.webEntryUrl(platform)?.let { url ->
                        ExternalLink(text = "Open the ${platform.name} uploader", url = url)
                    }
                } else {
                    Text(
                        text = "The share sheet hands the file to the app you choose. That app owns the upload and its AI label; this app cannot verify either.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Button(
                        onClick = {
                            if (state.disclosurePending) {
                                askDisclosureFor = DisclosureRequest(platform, asset)
                            } else {
                                onShare()
                            }
                        },
                        enabled = !state.upload.isActive,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = OpdSpacing.touchTarget),
                    ) {
                        Text("Open the share sheet")
                    }
                }
                state.shareMessage?.let { message -> MessageRow(message, Tone.INFO) }
            }
        }
    }

    if (confirmExecute) {
        AlertDialog(
            onDismissRequest = { confirmExecute = false },
            title = { Text("Upload for real?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
                    Text(
                        "This sends ${asset?.name ?: "the asset"} to ${platform?.name ?: "the platform"} through " +
                            "${transportLabel(state.selection.surface)}. " +
                            "Nothing is published by this app: the transport hands the file over and you finish in the platform.",
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmExecute = false
                        onExecute()
                    },
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text("Send it")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirmExecute = false },
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text("Cancel")
                }
            },
        )
    }

    askDisclosureFor?.let { request ->
        com.opdapk.core.designsystem.components.DisclosureAckSheet(
            platform = request.platform,
            asset = request.asset,
            onAcknowledge = {
                askDisclosureFor = null
                onAcknowledge()
            },
            onDismiss = { askDisclosureFor = null },
        )
    }

    state.disclosureRequired?.let { error -> DisclosureRequiredDialog(error, onAcknowledge, onDismissDisclosure) }
}

/** What the app shows when the gateway itself refused an upload for a missing acknowledgement. */
@Composable
private fun DisclosureRequiredDialog(
    error: GatewayException,
    onAcknowledge: () -> Unit,
    onDismiss: () -> Unit,
) {
    val detail = error.detail
    val disclosure = detail?.obj("disclosure")
    val step = disclosure?.string("operatorStep")
    val field = disclosure?.string("field")
    val source = detail?.string("source")
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Disclosure not acknowledged") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
                Text(error.message)
                if (source != null) {
                    Text(
                        text = if (source == "metadata") {
                            "The metadata document declares synthetic media."
                        } else {
                            "The asset itself is synthetic."
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                step?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                field?.let {
                    Text(
                        text = "Field: $it",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = "Nothing was sent. Acknowledge the step and run the upload again.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onAcknowledge,
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text("I will set it")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text("Not now")
            }
        },
    )
}

private data class DisclosureRequest(val platform: Platform, val asset: Asset)

@Composable
private fun TransportChoice(row: TransportRow, selected: Boolean, onSelect: () -> Unit) {
    Surface(
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = OpdSpacing.touchTarget)
            .selectable(
                selected = selected,
                enabled = row.available,
                role = Role.RadioButton,
                onClick = onSelect,
            ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = OpdSpacing.md, vertical = OpdSpacing.sm),
            verticalAlignment = Alignment.Top,
        ) {
            RadioButton(selected = selected, onClick = null, enabled = row.available)
            Column(modifier = Modifier.padding(start = OpdSpacing.sm)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = if (row.available) Icons.Outlined.Movie else Icons.Outlined.CloudOff,
                        contentDescription = null,
                        tint = if (row.available) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(end = OpdSpacing.xs),
                    )
                    Text(
                        text = if (row.available) row.label else "${row.label} — not available here",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                if (row.detail.isNotBlank()) {
                    Text(
                        text = row.detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
