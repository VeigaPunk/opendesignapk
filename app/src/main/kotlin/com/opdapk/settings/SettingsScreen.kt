package com.opdapk.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.opdapk.core.data.LocalAppGraph
import com.opdapk.core.data.settings.Settings
import com.opdapk.core.data.settings.ThemeMode
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.ConnectionState
import kotlinx.coroutines.launch

/** Connection, this device, appearance, and the one generation default that costs money. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: () -> Unit, onOpenLicences: () -> Unit, onPairAgain: () -> Unit) {
    val graph = LocalAppGraph.current
    val settings by graph.settings.settings.collectAsStateWithLifecycle(Settings())
    val connection by graph.gateway.state.collectAsStateWithLifecycle()
    var confirmUnpair by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()


    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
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
                PlainRow("Address", connection.pairing?.endpoint?.displayName ?: "Not paired")
                PlainRow("Gateway", connection.status?.gateway?.let { "${it.name} ${it.version}" } ?: "—")
                PlainRow(
                    "State",
                    when (connection.state) {
                        ConnectionState.ONLINE -> "Online"
                        ConnectionState.CONNECTING -> "Connecting"
                        ConnectionState.OFFLINE -> "Offline"
                        ConnectionState.UNAUTHORIZED -> "Access lost"
                        ConnectionState.UNPAIRED -> "Not paired"
                        ConnectionState.UNKNOWN -> "Unknown"
                    },
                )
                connection.error?.takeIf { it.isNotBlank() }?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
                    OutlinedButton(
                        onClick = { scope.launch { graph.gateway.refresh() } },
                        modifier = Modifier.heightIn(min = 48.dp),
                        enabled = connection.pairing != null,
                    ) { Text("Reconnect") }
                    OutlinedButton(
                        onClick = { confirmUnpair = true },
                        modifier = Modifier.heightIn(min = 48.dp),
                        enabled = connection.pairing != null,
                    ) { Text("Unpair") }
                }
            }

            Section("Appearance") {
                Text("Theme", style = MaterialTheme.typography.titleSmall)
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    ThemeMode.entries.forEachIndexed { index, mode ->
                        SegmentedButton(
                            selected = settings.themeMode == mode,
                            onClick = { scope.launch { graph.settings.setThemeMode(mode) } },
                            shape = SegmentedButtonDefaults.itemShape(index, ThemeMode.entries.size),
                        ) { Text(mode.label) }
                    }
                }
                SwitchRow(
                    title = "Match the wallpaper",
                    subtitle = "Use the system's material colours instead of the studio palette.",
                    checked = settings.dynamicColor,
                    onCheckedChange = { enabled -> scope.launch { graph.settings.setDynamicColor(enabled) } },
                    enabled = android.os.Build.VERSION.SDK_INT >= 31,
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
                PlainRow("Version", com.opdapk.BuildConfig.VERSION_NAME)
                TextButton(onClick = onOpenLicences, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("Open-source licences")
                }
            }

            OutlinedButton(
                onClick = onPairAgain,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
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
                            graph.gateway.unpair()
                            onPairAgain()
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

@Composable
private fun PlainRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = OpdSpacing.md)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}
