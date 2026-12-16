package com.opdapk.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.ButtonDefaults
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.opdapk.core.data.LocalAppGraph
import com.opdapk.core.data.settings.Settings
import com.opdapk.core.data.settings.ThemeMode
import com.opdapk.core.designsystem.components.OpdSegmentedChoice
import com.opdapk.core.designsystem.components.opdTopBarExpandedHeight
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.ConnectionState
import com.opdapk.core.model.OpenDesignStatus
import com.opdapk.core.model.PipelineStatus
import kotlinx.coroutines.launch

/**
 * Gateway link, paired devices, appearance, and the one generation default that costs money.
 *
 * The whole screen is one vertical scroll; window insets are consumed before scrolling so the last
 * row stays reachable in landscape and at a large font scale.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onOpenLicences: () -> Unit,
    onPairAgain: () -> Unit,
    onPairDifferent: () -> Unit = onPairAgain,
    onOpenDevices: () -> Unit = {},
    onOpenDesignService: () -> Unit = {},
    onOpenIntegrations: () -> Unit = {},
    onOpenMemory: () -> Unit = {},
    onOpenMarketplace: () -> Unit = {},
    onMessage: suspend (String) -> Unit = {},
) {
    val graph = LocalAppGraph.current
    val settings by graph.settings.settings.collectAsStateWithLifecycle(Settings())
    val connection by graph.gateway.state.collectAsStateWithLifecycle()
    val viewModel: SettingsViewModel = viewModel(initializer = { SettingsViewModel(graph.gateway) })
    val devicesState by viewModel.devices.collectAsStateWithLifecycle()

    var confirmUnpair by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    // Re-entering Settings after visiting the devices screen refreshes the known device count.
    LifecycleResumeEffect(Unit) {
        viewModel.load(force = true)
        onPauseOrDispose { }
    }

    val pairedDeviceCount = (devicesState as? DevicesUiState.Loaded)?.devices?.size
    val devicesSubtitle = if (connection.loaded && connection.pairing == null) {
        "Pair a gateway first"
    } else {
        pairedDevicesSubtitle(pairedDeviceCount)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings", maxLines = 2) },
                expandedHeight = opdTopBarExpandedHeight(),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.md),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.lg),
        ) {
            Section("Gateway") {
                val endpoint = connection.pairing?.endpoint
                InfoRow("Address", endpoint?.displayName ?: "Not paired")
                InfoRow("Gateway", gatewayLabel(connection.status?.gateway?.let { "${it.name} ${it.version}" }, connection.pairing?.let { pairing ->
                    listOfNotNull(pairing.gatewayName, pairing.gatewayVersion)
                        .joinToString(" ")
                        .takeIf { it.isNotBlank() }
                }))
                InfoRow("State", connectionStateLabel(connection.state))
                InfoRow(
                    "Certificate",
                    when {
                        endpoint == null -> "Not paired"
                        endpoint.hasPin -> "Pinned certificate"
                        endpoint.isEmulatorHost -> "No certificate pin — emulator host alias"
                        endpoint.isLoopback -> "No certificate pin — loopback only"
                        else -> "No certificate pin"
                    },
                )
                val status = connection.status
                if (status != null) {
                    InfoRow("AMR", if (status.amr.configured) "Configured" else "Not configured")
                    InfoRow("Open Design", openDesignLabel(status.openDesign))
                    InfoRow("Media tools", mediaToolsLabel(status.pipeline))
                    InfoRow(
                        "Paid allowance",
                        formatDailyAllowance(
                            usedToday = status.budget.usedToday,
                            paidPerDay = status.budget.paidPerDay,
                        ),
                        supporting = status.budget.remaining?.let { "$it left today" },
                    )
                }
                connection.error?.takeIf { it.isNotBlank() }?.let { message ->
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                val unpairEnabled = connection.pairing != null
                val reconnectButton = @Composable { modifier: Modifier ->
                    FilledTonalButton(
                        onClick = { scope.launch { graph.gateway.refresh() } },
                        modifier = modifier.heightIn(min = OpdSpacing.touchTarget),
                        enabled = connection.pairing != null,
                    ) { Text("Reconnect") }
                }
                val unpairButton = @Composable { modifier: Modifier ->
                    OutlinedButton(
                        onClick = { confirmUnpair = true },
                        modifier = modifier.heightIn(min = OpdSpacing.touchTarget),
                        enabled = unpairEnabled,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        border = BorderStroke(
                            1.dp,
                            if (unpairEnabled) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
                            },
                        ),
                    ) { Text("Unpair") }
                }
                // Half a phone's width cannot hold "Reconnect" at a large font scale, so the two
                // buttons stack there instead of breaking a label mid-word.
                if (LocalDensity.current.fontScale > 1.3f) {
                    Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
                        reconnectButton(Modifier.fillMaxWidth())
                        unpairButton(Modifier.fillMaxWidth())
                    }
                } else {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
                        reconnectButton(Modifier.weight(1f))
                        unpairButton(Modifier.weight(1f))
                    }
                }
            }

            Section("Devices") {
                ActionRow(
                    title = "Paired devices",
                    subtitle = devicesSubtitle,
                    onClick = onOpenDevices,
                )
            }

            Section("Open Design") {
                ActionRow(
                    title = "Design service",
                    subtitle = "Privacy, instructions, account, media providers and Orbit",
                    onClick = onOpenDesignService,
                )
                ActionRow(
                    title = "Integrations",
                    subtitle = "Connectors and MCP servers",
                    onClick = onOpenIntegrations,
                )
                ActionRow(
                    title = "Memory",
                    subtitle = "Saved memories the design service keeps",
                    onClick = onOpenMemory,
                )
                ActionRow(
                    title = "Marketplace",
                    subtitle = "Plugin marketplaces and the plugins they list",
                    onClick = onOpenMarketplace,
                )
            }

            Section("Appearance") {
                Text("Theme", style = MaterialTheme.typography.titleSmall)
                OpdSegmentedChoice(
                    options = ThemeMode.entries.map { it.label },
                    selectedIndex = ThemeMode.entries.indexOf(settings.themeMode),
                    onSelect = { index ->
                        scope.launch { graph.settings.setThemeMode(ThemeMode.entries[index]) }
                    },
                )
                val dynamicSupported = android.os.Build.VERSION.SDK_INT >= 31
                SwitchRow(
                    title = "Match the wallpaper",
                    subtitle = if (dynamicSupported) {
                        "Use the system's material colours instead of the studio palette."
                    } else {
                        "Available on Android 12 and later."
                    },
                    checked = settings.dynamicColor,
                    onCheckedChange = { enabled -> scope.launch { graph.settings.setDynamicColor(enabled) } },
                    enabled = dynamicSupported,
                )
            }

            Section("Generation") {
                SwitchRow(
                    title = "Ask before paid calls",
                    subtitle = "Show the estimated cost before an image or video generation is sent.",
                    checked = settings.confirmPaidByDefault,
                    onCheckedChange = { enabled -> scope.launch { graph.settings.setConfirmPaidByDefault(enabled) } },
                )
            }

            Section("About") {
                InfoRow(
                    "Version",
                    "${com.opdapk.BuildConfig.VERSION_NAME} · ${com.opdapk.BuildConfig.BUILD_TYPE}",
                )
                ActionRow(
                    title = "Open-source licences",
                    subtitle = "Every bundled component and its licence",
                    onClick = onOpenLicences,
                )
            }

            OutlinedButton(
                onClick = onPairDifferent,
                modifier = Modifier.fillMaxWidth().heightIn(min = OpdSpacing.touchTarget),
            ) { Text("Pair a different gateway") }
        }
    }

    if (confirmUnpair) {
        AlertDialog(
            onDismissRequest = { confirmUnpair = false },
            title = { Text("Forget this gateway?") },
            text = { Text("The device token is removed from this phone. You can pair again with a new code.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmUnpair = false
                        scope.launch {
                            viewModel.forget().fold(
                                onSuccess = { onPairAgain() },
                                onFailure = { e ->
                                    onMessage(e.message?.takeIf { it.isNotBlank() } ?: "The gateway could not be forgotten.")
                                },
                            )
                        }
                    },
                ) { Text("Forget") }
            },
            dismissButton = { TextButton(onClick = { confirmUnpair = false }) { Text("Keep") } },
        )
    }
}

private val ThemeMode.label: String
    get() = when (this) {
        ThemeMode.SYSTEM -> "System"
        ThemeMode.LIGHT -> "Light"
        ThemeMode.DARK -> "Dark"
    }

private fun connectionStateLabel(state: ConnectionState): String = when (state) {
    ConnectionState.ONLINE -> "Online"
    ConnectionState.CONNECTING -> "Connecting"
    ConnectionState.OFFLINE -> "Offline"
    ConnectionState.UNAUTHORIZED -> "Access lost"
    ConnectionState.UNPAIRED -> "Not paired"
    ConnectionState.UNKNOWN -> "Unknown"
}

/** The gateway label from the live status, falling back to what pairing stored. */
private fun gatewayLabel(live: String?, stored: String?): String =
    live?.trim()?.takeIf { it.isNotEmpty() } ?: stored?.trim()?.takeIf { it.isNotEmpty() } ?: "—"

