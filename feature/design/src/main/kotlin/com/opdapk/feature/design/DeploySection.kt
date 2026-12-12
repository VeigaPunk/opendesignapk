package com.opdapk.feature.design

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.long
import com.opdapk.core.model.string
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The deploy section of a project: what is published already, what a deploy would upload, and the
 * one action that publishes it. Deploying is never a single tap: the confirmation asks for the
 * project name (or the word DEPLOY) before the button turns on.
 */
@Composable
internal fun DeploySection(projectId: String, entry: String?, projectName: String) {
    val api = rememberGatewayApi()
    val deploymentsLoad = rememberOdCachedLoad("deployments:$projectId", projectId) { client ->
        client.odGet(OdPaths.projectDeployments(projectId))
    }
    val scope = rememberCoroutineScope()
    val context = rememberOdContext()

    var preflight by remember { mutableStateOf<OdDeployPreflight?>(null) }
    var preflightError by rememberSaveable { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    var confirming by rememberSaveable { mutableStateOf(false) }
    var deploying by remember { mutableStateOf(false) }
    var deployError by rememberSaveable { mutableStateOf<String?>(null) }
    var deployedMessage by rememberSaveable { mutableStateOf<String?>(null) }

    SectionCard(
        title = "Deploy",
        subtitle = "Publish the project to its deployment provider.",
    ) {
        Text(
            text = "Check what will be uploaded first. A deploy publishes the entry page and every " +
                "file it needs, and cannot be undone from this app.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (entry == null) {
            Text(
                text = "This project has no HTML page to deploy yet. Finish a run that writes one, " +
                    "then come back here.",
                style = MaterialTheme.typography.bodyMedium,
            )
        } else {
            KeyValue("Entry page", entry)
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        ) {
            OutlinedButton(
                onClick = {
                    val target = entry ?: return@OutlinedButton
                    preflightError = null
                    checking = true
                    scope.launch {
                        try {
                            val client = api ?: return@launch
                            val answer = client.odPost(
                                OdPaths.projectDeployPreflight(projectId),
                                JsonObject(mapOf("fileName" to JsonPrimitive(target))),
                            )
                            preflight = OdDeployPreflight(answer as? JsonObject ?: JsonObject(emptyMap()))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            preflightError = describe(e)
                        } finally {
                            checking = false
                        }
                    }
                },
                enabled = entry != null && !checking && !deploying,
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text(if (checking) "Checking…" else "Check what will deploy")
            }
            Button(
                onClick = { confirming = true },
                enabled = entry != null && !checking && !deploying,
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text(if (deploying) "Deploying…" else "Deploy project")
            }
        }

        preflightError?.let { message ->
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }

        preflight?.let { check ->
            Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
                Text(
                    text = "This deploy will upload",
                    style = MaterialTheme.typography.titleSmall,
                )
                KeyValue("Provider", check.providerId)
                KeyValue("Entry page", check.entry)
                KeyValue("Files", check.totalFiles.toString())
                KeyValue("Total size", formatBytes(check.totalBytes))
                if (check.warnings.isNotEmpty()) {
                    Text(
                        text = "Warnings",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    check.warnings.forEach { warning ->
                        Row(horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
                            Text("•", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = warning,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }

        deployedMessage?.let { message ->
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        deployError?.let { message ->
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
        }

        Text(
            text = "Deployments",
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.padding(top = OpdSpacing.xs),
        )
        OdLoadBox(
            load = deploymentsLoad,
            emptyTitle = "No deployments yet",
            emptyMessage = "A deploy that finishes appears here with its address.",
            skeletonRows = 1,
            isEmpty = { it.deployments().isEmpty() },
        ) { answer ->
            Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
                answer.deployments().forEach { deployment ->
                    DeploymentRow(
                        raw = deployment,
                        onOpen = { url -> openExternal(context, url) },
                    )
                }
            }
        }
    }

    if (confirming) {
        DeployConfirmationDialog(
            projectName = projectName,
            onDismiss = { confirming = false },
            onConfirm = {
                confirming = false
                val target = entry ?: return@DeployConfirmationDialog
                deployError = null
                deployedMessage = null
                deploying = true
                scope.launch {
                    try {
                        val client = api ?: return@launch
                        val answer = client.odPost(
                            OdPaths.projectDeploy(projectId),
                            JsonObject(mapOf("fileName" to JsonPrimitive(target))),
                        )
                        val gatewayMessage = (answer as? JsonObject)?.string("message")
                        deployedMessage = gatewayMessage?.takeIf { it.isNotBlank() }
                            ?: "Deployment started. Its address appears here when it finishes."
                        deploymentsLoad.reload()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        deployError = describe(e)
                    } finally {
                        deploying = false
                    }
                }
            },
        )
    }
}

/**
 * The strong confirmation for a deploy: the confirm button only turns on once the typed text
 * matches the project's name or the word DEPLOY.
 */
@Composable
private fun DeployConfirmationDialog(
    projectName: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    var typed by rememberSaveable { mutableStateOf("") }
    val wanted = projectName.trim()
    val typedText = typed.trim()
    val confirmed = typedText.isNotEmpty() &&
        (typedText == wanted || typedText.equals("DEPLOY", ignoreCase = true))
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Deploy this project?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
                Text(
                    text = "This publishes the project to its deployment provider where anyone with " +
                        "the address can open it.",
                )
                Text(
                    text = if (wanted.isEmpty()) {
                        "Type DEPLOY to confirm."
                    } else {
                        "Type the project name or DEPLOY to confirm."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = typed,
                    onValueChange = { typed = it },
                    label = { Text("Confirmation") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = OpdSpacing.touchTarget),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                enabled = confirmed,
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text("Deploy")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text("Cancel")
            }
        },
    )
}

@Composable
private fun DeploymentRow(raw: JsonObject, onOpen: (String) -> Unit) {
    val status = raw.string("status")
    val url = raw.string("url")
        ?: raw.string("deploymentUrl")
        ?: raw.string("domain")?.let { domain -> "https://$domain" }
    val provider = raw.string("providerId")
    val createdAt = raw.long("createdAt")
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = OpdSpacing.xs),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
    ) {
        Text(
            text = provider?.takeIf { it.isNotBlank() } ?: "Deployment",
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        val details = buildList {
            status?.takeIf { it.isNotBlank() }?.let { add(it.replaceFirstChar(Char::uppercase)) }
            formatTime(createdAt)?.let(::add)
        }.joinToString(" · ")
        if (details.isNotEmpty()) {
            Text(
                text = details,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (!url.isNullOrBlank()) {
            val openable = url.startsWith("http://") || url.startsWith("https://")
            val linkModifier = Modifier
                .fillMaxWidth()
                .heightIn(min = OpdSpacing.touchTarget)
                .then(
                    if (openable) {
                        Modifier.clickable(role = Role.Button) { onOpen(url) }
                    } else {
                        Modifier
                    },
                )
                .padding(vertical = OpdSpacing.sm)
            Text(
                text = url,
                style = MaterialTheme.typography.bodySmall,
                color = if (openable) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = linkModifier,
            )
        }
    }
}
