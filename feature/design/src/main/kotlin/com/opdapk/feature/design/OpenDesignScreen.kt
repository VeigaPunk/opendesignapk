package com.opdapk.feature.design

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import com.opdapk.core.data.LocalAppGraph
import com.opdapk.core.designsystem.theme.OpdSpacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Open Design service settings: service reachability, privacy switches and custom instructions,
 * Vela account state, read-only media providers and Orbit's schedule.
 */
@Composable
internal fun OpenDesignScreen(nav: NavHostController) {
    val api = rememberGatewayApi()
    val graph = LocalAppGraph.current
    val connection by graph.gateway.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var refreshToken by remember { mutableIntStateOf(0) }
    var velaRefreshToken by remember { mutableIntStateOf(0) }

    val statusLoad = rememberOdLoad(refreshToken) { client -> client.odStatus() }
    val configLoad = rememberOdLoad(refreshToken) { client -> client.odGet(OdPaths.APP_CONFIG) }
    val velaLoad = rememberOdLoad(refreshToken, velaRefreshToken) { client ->
        client.odGet(
            OdPaths.VELA_STATUS,
            if (velaRefreshToken > 0) mapOf("refresh" to "1") else emptyMap(),
        )
    }
    val mediaLoad = rememberOdLoad(refreshToken) { client -> client.odGet(OdPaths.MEDIA_CONFIG) }
    val orbitLoad = rememberOdLoad(refreshToken) { client -> client.odGet(OdPaths.ORBIT_STATUS) }

    val loadedConfig: OdAppConfig? = configLoad.value?.let { it.appConfig() }
    var seeded by rememberSaveable { mutableStateOf(false) }
    var metrics by rememberSaveable { mutableStateOf(false) }
    var content by rememberSaveable { mutableStateOf(false) }
    var instructions by rememberSaveable { mutableStateOf("") }
    var savedMetrics by rememberSaveable { mutableStateOf(false) }
    var savedContent by rememberSaveable { mutableStateOf(false) }
    var savedInstructions by rememberSaveable { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var saveError by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(loadedConfig) {
        val loaded = loadedConfig ?: return@LaunchedEffect
        if (seeded) return@LaunchedEffect
        metrics = loaded.metrics
        content = loaded.content
        instructions = loaded.customInstructions
        savedMetrics = loaded.metrics
        savedContent = loaded.content
        savedInstructions = loaded.customInstructions
        seeded = true
    }

    val dirty = seeded &&
        (metrics != savedMetrics || content != savedContent || instructions != savedInstructions)

    val refreshError = listOf(statusLoad, configLoad, velaLoad, mediaLoad, orbitLoad)
        .firstOrNull { it.value != null && it.error != null }
        ?.error
    LaunchedEffect(refreshError) {
        refreshError?.let { snackbar.showSnackbar(it) }
    }

    fun saveConfig() {
        val client = api ?: return
        if (saving || !dirty) return
        val sentMetrics = metrics
        val sentContent = content
        val sentInstructions = instructions
        saving = true
        saveError = null
        scope.launch {
            try {
                val answer = client.odPut(
                    OdPaths.APP_CONFIG,
                    buildAppConfigUpdate(sentMetrics, sentContent, sentInstructions),
                )
                val saved = answer.appConfigOrNull()
                val nextMetrics = saved?.metrics ?: sentMetrics
                val nextContent = saved?.content ?: sentContent
                val nextInstructions = saved?.customInstructions ?: sentInstructions
                metrics = nextMetrics
                content = nextContent
                instructions = nextInstructions
                savedMetrics = nextMetrics
                savedContent = nextContent
                savedInstructions = nextInstructions
                seeded = true
                snackbar.showSnackbar("Privacy and instructions saved.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val message = describe(e)
                saveError = message
                snackbar.showSnackbar(message)
            } finally {
                saving = false
            }
        }
    }

    DesignScaffold(
        title = "Open Design",
        onBack = { nav.popBackStack() },
        snackbar = snackbar,
        actions = {
            IconButton(
                onClick = { refreshToken++ },
                enabled = api != null,
                modifier = Modifier.size(OpdSpacing.touchTarget),
            ) {
                Icon(Icons.Outlined.Refresh, contentDescription = "Refresh design service")
            }
        },
    ) { modifier ->
        if (api == null) {
            UnpairedState(modifier)
            return@DesignScaffold
        }
        val renderer = connection.status?.openDesign?.renderer
            ?.trim()
            ?.takeIf { it.isNotEmpty() && it != "none" }
        val bottomBar = rememberBottomBarPadding()
        Column(
            modifier = modifier
                .fillMaxSize()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm)
                .padding(bottom = bottomBar),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
        ) {
            OdLoadBox(
                load = statusLoad,
                skeletonRows = 2,
                isEmpty = { false },
            ) { status ->
                SectionCard(title = "Service status") {
                    KeyValue("Reachable", if (status.reachable) "Yes" else "No")
                    KeyValue("Version", status.version?.takeIf { it.isNotBlank() } ?: "Not reported")
                    KeyValue("Renderer", renderer ?: "Not reported")
                    KeyValue("Authentication", if (status.auth) "Configured" else "Not configured")
                }
            }

            OdLoadBox(
                load = configLoad,
                skeletonRows = 2,
                isEmpty = { false },
            ) {
                SectionCard(title = "Privacy and instructions") {
                    Text(
                        text = "Stored on the design service. Nothing changes until you save.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    ServiceSwitchRow(
                        title = "Usage metrics",
                        subtitle = "Allow the design service to record anonymous usage metrics.",
                        checked = metrics,
                        onCheckedChange = { metrics = it },
                        enabled = seeded && !saving,
                    )
                    ServiceSwitchRow(
                        title = "Content telemetry",
                        subtitle = "Allow the design service to include design content in telemetry.",
                        checked = content,
                        onCheckedChange = { content = it },
                        enabled = seeded && !saving,
                    )
                    OutlinedTextField(
                        value = instructions,
                        onValueChange = { instructions = it },
                        label = { Text("Custom instructions") },
                        minLines = 4,
                        maxLines = 12,
                        enabled = seeded && !saving,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    saveError?.let { message ->
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Button(
                        onClick = { saveConfig() },
                        enabled = dirty && !saving && seeded,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = OpdSpacing.touchTarget),
                    ) {
                        Text(if (saving) "Saving…" else "Save changes")
                    }
                }
            }

            OdLoadBox(
                load = velaLoad,
                skeletonRows = 2,
                isEmpty = { false },
            ) { answer ->
                val vela = answer.velaStatus()
                SectionCard(title = "Account", subtitle = "Vela") {
                    KeyValue("Signed in", if (vela.loggedIn) "Yes" else "No")
                    KeyValue("Session", vela.sessionState ?: "Not reported")
                    if (vela.loginInFlight) KeyValue("Login", "In progress")
                    KeyValue("Plan", vela.plan ?: "Not reported")
                    KeyValue("Balance", formatBalanceUsd(vela.balanceUsd) ?: "Not reported")
                    vela.loginError?.let { KeyValue("Login error", it) }
                    OutlinedButton(
                        onClick = { velaRefreshToken++ },
                        enabled = !velaLoad.loading,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = OpdSpacing.touchTarget),
                    ) {
                        Text(if (velaLoad.loading) "Refreshing…" else "Refresh account")
                    }
                }
            }

            OdLoadBox(
                load = mediaLoad,
                skeletonRows = 2,
                isEmpty = { false },
            ) { answer ->
                val media = answer.mediaConfig()
                SectionCard(title = "Media providers", subtitle = "Read-only") {
                    if (media.providers.isEmpty()) {
                        Text(
                            text = "The design service did not report any media providers.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        media.providers.forEach { provider ->
                            MediaProviderBlock(provider)
                        }
                    }
                    Text(
                        text = "Media provider keys are managed on the design host. This screen only " +
                            "shows what the design service reports.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            OdLoadBox(
                load = orbitLoad,
                skeletonRows = 2,
                isEmpty = { false },
            ) { answer ->
                val orbit = answer.orbitStatus()
                SectionCard(title = "Orbit", subtitle = "Scheduled design jobs") {
                    KeyValue("Enabled", if (orbit.enabled) "Yes" else "No")
                    KeyValue("Time", orbit.time ?: "Not scheduled")
                    KeyValue("Running", if (orbit.running) "Yes" else "No")
                    KeyValue("Next run", orbit.nextRunAt ?: "Not scheduled")
                    KeyValue("Last run", orbit.lastRunSummary ?: "Never run")
                    orbit.templateSkillId?.let { KeyValue("Template skill", it) }
                }
            }
        }
    }
}

@Composable
private fun MediaProviderBlock(provider: OdMediaProvider) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(
            modifier = Modifier.padding(OpdSpacing.md),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        ) {
            Text(
                text = provider.id.ifBlank { "Provider" },
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (provider.configured) {
                ServicePositiveBadge("Configured")
            } else {
                ServiceNeutralBadge("Not configured")
            }
            KeyValue("Source", provider.source ?: "Not reported")
            KeyValue("Key tail", provider.apiKeyTail?.let { "…$it" } ?: "Not reported")
            KeyValue("Base URL", provider.baseUrl?.let(::sanitizeDisplayUrl) ?: "Not reported")
            KeyValue("Model", provider.model ?: "Not reported")
        }
    }
}