/**
 * `Reachable · desktop`, `Reachable · no renderer` or `Unreachable`; the renderer decides which
 * export formats the Design surface can offer.
 */
private fun openDesignLabel(status: OpenDesignStatus): String {
    if (!status.reachable) return "Unreachable"
    val renderer = status.renderer?.trim()?.takeIf { it.isNotEmpty() && it != "none" }
    return if (renderer == null) "Reachable · no renderer" else "Reachable · $renderer"
}

/** Names the tools that are missing rather than hiding a partial pipeline behind a tick. */
private fun mediaToolsLabel(pipeline: PipelineStatus): String {
    val missing = buildList {
        if (!pipeline.ffmpeg) add("ffmpeg")
        if (!pipeline.ffprobe) add("ffprobe")
        if (!pipeline.chromium) add("Chromium")
    }
    return if (missing.isEmpty()) {
        "ffmpeg, ffprobe, Chromium available"
    } else {
        "Missing ${missing.joinToString(", ")}"
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() },
        )
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(OpdSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
            ) {
                content()
            }
        }
    }
}

/**
 * A labelled value that wraps on both sides instead of clipping at a large font scale. The label
 * keeps its natural width (labels are one or two short words) so the value gets the rest of the
 * row, and values wrap as balanced paragraphs instead of leaving one word on the last line.
 */
