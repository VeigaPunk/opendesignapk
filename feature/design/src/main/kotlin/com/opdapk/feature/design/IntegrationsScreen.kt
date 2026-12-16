@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.opdapk.feature.design

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.navigation.NavHostController
import com.opdapk.core.designsystem.theme.OpdSpacing
import kotlinx.coroutines.CancellationException

/**
 * Read-only view of the design service's Connectors and MCP servers. Connecting, disconnecting
 * and configuring them happens on the design host, so nothing here writes.
 */
@Composable
internal fun IntegrationsScreen(nav: NavHostController) {
    val api = rememberGatewayApi()
    var refreshToken by remember { mutableIntStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }

    val connectorsLoad = rememberOdLoad(refreshToken) { client ->
        val connectors = client.odGet(OdPaths.CONNECTORS).connectors()
        val statuses = try {
            client.odGet(OdPaths.CONNECTORS_STATUS).connectorStatuses()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            emptyMap()
        }
        mergeConnectorStatuses(connectors, statuses)
    }
    val composioLoad = rememberOdLoad(refreshToken) { client ->
        client.odGet(OdPaths.CONNECTORS_COMPOSIO_CONFIG).composioConfig()
    }
    val mcpLoad = rememberOdLoad(refreshToken) { client ->
        client.odGet(OdPaths.MCP_SERVERS).mcpServers()
    }

    DesignScaffold(
        title = "Integrations",
        onBack = { nav.popBackStack() },
        actions = {
            IconButton(
                onClick = { refreshToken++ },
                enabled = api != null,
                modifier = Modifier.size(OpdSpacing.touchTarget),
            ) {
                Icon(Icons.Outlined.Refresh, contentDescription = "Refresh integrations")
            }
        },
    ) { modifier ->
        if (api == null) {
            UnpairedState(modifier)
            return@DesignScaffold
        }
        Column(modifier = modifier.fillMaxSize()) {
            SearchField(
                value = query,
                onValueChange = { query = it },
                label = "Search connectors",
                modifier = Modifier.padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm),
            )
            val bottomBar = rememberBottomBarPadding()
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = OpdSpacing.lg)
                    .padding(bottom = bottomBar),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
            ) {
                Text(
                    text = "Connecting, disconnecting and configuring connectors or MCP servers is " +
                        "managed on the design host. This screen only shows their current state.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                OdLoadBox(
                    load = composioLoad,
                    skeletonRows = 1,
                    isEmpty = { false },
                ) { config ->
                    SectionCard(title = "Composio", subtitle = "Connector service") {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
                        ) {
                            if (config.configured) {
                                ServicePositiveBadge("Configured")
                            } else {
                                ServiceNeutralBadge("Not configured")
                            }
                            config.apiKeyTail?.let { ServiceChip("Key …$it") }
                        }
                        if (config.apiKeyTail == null) {
                            Text(
                                text = "No API key tail was reported.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                OdLoadBox(
                    load = connectorsLoad,
                    skeletonRows = 3,
                    emptyTitle = "No connectors",
                    emptyMessage = "Connectors offered by the design service appear here.",
                    isEmpty = { it.isEmpty() },
                ) { connectors ->
                    val filtered = remember(query, connectors) { filterConnectors(connectors, query) }
                    Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
                        ServiceSectionTitle("Connectors")
                        if (filtered.isEmpty()) {
                            Text(
                                text = "No connector matches that search.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            filtered.forEach { connector ->
                                ConnectorCard(connector)
                            }
                        }
                    }
                }

                OdLoadBox(
                    load = mcpLoad,
                    skeletonRows = 2,
                    emptyTitle = "No MCP servers",
                    emptyMessage = "MCP servers configured on the design service appear here.",
                    isEmpty = { it.isEmpty() },
                ) { servers ->
                    Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
                        ServiceSectionTitle("MCP servers")
                        servers.forEach { server ->
                            McpServerCard(server)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConnectorCard(connector: OdConnector) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(OpdSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        ) {
            Text(
                text = connector.name,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
            ) {
                connector.status?.let { status ->
                    val positive = readableLabel(status).lowercase() in setOf("connected", "ready", "active")
                    if (positive) ServicePositiveBadge(readableLabel(status)) else ServiceNeutralBadge(readableLabel(status))
                }
                connector.category?.let { ServiceChip(readableLabel(it)) }
                connector.provider?.let { ServiceChip(it) }
                ServiceChip(if (connector.toolCount == 1) "1 tool" else "${connector.toolCount} tools")
            }
            connector.description?.let { description ->
                Text(text = description, style = MaterialTheme.typography.bodyMedium)
            }
            connector.accountLabel?.let { KeyValue("Account", it) }
            connector.lastError?.let { message ->
                Text(
                    text = "Last error: $message",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun McpServerCard(server: OdMcpServer) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(OpdSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        ) {
            Text(
                text = server.displayName,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
            ) {
                if (server.enabled) ServicePositiveBadge("Enabled") else ServiceNeutralBadge("Disabled")
                server.transport?.let { ServiceChip(readableLabel(it)) }
                server.authMode?.let { ServiceChip(readableLabel(it)) }
            }
            KeyValue("Id", server.id)
            KeyValue("Transport", server.transport ?: "Not reported")
            KeyValue("Auth", server.authMode ?: "Not reported")
            server.displayUrl?.let { KeyValue("URL", it) }
        }
    }
}
