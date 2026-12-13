package com.opdapk.feature.design

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.navigation.NavHostController
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.components.SkeletonCardList
import com.opdapk.core.designsystem.theme.OpdSpacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Installing and uninstalling plugins on the paired design service. An install is one `POST` whose
 * answer is the daemon's progress stream: this screen shows each progress message, reports the one
 * terminal outcome, and never retries because a replay could install twice. Stopping only stops this
 * screen from waiting; the service may still finish the install.
 */
@Composable
internal fun PluginManageScreen(nav: NavHostController) {
    val api = rememberGatewayApi()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val load = rememberOdLoad { client ->
        client.odGet(OdPaths.PLUGINS, mapOf("summary" to "1")).catalogPage("plugins")
    }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingId by rememberSaveable { mutableStateOf<String?>(null) }
    var uninstalling by remember { mutableStateOf(false) }
    var installSource by rememberSaveable { mutableStateOf("") }
    var installing by remember { mutableStateOf(false) }
    var installProgress by remember { mutableStateOf<String?>(null) }
    var installError by remember { mutableStateOf<String?>(null) }
    var installJob by remember { mutableStateOf<Job?>(null) }
    val installed = remember(load.value) {
        load.value?.items?.map(::OdPluginInfo)?.filter { it.installed }.orEmpty()
    }
    val selected = installed.firstOrNull { it.id == selectedId }
    val pending = installed.firstOrNull { it.id == pendingId }
    val bottomBar = rememberBottomBarPadding()

    val startInstall: () -> Unit = {
        val client = api
        val source = installSource.trim()
        if (client != null && source.isNotEmpty()) {
            installJob = scope.launch {
                installing = true
                installProgress = null
                installError = null
                try {
                    client.odPostEvents(
                        OdPaths.PLUGINS_INSTALL,
                        buildJsonObject { put("source", source) },
                    ).pluginInstallFrames().collect { frame ->
                        when (frame) {
                            is PluginInstallFrame.Progress -> installProgress = frame.message
                            is PluginInstallFrame.Success -> {
                                installSource = ""
                                snackbar.showSnackbar("${frame.pluginId} was installed.")
                                load.reload()
                            }

                            is PluginInstallFrame.Failed -> installError = frame.message
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    installError = describe(e)
                } finally {
                    installing = false
                    installProgress = null
                    installJob = null
                }
            }
        }
    }

    DesignScaffold(
        title = "Manage plugins",
        onBack = { nav.popBackStack() },
        snackbar = snackbar,
        actions = {
            IconButton(
                onClick = { load.reload() },
                enabled = api != null,
                modifier = Modifier.size(OpdSpacing.touchTarget),
            ) {
                Icon(Icons.Outlined.Refresh, contentDescription = "Refresh list")
            }
        },
    ) { modifier ->
        if (api == null) {
            EmptyState(
                title = "Not connected",
                message = "Pair this device with the design service to see its plugins.",
                modifier = modifier.fillMaxSize(),
            )
            return@DesignScaffold
        }
        Column(
            modifier = modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm)
                .padding(bottom = bottomBar),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
        ) {
            SectionCard(title = "Plugins change the design service") {
                Text(
                    text = "A plugin adds new ways to make and render designs. Installing or removing one changes the design service for every project on it, not only the project you have open.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }

            SectionCard(
                title = "Uninstall a plugin",
                subtitle = "Removes the plugin from the design service for every project.",
            ) {
                when {
                    load.value == null && load.error != null -> {
                        Text(
                            text = load.error,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                        OutlinedButton(
                            onClick = { load.reload() },
                            modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                        ) {
                            Text("Try again")
                        }
                    }

                    load.value == null -> SkeletonCardList(count = 2)

                    installed.isEmpty() -> Text(
                        text = "No plugins are installed on this design service.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    else -> {
                        Text(
                            text = "Choose a plugin to remove.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        installed.forEach { plugin ->
                            InstalledPluginRow(
                                plugin = plugin,
                                selected = plugin.id == selectedId,
                                enabled = !uninstalling,
                                onSelect = { selectedId = plugin.id },
                            )
                        }
                        if (uninstalling) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                        if (selected != null) {
                            Button(
                                onClick = { pendingId = selected.id },
                                enabled = !uninstalling,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error,
                                    contentColor = MaterialTheme.colorScheme.onError,
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = OpdSpacing.touchTarget),
                            ) {
                                Text("Uninstall ${selected.title}")
                            }
                        }
                    }
                }
            }

            SectionCard(title = "Install a plugin") {
                Text(
                    text = "A plugin is installed on the design service itself, from a marketplace id or link. Installing one changes the design service for every project on it.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedTextField(
                    value = installSource,
                    onValueChange = { installSource = it.take(INSTALL_SOURCE_MAX) },
                    label = { Text("Plugin id or link") },
                    singleLine = true,
                    enabled = !installing,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (installing) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    installProgress?.let { message ->
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                installError?.let { message ->
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Button(
                    onClick = startInstall,
                    enabled = installSource.isNotBlank() && !installing,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text(if (installing) "Installing…" else "Install plugin")
                }
                if (installing) {
                    Text(
                        text = "Stopping only stops this screen from waiting. The design service may still finish the install.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(
                        onClick = { installJob?.cancel() },
                        modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                    ) {
                        Text("Stop waiting")
                    }
                }
            }
        }
    }

    if (pending != null) {
        ConfirmDialog(
            title = "Uninstall ${pending.title}?",
            message = "The plugin is removed from the design service, and every project on that service stops using it. This cannot be undone.",
            confirmLabel = "Uninstall",
            destructive = true,
            onDismiss = { pendingId = null },
            onConfirm = {
                pendingId = null
                val client = api
                if (client == null) {
                    scope.launch { snackbar.showSnackbar("Pair with the design service before removing a plugin.") }
                } else {
                    scope.launch {
                        uninstalling = true
                        try {
                            client.odPost(OdPaths.pluginUninstall(pending.id))
                            selectedId = null
                            snackbar.showSnackbar("${pending.title} was uninstalled.")
                            load.reload()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            snackbar.showSnackbar(describe(e))
                        } finally {
                            uninstalling = false
                        }
                    }
                }
            },
        )
    }
}

private const val INSTALL_SOURCE_MAX = 512

@Composable
private fun InstalledPluginRow(
    plugin: OdPluginInfo,
    selected: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onSelect,
            )
            .padding(vertical = OpdSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        ) {
            Text(text = plugin.title, style = MaterialTheme.typography.bodyLarge)
            plugin.version?.takeIf { it.isNotBlank() }?.let { version ->
                Text(
                    text = "Version $version",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
