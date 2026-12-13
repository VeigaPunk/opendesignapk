package com.opdapk.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.opdapk.core.data.LocalAppGraph
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.components.ErrorState
import com.opdapk.core.designsystem.components.SkeletonCardList
import com.opdapk.core.designsystem.components.opdTopBarExpandedHeight
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.Device
import com.opdapk.shell.formatTimestamp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Every device the gateway has paired, with the current phone marked and a revoke action for each.
 * A revoke of this phone is confirmed with the consequence spelled out, and the dead token is
 * dropped before the caller routes back to pairing.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DevicesScreen(
    onBack: () -> Unit,
    onDeviceRevoked: (currentDevice: Boolean) -> Unit = {},
    onMessage: suspend (String) -> Unit = {},
) {
    val graph = LocalAppGraph.current
    val viewModel: SettingsViewModel = viewModel(initializer = { SettingsViewModel(graph.gateway) })
    val state by viewModel.devices.collectAsStateWithLifecycle()
    val connection by graph.gateway.state.collectAsStateWithLifecycle()
    val revoking by viewModel.revoking.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    // The chosen device survives rotation; a process death after the dialog is still harmless.
    var pendingRevokeId by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) { viewModel.load() }

    val pairingDeviceId = connection.pairing?.deviceId
    val loaded = state as? DevicesUiState.Loaded
    val pendingDevice = pendingRevokeId?.let { id -> loaded?.devices?.firstOrNull { it.id == id } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Paired devices", maxLines = 2) },
                expandedHeight = opdTopBarExpandedHeight(),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(
                        onClick = { viewModel.refresh() },
                        enabled = state !is DevicesUiState.Loading,
                    ) {
                        Icon(Icons.Outlined.Refresh, contentDescription = "Refresh devices")
                    }
                },
            )
        },
    ) { padding ->
        when (val current = state) {
            DevicesUiState.Loading -> StateColumn(padding) {
                SkeletonCardList(count = 3)
            }

            is DevicesUiState.Failed -> StateColumn(padding) {
                ErrorState(
                    title = "Couldn't load devices",
                    message = current.message,
                    onRetry = { viewModel.refresh() },
                )
            }

            is DevicesUiState.Loaded -> if (current.devices.isEmpty()) {
                StateColumn(padding) {
                    EmptyState(
                        title = "No paired devices",
                        message = "Devices that pair with this gateway appear here.",
                        icon = Icons.Outlined.Devices,
                        actionLabel = "Refresh",
                        onAction = { viewModel.refresh() },
                    )
                }
            } else {
                LazyColumn(
                    // Window insets are consumed before the list scrolls, not inside its items.
                    modifier = Modifier.fillMaxSize().padding(padding),
                    contentPadding = PaddingValues(
                        start = OpdSpacing.lg,
                        end = OpdSpacing.lg,
                        top = OpdSpacing.md,
                        bottom = OpdSpacing.xxl,
                    ),
                    verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
                ) {
                    item {
                        Text(
                            text = "Only the devices listed here can reach this gateway.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.semantics { heading() },
                        )
                    }
                    items(current.devices, key = { it.id }) { device ->
                        DeviceCard(
                            device = device,
                            isCurrent = isCurrentDevice(device, pairingDeviceId),
                            revokeEnabled = !revoking,
                            onRevoke = { pendingRevokeId = device.id },
                        )
                    }
                }
            }
        }
    }

    pendingDevice?.let { device ->
        val thisDevice = isCurrentDevice(device, pairingDeviceId)
        AlertDialog(
            onDismissRequest = { pendingRevokeId = null },
            title = {
                Text(
                    if (thisDevice) {
                        "Revoke this phone?"
                    } else {
                        "Revoke ${deviceDisplayName(device)}?"
                    },
                )
            },
            text = {
                Text(
                    if (thisDevice) {
                        "This phone will lose access to the gateway and must pair again with a new code."
                    } else {
                        "${deviceDisplayName(device)} will be signed out and must pair again to reach the gateway."
                    },
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !revoking,
                    onClick = {
                        pendingRevokeId = null
                        scope.launch {
                            viewModel.revoke(device.id).fold(
                                onSuccess = {
                                    if (thisDevice) {
                                        try {
                                            graph.gateway.unpair()
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (e: Exception) {
                                            onMessage(
                                                e.message?.takeIf { it.isNotBlank() }
                                                    ?: "This phone's saved pairing could not be removed.",
                                            )
                                        }
                                    }
                                    onDeviceRevoked(thisDevice)
                                },
                                onFailure = { error ->
                                    onMessage(
                                        error.message?.takeIf { it.isNotBlank() }
                                            ?: "That device could not be revoked.",
                                    )
                                },
                            )
                        }
                    },
                ) { Text("Revoke") }
            },
            dismissButton = {
                TextButton(onClick = { pendingRevokeId = null }, enabled = !revoking) { Text("Keep") }
            },
        )
    }
}

@Composable
private fun DeviceCard(
    device: Device,
    isCurrent: Boolean,
    revokeEnabled: Boolean,
    onRevoke: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(OpdSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = deviceDisplayName(device),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                if (isCurrent) {
                    val badgeColor = MaterialTheme.colorScheme.secondaryContainer
                    val badgeText = MaterialTheme.colorScheme.onSecondaryContainer
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = badgeColor,
                    ) {
                        Text(
                            text = "This device",
                            style = MaterialTheme.typography.labelSmall,
                            color = badgeText,
                            modifier = Modifier.padding(horizontal = OpdSpacing.sm, vertical = OpdSpacing.xs),
                        )
                    }
                }
            }
            Text(
                text = "Paired ${formatTimestamp(device.createdAt)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "Last seen ${formatTimestamp(device.lastSeenAt, "not yet")}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(
                    onClick = onRevoke,
                    enabled = revokeEnabled,
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                ) { Text("Revoke") }
            }
        }
    }
}

/** A full-width state body whose insets are applied before the content scrolls. */
@Composable
private fun StateColumn(padding: PaddingValues, content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(padding)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.md),
    ) {
        content()
    }
}
