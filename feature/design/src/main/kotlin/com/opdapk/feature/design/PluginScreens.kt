package com.opdapk.feature.design

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.navigation.NavHostController
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.components.ErrorState
import com.opdapk.core.designsystem.components.SkeletonCardList
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.bool
import com.opdapk.core.model.obj
import com.opdapk.core.model.strings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * Every plugin the design service knows, from the `summary=1` projection alone: the full catalogue
 * is several megabytes and is never requested or held here. Each row opens its detail; the app bar
 * opens plugin management.
 */
@Composable
internal fun PluginsScreen(nav: NavHostController) {
    val api = rememberGatewayApi()
    var query by rememberSaveable { mutableStateOf("") }
    val load = rememberOdLoad { client ->
        client.odGet(OdPaths.PLUGINS, mapOf("summary" to "1")).catalogPage("plugins")
    }

    DesignScaffold(
        title = "Plugins",
        onBack = { nav.popBackStack() },
        actions = {
            IconButton(
                onClick = { nav.navigate(PluginManageRoute) { launchSingleTop = true } },
                modifier = Modifier.size(OpdSpacing.touchTarget),
            ) {
                Icon(Icons.Outlined.Settings, contentDescription = "Manage plugins")
            }
        },
    ) { modifier ->
        Column(
            modifier = modifier
                .fillMaxSize()
                .padding(horizontal = OpdSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        ) {
            SearchField(
                value = query,
                onValueChange = { query = it },
                label = "Search plugins",
            )
            if (api == null) {
                EmptyState(
                    title = "Not connected",
                    message = "Pair this device with the design service to browse plugins.",
                    modifier = Modifier.weight(1f),
                )
                return@Column
            }
            OdLoadBox(
                load = load,
                modifier = Modifier.weight(1f),
                emptyTitle = "No plugins on this design service",
                emptyMessage = "Plugins available to the design service appear here.",
                skeletonRows = 4,
                isEmpty = { it.isEmpty },
            ) { page ->
                val plugins = remember(page) { page.items.map(::OdPluginInfo) }
                val visible = remember(plugins, query) {
                    if (query.isBlank()) plugins else plugins.filter { it.matchesQuery(query) }
                }
                if (visible.isEmpty()) {
                    EmptyState(
                        title = "No plugins match that search",
                        message = "Try fewer words or a different term.",
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    val bottomBar = rememberBottomBarPadding()
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            top = OpdSpacing.sm,
                            bottom = OpdSpacing.sm + bottomBar,
                        ),
                        verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                    ) {
                        itemsIndexed(
                            items = visible,
                            key = { index, plugin -> plugin.id.ifBlank { "plugin-$index" } },
                        ) { _, plugin ->
                            PluginCard(
                                info = plugin,
                                onClick = {
                                    if (plugin.id.isNotBlank()) {
                                        nav.navigate(PluginDetailRoute(plugin.id))
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PluginCard(info: OdPluginInfo, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        enabled = info.id.isNotBlank(),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = OpdSpacing.touchTarget),
    ) {
        Column(
            modifier = Modifier.padding(OpdSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = info.title,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                if (info.installed) {
                    Badge(
                        text = "Installed",
                        container = MaterialTheme.colorScheme.secondaryContainer,
                        content = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }
            info.summary?.takeIf { it.isNotBlank() }?.let { summary ->
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * One plugin's record: what it does, who made it, how the service rates it and which access it has
 * or asks for. Installing belongs to the management screen; applying renders this plugin's brief
 * and project patch without persisting anything.
 */
@Composable
internal fun PluginDetailScreen(id: String, nav: NavHostController) {
    val api = rememberGatewayApi()
    val context = rememberOdContext()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val load = rememberOdCachedLoad("plugin:$id", id) { client ->
        client.odGet(OdPaths.plugin(id)).pluginRecord()
    }
    val info = load.value

    DesignScaffold(
        title = info?.title ?: "Plugin",
        onBack = { nav.popBackStack() },
        snackbar = snackbar,
    ) { modifier ->
        when {
            api == null -> EmptyState(
                title = "Not connected",
                message = "Pair this device with the design service to open this plugin.",
                modifier = modifier.fillMaxSize(),
            )

            info != null -> PluginDetailContent(
                info = info,
                nav = nav,
                onOpenHomepage = { url ->
                    if (!openExternal(context, url)) {
                        scope.launch { snackbar.showSnackbar("No app on this device can open that link.") }
                    }
                },
                modifier = modifier.fillMaxSize(),
            )

            load.loading -> SkeletonCardList(
                count = 4,
                modifier = modifier
                    .fillMaxSize()
                    .padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm),
            )

            load.error != null -> ErrorState(
                title = "That plugin did not load",
                message = load.error,
                onRetry = load.reload,
                modifier = modifier.fillMaxSize(),
            )

            else -> EmptyState(
                title = "That plugin is not available",
                message = "The design service did not send this plugin's record.",
                actionLabel = "Try again",
                onAction = load.reload,
                modifier = modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
private fun PluginDetailContent(
    info: OdPluginInfo,
    nav: NavHostController,
    onOpenHomepage: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val trustValues = remember(info) {
        listOfNotNull(info.trust, info.marketplaceTrust).distinct().filter { it.isNotBlank() }
    }
    val homepage = info.homepage?.trim().orEmpty()
    val api = rememberGatewayApi()
    val scope = rememberCoroutineScope()
    var applyPromptOpen by remember { mutableStateOf(false) }
    var applying by remember { mutableStateOf(false) }
    var applyError by remember { mutableStateOf<String?>(null) }
    var applyResult by remember { mutableStateOf<PluginApplySummary?>(null) }

    val bottomBar = rememberBottomBarPadding()
    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm)
            .padding(bottom = bottomBar),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
    ) {
        SectionCard(title = "About") {
            KeyValue("Version", info.version)
            (info.description ?: info.summary)?.takeIf { it.isNotBlank() }?.let { description ->
                Text(text = description, style = MaterialTheme.typography.bodyMedium)
            }
            KeyValue("Source", info.sourceKind)
            KeyValue("Author", info.author)
            KeyValue("Licence", info.license)
            KeyValue("Tags", info.tags.joinToString(", "))
            if (isHttpUrl(homepage)) {
                OutlinedButton(
                    onClick = { onOpenHomepage(homepage) },
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text("Open homepage")
                }
            }
        }

        if (trustValues.isNotEmpty()) {
            SectionCard(title = "Trust") {
                BadgeFlow(
                    values = trustValues.map(::trustLabel),
                    container = MaterialTheme.colorScheme.primaryContainer,
                    content = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        }

        SectionCard(title = "Access") {
            if (info.capabilitiesGranted.isEmpty() && info.capabilitiesRequired.isEmpty()) {
                Text(
                    text = "This plugin does not list any special access.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                if (info.capabilitiesGranted.isNotEmpty()) {
                    Text("Access granted", style = MaterialTheme.typography.labelLarge)
                    BadgeFlow(
                        values = info.capabilitiesGranted,
                        container = MaterialTheme.colorScheme.secondaryContainer,
                        content = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
                if (info.capabilitiesRequired.isNotEmpty()) {
                    Text("Access the plugin asks for", style = MaterialTheme.typography.labelLarge)
                    BadgeFlow(
                        values = info.capabilitiesRequired,
                        container = MaterialTheme.colorScheme.surfaceVariant,
                        content = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        SectionCard(title = "Installation") {
            Text(
                text = "Install and uninstall are in Manage plugins.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Button(
                onClick = { nav.navigate(PluginManageRoute) { launchSingleTop = true } },
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text("Manage plugins")
            }
        }

        SectionCard(title = "Apply this plugin") {
            Text(
                text = "Applying renders the plugin's brief and project patch on the design service. It computes the apply package and saves nothing: no project is pinned and no run starts.",
                style = MaterialTheme.typography.bodyMedium,
            )
            applyError?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            applyResult?.let { summary -> PluginApplySummaryCard(summary) }
            Button(
                onClick = { applyPromptOpen = true },
                enabled = api != null && !applying && info.id.isNotBlank(),
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text(if (applying) "Applying…" else "Apply plugin")
            }
        }
    }

    if (applyPromptOpen) {
        ConfirmDialog(
            title = "Apply ${info.title}?",
            message = "The design service computes this plugin's apply package: its brief and project patch. Nothing is saved and no run starts.",
            confirmLabel = "Apply",
            onDismiss = { applyPromptOpen = false },
            onConfirm = {
                applyPromptOpen = false
                val client = api
                if (client != null) {
                    scope.launch {
                        applying = true
                        applyError = null
                        applyResult = null
                        try {
                            val answer = client.odPost(
                                OdPaths.pluginApply(info.id),
                                JsonObject(emptyMap()),
                            )
                            applyResult = PluginApplySummary.of(answer)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            applyError = describe(e)
                        } finally {
                            applying = false
                        }
                    }
                }
            },
        )
    }
}

/** The short, person-readable parts of an apply answer; the rest of the package stays unread. */
private class PluginApplySummary(
    val ok: Boolean?,
    val warnings: List<String>,
    val capabilitiesGranted: List<String>,
) {
    companion object {
        fun of(element: JsonElement): PluginApplySummary {
            val body = element as? JsonObject
            return PluginApplySummary(
                ok = body?.bool("ok"),
                warnings = body?.strings("warnings").orEmpty().take(MAX_WARNINGS),
                capabilitiesGranted = body?.strings("capabilitiesGranted").orEmpty().take(MAX_CAPABILITIES),
            )
        }

        private const val MAX_WARNINGS = 3
        private const val MAX_CAPABILITIES = 5
    }
}

@Composable
private fun PluginApplySummaryCard(summary: PluginApplySummary) {
    Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
        val (text, color) = when (summary.ok) {
            true -> "The design service computed the apply package." to MaterialTheme.colorScheme.onSurface
            false -> "The design service could not apply this plugin." to MaterialTheme.colorScheme.error
            null -> "The design service answered without a result." to MaterialTheme.colorScheme.onSurfaceVariant
        }
        Text(text = text, style = MaterialTheme.typography.bodyMedium, color = color)
        if (summary.warnings.isNotEmpty()) {
            Text(text = "Warnings", style = MaterialTheme.typography.labelLarge)
            summary.warnings.forEach { warning ->
                Text(text = "• $warning", style = MaterialTheme.typography.bodySmall)
            }
        }
        if (summary.capabilitiesGranted.isNotEmpty()) {
            Text(text = "Access granted", style = MaterialTheme.typography.labelLarge)
            BadgeFlow(
                values = summary.capabilitiesGranted,
                container = MaterialTheme.colorScheme.secondaryContainer,
                content = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
    }
}

/** A plugin record is the object itself; tolerate the `{plugin: …}` wrapper too. */
private fun JsonElement.pluginRecord(): OdPluginInfo? {
    val objectValue = this as? JsonObject ?: return null
    val inner = objectValue.obj("plugin") ?: objectValue
    return OdPluginInfo(inner)
}

private fun OdPluginInfo.matchesQuery(query: String): Boolean {
    val needle = query.trim()
    if (needle.isEmpty()) return true
    return title.contains(needle, ignoreCase = true) ||
        summary?.contains(needle, ignoreCase = true) == true
}

/** `verified`, `community` and the like as a person reads them. */
private fun trustLabel(value: String): String =
    value.replace('_', ' ').replace('-', ' ').trim().replaceFirstChar { it.uppercaseChar() }

private fun isHttpUrl(url: String?): Boolean {
    if (url.isNullOrBlank()) return false
    val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return false
    val scheme = uri.scheme?.lowercase()
    return (scheme == "http" || scheme == "https") && !uri.host.isNullOrBlank()
}

@Composable
private fun Badge(text: String, container: Color, content: Color) {
    Surface(
        color = container,
        contentColor = content,
        shape = RoundedCornerShape(percent = 50),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = OpdSpacing.sm, vertical = OpdSpacing.xs),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BadgeFlow(values: List<String>, container: Color, content: Color) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
    ) {
        values.forEach { value ->
            Badge(text = value, container = container, content = content)
        }
    }
}