@Composable
private fun InfoRow(label: String, value: String, supporting: String? = null) {
    // At 2.0 font scale a side-by-side label/value row breaks addresses and words mid-token.
    if (LocalDensity.current.fontScale > 1.3f) {
        Column(
            modifier = Modifier.fillMaxWidth().heightIn(min = OpdSpacing.touchTarget).padding(vertical = OpdSpacing.xs),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium.copy(lineBreak = LineBreak.Paragraph),
            )
            if (supporting != null) {
                Text(
                    text = supporting,
                    style = MaterialTheme.typography.bodySmall.copy(lineBreak = LineBreak.Paragraph),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        return
    }
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = OpdSpacing.touchTarget).padding(vertical = OpdSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.widthIn(max = 160.dp).padding(end = OpdSpacing.md),
        )
        Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.End) {
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium.copy(lineBreak = LineBreak.Paragraph),
                textAlign = TextAlign.End,
            )
            if (supporting != null) {
                Text(
                    text = supporting,
                    style = MaterialTheme.typography.bodySmall.copy(lineBreak = LineBreak.Paragraph),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.End,
                )
            }
        }
    }
}

/** A whole-row action with a chevron, so the touch target is the full width and at least 48 dp. */
@Composable
private fun ActionRow(title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = OpdSpacing.touchTarget)
            .clickable(onClick = onClick)
            .semantics(mergeDescendants = true) { role = Role.Button }
            .padding(vertical = OpdSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = OpdSpacing.sm)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Icon(
            imageVector = Icons.Outlined.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = OpdSpacing.touchTarget).padding(vertical = OpdSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = OpdSpacing.md)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}
