package com.opdapk.feature.design

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.opdapk.core.data.LocalAppGraph
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.obj
import com.opdapk.core.model.strings
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * AFG Post, the Open Design plugin behind a project's Post section. It posts through the person's
 * own afg gateway, which Open Design reaches as an external MCP server, so no account key passes
 * through this app.
 */
internal object PostPlugin {
    const val ID = "community-afg-post"
    const val SOURCE =
        "github:VeigaPunk/ds4cc-marketplace/allience-frontier-gateway/open-design/afg-post"

    /** Where the composer starts; the person edits it before anything is sent. */
    const val MESSAGE =
        "Post the newest finished deliverable of this project to the platforms I have connected. " +
            "Show me the exact post and wait for my yes before it goes out."
}

/** The install source this app knows for [pluginId], or null when the person has to name one. */
internal fun knownPluginSource(pluginId: String): String? =
    PostPlugin.SOURCE.takeIf { pluginId == PostPlugin.ID }

/** The message a run with [pluginId] starts from; empty for a plugin this app has no words for. */
internal fun startingMessage(pluginId: String?): String =
    if (pluginId == PostPlugin.ID) PostPlugin.MESSAGE else ""

/** The plugin record as the service answered it; [info] is null when the plugin is not installed. */
internal class PluginLookup(val info: OdPluginInfo?)

/**
 * What a run has to be allowed for this plugin, as the daemon works it out: the prompt, the
 * plugin's pipeline when it has one, and the access its manifest declares. The daemon refuses the
 * run when one is missing, so an incomplete list never gives a plugin more than it asked for.
 */
internal fun OdPluginInfo.accessForRun(): List<String> {
    val od = manifest?.obj("od")
    val stages = od?.obj("pipeline")?.get("stages") as? JsonArray
    return buildSet {
        add("prompt:inject")
        if (!stages.isNullOrEmpty()) add("pipeline:*")
        addAll(od?.strings("capabilities").orEmpty())
    }.sorted()
}

/** One access value in the person's words; an unknown value is shown as it is. */
internal fun accessLabel(value: String): String? = when (value) {
    "prompt:inject", "pipeline:*" -> null // the plugin's own instructions and steps
    "fs:read" -> "Read this project's files"
    "fs:write" -> "Write files in this project"
    "bash" -> "Run commands on the design service's computer"
    "network" -> "Use the internet"
    "mcp" -> "Use the MCP servers connected to Open Design"
    else -> value
}

/**
 * The body of `POST /runs`. A field without a value is left out, because the daemon reads its
 * presence. With a [plugin] the plugin brings its own skill, so no design system or skill is sent.
 */
internal fun runBody(
    projectId: String,
    message: String,
    agentId: String,
    modelId: String? = null,
    conversationId: String? = null,
    designSystemId: String? = null,
    skillId: String? = null,
    plugin: OdPluginInfo? = null,
): JsonObject = buildJsonObject {
    put("projectId", projectId)
    put("message", message.trim())
    put("agentId", agentId)
    modelId?.takeIf { it.isNotBlank() }?.let { put("model", it) }
    conversationId?.let { put("conversationId", it) }
    if (plugin == null) {
        designSystemId?.let { put("designSystemId", it) }
        skillId?.let { put("skillId", it) }
    } else {
        put("pluginId", plugin.id)
        putJsonArray("grantCaps") { plugin.accessForRun().forEach { add(it) } }
    }
}

/**
 * The plugin a run is about to use: what it may do, or the button that installs it. Starting the
 * run is what allows the access listed here. Open Design keeps the plugin for follow-ups in the same
 * conversation, which is how a later "yes, post it" still reaches it.
 */
@Composable
internal fun PluginRunSection(pluginId: String, load: OdLoad<PluginLookup>) {
    val info = load.value?.info
    SectionCard(
        title = info?.title ?: if (pluginId == PostPlugin.ID) "AFG Post" else pluginId,
        subtitle = info?.summary,
    ) {
        when {
            info != null -> {
                Text("Starting this run allows the plugin to:", style = MaterialTheme.typography.labelLarge)
                info.accessForRun().mapNotNull(::accessLabel).forEach { line ->
                    Text(text = "• $line", style = MaterialTheme.typography.bodyMedium)
                }
                if (pluginId == PostPlugin.ID) {
                    Text(
                        text = "Your accounts stay in your afg gateway. Connect it once in Open Design " +
                            "on the computer, under Settings, External MCP. To approve a post, answer " +
                            "the run with a follow-up.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            load.error != null -> {
                Text(
                    text = load.error,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
                OutlinedButton(
                    onClick = load.reload,
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text("Try again")
                }
            }

            load.value != null -> InstallPlugin(pluginId = pluginId, onInstalled = load.reload)

            else -> LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun InstallPlugin(pluginId: String, onInstalled: () -> Unit) {
    val source = knownPluginSource(pluginId)
    if (source == null) {
        Text(
            text = "This plugin is not installed. Install it in Manage plugins first.",
            style = MaterialTheme.typography.bodyMedium,
        )
        return
    }
    val graph = LocalAppGraph.current
    val installer: PluginInstallViewModel = viewModel(key = "plugin-install:$pluginId") {
        PluginInstallViewModel(api = { graph.gateway.api?.asPluginInstallApi() })
    }
    val state by installer.state.collectAsStateWithLifecycle()
    LaunchedEffect(state.installedId) {
        if (state.installedId == null) return@LaunchedEffect
        installer.installedShown()
        onInstalled()
    }
    Text(
        text = "This plugin is not installed yet. Installing it adds it to the design service for every project.",
        style = MaterialTheme.typography.bodyMedium,
    )
    Text(
        text = source,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (state.installing) {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        state.progress?.let { Text(text = it, style = MaterialTheme.typography.bodySmall) }
    }
    state.error?.let { error ->
        Text(
            text = error,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
        )
    }
    Button(
        onClick = { installer.install(source) },
        enabled = !state.installing,
        modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
    ) {
        Text(if (state.installing) "Installing…" else "Install plugin")
    }
}
