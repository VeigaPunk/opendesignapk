package com.opdapk.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.opdapk.core.data.LocalAppGraph
import com.opdapk.core.data.connection.ConnectionSnapshot
import com.opdapk.core.data.settings.Settings
import com.opdapk.core.data.settings.ThemeMode
import com.opdapk.core.designsystem.components.OpdCard
import com.opdapk.core.designsystem.components.OpdSegmentedChoice
import com.opdapk.core.designsystem.components.OpdSwitchRow
import com.opdapk.core.designsystem.components.StatusPill
import com.opdapk.core.designsystem.components.StatusTone
import com.opdapk.core.designsystem.components.opdTopBarColors
import com.opdapk.core.designsystem.components.opdTopBarExpandedHeight
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.ConnectionState
import com.opdapk.core.model.OPEN_DESIGN_CLOUD_NAME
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
    onUseKey: () -> Unit = onPairAgain,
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

    val cloud = connection.isCloud
    var confirmUnpair by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    // Re-entering Settings after visiting the devices screen refreshes the known device count.
    LifecycleResumeEffect(cloud) {
        if (!cloud) viewModel.load(force = true)
        onPauseOrDispose { }
    }

    val pairedDeviceCount = (devicesState as? DevicesUiState.Loaded)?.devices?.size
    val devicesSubtitle = if (connection.loaded && connection.pairing == null) {
        "Pair a gateway first"
    } else {
        pairedDevicesSubtitle(pairedDeviceCount)
    }

    val scroll = rememberScrollState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings", maxLines = 2) },
                expandedHeight = opdTopBarExpandedHeight(),
                colors = opdTopBarColors(scrolled = scroll.canScrollBackward),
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
                .verticalScroll(scroll)
                .padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.md),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.lg),
        ) {
            Section(if (cloud) "Connection" else "Gateway") {
                if (cloud) {
                    CloudCard(
                        connection = connection,
                        onReconnect = { scope.launch { graph.gateway.refresh() } },
                        onNewKey = onUseKey,
                        onRemoveKey = { confirmUnpair = true },
                    )
                } else {
                    GatewayCard(
                        connection = connection,
                        onReconnect = { scope.launch { graph.gateway.refresh() } },
                        onPair = onPairDifferent,
                        onUnpair = { confirmUnpair = true },
                    )
                }
            }

            // Both belong to a gateway; without one they would only lead to empty screens.
            if (!cloud) Section("Devices") {
                ActionRow(
                    title = "Paired devices",
                    subtitle = devicesSubtitle,
                    onClick = onOpenDevices,
                )
            }

            if (!cloud) Section("Open Design") {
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
                OpdSwitchRow(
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
                OpdSwitchRow(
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

            // Without a pairing the Gateway card already offers this.
            if (connection.pairing != null) {
                OutlinedButton(
                    onClick = onPairDifferent,
                    modifier = Modifier.fillMaxWidth().heightIn(min = OpdSpacing.touchTarget),
                ) { Text(if (cloud) "Pair a gateway instead" else "Pair a different gateway") }
            }
            if (!cloud) {
                TextButton(
                    onClick = onUseKey,
                    modifier = Modifier.fillMaxWidth().heightIn(min = OpdSpacing.touchTarget),
                ) { Text(if (connection.pairing == null) "Use an Open Design key" else "Use an Open Design key instead") }
            }
        }
    }

    if (confirmUnpair) {
        AlertDialog(
            onDismissRequest = { confirmUnpair = false },
            title = { Text(if (cloud) "Remove the key?" else "Unpair this gateway?") },
            text = {
                Text(
                    if (cloud) {
                        "The key is removed from this phone. It still works elsewhere until you delete it in " +
                            "the Cloud Console. Files you made stay on this phone and come back when you add " +
                            "a key again."
                    } else {
                        "The device token is removed from this phone. You can pair again with a new code."
                    },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmUnpair = false
                        scope.launch {
                            viewModel.forget().fold(
                                onSuccess = { onPairAgain() },
                                onFailure = { e ->
                                    onMessage(e.message?.takeIf { it.isNotBlank() } ?: if (cloud) "The key could not be removed." else "The gateway could not be unpaired.")
                                },
                            )
                        }
                    },
                ) { Text(if (cloud) "Remove key" else "Unpair", color = MaterialTheme.colorScheme.error) }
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

private fun connectionStateTone(state: ConnectionState): StatusTone = when (state) {
    ConnectionState.ONLINE -> StatusTone.Success
    ConnectionState.CONNECTING -> StatusTone.Active
    ConnectionState.UNAUTHORIZED -> StatusTone.Failure
    ConnectionState.OFFLINE, ConnectionState.UNPAIRED, ConnectionState.UNKNOWN -> StatusTone.Neutral
}

/** The gateway label from the live status, falling back to what pairing stored. */
private fun gatewayLabel(live: String?, stored: String?, paired: Boolean): String =
    live?.trim()?.takeIf { it.isNotEmpty() }
        ?: stored?.trim()?.takeIf { it.isNotEmpty() }
        ?: if (paired) "Gateway" else "No gateway"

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
        "All available"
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
        OpdCard {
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
 * The gateway: who it is and whether it answers first, then what it offers, then what can be done.
 * Only a link that needs attention gets a filled button; while everything works both actions stay quiet.
 */
@Composable
private fun GatewayCard(
    connection: ConnectionSnapshot,
    onReconnect: () -> Unit,
    onPair: () -> Unit,
    onUnpair: () -> Unit,
) {
    val pairing = connection.pairing
    val endpoint = pairing?.endpoint
    val live = connection.status?.gateway?.let { "${it.name} ${it.version}" }
    val stored = pairing?.let { listOfNotNull(it.gatewayName, it.gatewayVersion).joinToString(" ") }
    Column(
        modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = gatewayLabel(live, stored, paired = pairing != null),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(end = OpdSpacing.sm),
            )
            StatusPill(
                text = connectionStateLabel(connection.state),
                tone = connectionStateTone(connection.state),
            )
        }
        if (endpoint != null) {
            Text(
                text = endpoint.displayName,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    connection.error?.takeIf { it.isNotBlank() }?.let { message ->
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
    if (endpoint != null) {
        Column(modifier = Modifier.fillMaxWidth()) {
            connection.status?.let { status ->
                InfoRow("Paid allowance", formatDailyAllowance(status.budget))
                InfoRow("AMR", if (status.amr.configured) "Configured" else "Not configured")
                InfoRow("Open Design", openDesignLabel(status.openDesign))
                InfoRow("Media tools", mediaToolsLabel(status.pipeline))
            }
            InfoRow(
                "Certificate",
                when {
                    endpoint.hasPin -> "Pinned"
                    endpoint.isEmulatorHost -> "Not pinned (emulator host)"
                    endpoint.isLoopback -> "Not pinned (loopback only)"
                    else -> "Not pinned"
                },
            )
        }
    }
    // The buttons wrap onto their own lines when a large font leaves no room side by side.
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm, Alignment.End),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        val buttonHeight = Modifier.heightIn(min = OpdSpacing.touchTarget)
        if (pairing != null) {
            TextButton(
                onClick = onUnpair,
                modifier = buttonHeight,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text("Unpair") }
        }
        when {
            pairing == null -> if (connection.loaded) {
                Button(onClick = onPair, modifier = buttonHeight) { Text("Pair a gateway") }
            }
            connection.state == ConnectionState.UNAUTHORIZED ->
                Button(onClick = onPair, modifier = buttonHeight) { Text("Pair again") }
            connection.state == ConnectionState.OFFLINE ->
                Button(onClick = onReconnect, modifier = buttonHeight) { Text("Reconnect") }
            else -> TextButton(
                onClick = onReconnect,
                modifier = buttonHeight,
                enabled = connection.state != ConnectionState.CONNECTING,
            ) { Text("Reconnect") }
        }
    }
}

/** Open Design Cloud with the person's own key: whether it answers, where the key is, and how to end it. */
@Composable
private fun CloudCard(
    connection: ConnectionSnapshot,
    onReconnect: () -> Unit,
    onNewKey: () -> Unit,
    onRemoveKey: () -> Unit,
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = OPEN_DESIGN_CLOUD_NAME,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(end = OpdSpacing.sm),
        )
        StatusPill(text = cloudStateLabel(connection.state), tone = connectionStateTone(connection.state))
    }
    Text(
        text = "This phone works without a gateway. Your key is stored encrypted here and is only sent to Open Design.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    connection.error?.takeIf { it.isNotBlank() }?.let { message ->
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm, Alignment.End),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        val buttonHeight = Modifier.heightIn(min = OpdSpacing.touchTarget)
        TextButton(
            onClick = onRemoveKey,
            modifier = buttonHeight,
            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
        ) { Text("Remove key") }
        if (connection.state == ConnectionState.UNAUTHORIZED) {
            Button(onClick = onNewKey, modifier = buttonHeight) { Text("Enter a new key") }
        } else {
            TextButton(
                onClick = onReconnect,
                modifier = buttonHeight,
                enabled = connection.state != ConnectionState.CONNECTING,
            ) { Text("Check again") }
        }
    }
}

/** The state of the key, in words that do not speak of pairing. */
internal fun cloudStateLabel(state: ConnectionState): String = when (state) {
    ConnectionState.ONLINE -> "Connected"
    ConnectionState.UNAUTHORIZED -> "Key not accepted"
    ConnectionState.UNPAIRED -> "No key"
    else -> connectionStateLabel(state)
}

/**
 * A labelled value on one compact line; it is read, not tapped, so it needs no touch-target height.
 * The label keeps its natural width (one or two short words) and the value wraps in the rest.
 * TalkBack reads the pair as one item.
 */
@Composable
private fun InfoRow(label: String, value: String) {
    val row = Modifier
        .fillMaxWidth()
        .padding(vertical = OpdSpacing.xs)
        .semantics(mergeDescendants = true) {}
    val valueStyle = MaterialTheme.typography.bodyMedium.copy(lineBreak = LineBreak.Paragraph)
    // At 2.0 font scale a side-by-side label/value row breaks addresses and words mid-token.
    if (LocalDensity.current.fontScale > 1.3f) {
        Column(modifier = row) {
            InfoLabel(label)
            Text(text = value, style = valueStyle)
        }
    } else {
        Row(modifier = row, horizontalArrangement = Arrangement.spacedBy(OpdSpacing.md)) {
            InfoLabel(label, Modifier.widthIn(max = 160.dp))
            Text(text = value, style = valueStyle, textAlign = TextAlign.End, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun InfoLabel(label: String, modifier: Modifier = Modifier) {
    Text(
        text = label,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier,
    )
}

/** A whole-row action with a chevron, so the touch target is the full width and at least 48 dp. */
@Composable
private fun ActionRow(title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = OpdSpacing.touchTarget)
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
