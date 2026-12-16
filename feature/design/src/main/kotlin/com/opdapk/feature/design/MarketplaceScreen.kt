@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.opdapk.feature.design

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import com.opdapk.core.data.LocalAppGraph
import com.opdapk.core.designsystem.theme.OpdSpacing

/**
 * Plugin marketplaces and the plugins they list. Tapping a marketplace loads its plugin list;
 * plugins with an install source can be installed on the design service after confirmation.
 */
@Composable
internal fun MarketplaceScreen(nav: NavHostController) {
    val api = rememberGatewayApi()
    val graph = LocalAppGraph.current
    val snackbar = remember { SnackbarHostState() }
    var refreshToken by remember { mutableIntStateOf(0) }
    var detailRefreshToken by remember { mutableIntStateOf(0) }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingInstall by remember { mutableStateOf<OdMarketplacePlugin?>(null) }

    val listLoad = rememberOdLoad(refreshToken) { client ->
        client.odGet(OdPaths.MARKETPLACES).marketplaces()
    }
    val detailLoad = rememberOdLoad(selectedId, detailRefreshToken) { client ->
        val id = selectedId?.takeIf { it.isNotBlank() } ?: return@rememberOdLoad emptyList()
        client.odGet(OdPaths.marketplacePlugins(id)).marketplacePlugins()
    }
    val installer: PluginInstallViewModel = viewModel(key = "marketplace-plugin-install") {
        PluginInstallViewModel(api = { graph.gateway.api?.asPluginInstallApi() })
    }
    val installState by installer.state.collectAsStateWithLifecycle()

    LaunchedEffect(installState.installedId) {
        val pluginId = installState.installedId ?: return@LaunchedEffect
        installer.installedShown()
        detailRefreshToken++
        snackbar.showSnackbar("$pluginId was installed.")
    }

    val selected = listLoad.value?.firstOrNull { it.id == selectedId }
    val title = if (selectedId == null) {
        "Marketplace"
    } else {
        selected?.displayName ?: "Marketplace plugins"
    }

    DesignScaffold(
        title = title,
        onBack = {
            if (selectedId != null) selectedId = null else nav.popBackStack()
        },
        snackbar = snackbar,
        actions = {
            IconButton(
                onClick = {
                    if (selectedId == null) refreshToken++ else detailRefreshToken++
                },
                enabled = api != null,
                modifier = Modifier.size(OpdSpacing.touchTarget),
            ) {
                Icon(Icons.Outlined.Refresh, contentDescription = "Refresh marketplace")
            }
        },
    ) { modifier ->
        if (api == null) {
            UnpairedState(modifier)
            return@DesignScaffold
        }
        if (selectedId == null) {
            OdLoadBox(
                load = listLoad,
                modifier = modifier,
                skeletonRows = 3,
                emptyTitle = "No marketplaces",
                emptyMessage = "Plugin marketplaces added to the design service appear here.",
                isEmpty = { it.isEmpty() },
            ) { marketplaces ->
                val bottomBar = rememberBottomBarPadding()
                LazyColumn(
                    modifier = modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = OpdSpacing.lg,
                        end = OpdSpacing.lg,
                        top = OpdSpacing.sm,
                        bottom = OpdSpacing.sm + bottomBar,
                    ),
                    verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                ) {
                    item {
                        Text(
                            text = "Plugin marketplaces the design service can install plugins from.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = OpdSpacing.xs),
                        )
                    }
                    items(marketplaces, key = { it.id }) { marketplace ->
                        MarketplaceRow(
                            marketplace = marketplace,
                            onOpen = { selectedId = marketplace.id },
                        )
                    }
                }
            }
        } else {
            OdLoadBox(
                load = detailLoad,
                modifier = modifier,
                skeletonRows = 3,
                emptyTitle = "No plugins",
                emptyMessage = "This marketplace lists no plugins.",
                isEmpty = { it.isEmpty() },
            ) { plugins ->
                val bottomBar = rememberBottomBarPadding()
                LazyColumn(
                    modifier = modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = OpdSpacing.lg,
                        end = OpdSpacing.lg,
                        top = OpdSpacing.sm,
                        bottom = OpdSpacing.sm + bottomBar,
                    ),
                    verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                ) {
                    item {
                        Text(
                            text = "Plugin sources are shown as the marketplace reports them. Local paths " +
                                "on the design host stay hidden.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (installState.installing || installState.progress != null || installState.error != null) {
                        item { InstallStatusCard(installState) }
                    }
                    items(plugins) { plugin ->
                        MarketplacePluginCard(
                            plugin = plugin,
                            installing = installState.installing,
                            onInstall = { pendingInstall = plugin },
                        )
                    }
                    item {
                        OutlinedButton(
                            onClick = { selectedId = null },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = OpdSpacing.touchTarget),
                        ) {
                            Text("Back to marketplaces")
                        }
                    }
                }
            }
        }
    }

    pendingInstall?.let { plugin ->
        val source = marketplacePluginSource(plugin)
        if (source != null) {
            ConfirmDialog(
                title = "Install ${plugin.displayName}?",
                message = "This installs the plugin on the design service from " +
                    "${sanitizeDisplayUrl(source) ?: "the reported source"}. It changes the design " +
                    "service for every project.",
                confirmLabel = "Install",
                onConfirm = {
                    pendingInstall = null
                    installer.install(source)
                },
                onDismiss = { pendingInstall = null },
            )
        }
    }
}

@Composable
private fun MarketplaceRow(marketplace: OdMarketplace, onOpen: () -> Unit) {
    Card(onClick = onOpen, modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(OpdSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        ) {
            Text(
                text = marketplace.displayName,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
            ) {
                marketplace.trust?.let { ServicePositiveBadge(readableLabel(it)) }
                ServiceChip(pluginCountLabel(marketplace.pluginCount))
            }
            marketplace.description?.let { description ->
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            marketplace.displayUrl?.let { url -> KeyValue("URL", url) }
            marketplace.version?.let { version -> KeyValue("Version", version) }
        }
    }
}

@Composable
private fun MarketplacePluginCard(
    plugin: OdMarketplacePlugin,
    installing: Boolean,
    onInstall: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(OpdSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        ) {
            Text(
                text = plugin.displayName,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
            ) {
                plugin.version?.let { ServiceChip("Version $it") }
                plugin.mode?.let { ServiceChip(readableLabel(it)) }
            }
            plugin.publisher?.let { publisher -> KeyValue("Publisher", publisher) }
            plugin.description?.let { description ->
                Text(text = description, style = MaterialTheme.typography.bodyMedium)
            }
            val source = marketplacePluginSource(plugin)
            if (source == null) {
                Text(
                    text = "No install source was reported for this plugin.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                KeyValue("Source", sanitizeDisplayUrl(source) ?: "Hidden source")
                val problem = pluginSourceProblem(source)
                if (problem != null) {
                    Text(
                        text = problem,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                } else {
                    OutlinedButton(
                        onClick = onInstall,
                        enabled = !installing,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = OpdSpacing.touchTarget),
                    ) {
                        Text("Install")
                    }
                }
            }
            if (plugin.tags.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
                ) {
                    plugin.tags.forEach { tag -> ServiceChip(tag) }
                }
            }
        }
    }
}

@Composable
private fun InstallStatusCard(state: PluginInstallState) {
    SectionCard(title = "Plugin install") {
        if (state.installing) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        state.progress?.let { message ->
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        state.error?.let { message ->
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}
