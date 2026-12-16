@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.opdapk.feature.design

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.navigation.NavHostController
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.components.OpdSegmentedChoice
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.network.GatewayApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

/**
 * The design-system catalogue. The full list is small enough to keep in memory, and its summary
 * projection drops the swatches, so rows are drawn from the complete records.
 */
@Composable
internal fun DesignSystemsScreen(pick: Boolean, nav: NavHostController) {
    val api = rememberGatewayApi()
    val load = rememberOdCachedLoad("design-systems") { client ->
        client.odCatalog("design-systems", "designSystems").items
            .map { OdDesignSystemInfo(it.raw) }
            .filter { it.id.isNotBlank() }
            .distinctBy { it.id }
    }
    val snackbarHost = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    var showImport by rememberSaveable { mutableStateOf(false) }
    DesignScaffold(
        title = if (pick) "Choose a design system" else "Design systems",
        onBack = { nav.popBackStack() },
        snackbar = snackbarHost,
        actions = {
            if (!pick) {
                IconButton(
                    onClick = { showImport = true },
                    modifier = Modifier.size(OpdSpacing.touchTarget),
                ) {
                    Icon(Icons.Outlined.Add, contentDescription = "Import design system")
                }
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
                label = "Search design systems",
                modifier = Modifier.padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm),
            )
            OdLoadBox(
                load = load,
                modifier = Modifier.fillMaxSize(),
                emptyTitle = "No design systems",
                emptyMessage = "Design systems offered by the gateway appear here.",
                isEmpty = { pick && it.isEmpty() },
            ) { systems ->
                val filtered = remember(query, systems) { filterDesignSystems(systems, query) }
                when {
                    systems.isEmpty() -> EmptyState(
                        title = "No design systems",
                        message = "Design systems offered by the gateway appear here.",
                        actionLabel = if (!pick) "Import design system" else null,
                        onAction = if (!pick) ({ showImport = true }) else null,
                        modifier = Modifier.padding(horizontal = OpdSpacing.lg),
                    )

                    filtered.isEmpty() -> EmptyState(
                        title = "No matches",
                        message = "No design system matches that search.",
                        modifier = Modifier.padding(horizontal = OpdSpacing.lg),
                    )

                    else -> {
                        val bottomBar = rememberBottomBarPadding()
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(
                                start = OpdSpacing.lg,
                                end = OpdSpacing.lg,
                                top = OpdSpacing.sm,
                                bottom = OpdSpacing.sm + bottomBar,
                            ),
                            verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                        ) {
                            items(filtered, key = { it.id }) { system ->
                                DesignSystemRow(
                                    system = system,
                                    onClick = {
                                        if (pick) {
                                            deliverPick(nav, PickerKeys.DESIGN_SYSTEM_ID, system.id)
                                        } else {
                                            nav.navigate(DesignSystemDetailRoute(system.id))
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

    if (showImport && !pick && api != null) {
        DesignSystemImportDialog(
            api = api,
            onDismiss = { showImport = false },
            onImported = {
                showImport = false
                load.reload()
                scope.launch { snackbarHost.showSnackbar("Design system imported") }
            },
        )
    }
}

private fun filterDesignSystems(
    systems: List<OdDesignSystemInfo>,
    query: String,
): List<OdDesignSystemInfo> {
    val term = query.trim()
    if (term.isEmpty()) return systems
    return systems.filter { system ->
        listOfNotNull(system.title, system.category, system.summary)
            .any { it.contains(term, ignoreCase = true) }
    }
}

@Composable
private fun DesignSystemRow(system: OdDesignSystemInfo, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(OpdSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        ) {
            Text(
                text = system.title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            system.category?.takeIf { it.isNotBlank() }?.let { category ->
                Text(
                    text = category,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            system.summary?.takeIf { it.isNotBlank() }?.let { summary ->
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            SwatchRow(system.swatches)
        }
    }
}

@Composable
private fun DesignSystemImportDialog(
    api: GatewayApi,
    onDismiss: () -> Unit,
    onImported: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var sourceName by rememberSaveable { mutableStateOf(DesignSystemImportSource.GitHub.name) }
    val source = DesignSystemImportSource.entries.firstOrNull { it.name == sourceName }
        ?: DesignSystemImportSource.GitHub
    var url by rememberSaveable { mutableStateOf("") }
    var branch by rememberSaveable { mutableStateOf("") }
    var reference by rememberSaveable { mutableStateOf("") }
    var baseDir by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    var submitting by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val form = DesignSystemImportForm(
        source = source,
        url = url,
        branch = branch,
        reference = reference,
        baseDir = baseDir,
        name = name,
    )

    fun submit() {
        if (submitting) return
        val problem = validateDesignSystemImportForm(form)
        if (problem != null) {
            error = problem
            return
        }
        submitting = true
        error = null
        scope.launch {
            try {
                api.odPost(AutomationPaths.DESIGN_SYSTEM_IMPORT, buildDesignSystemImportBody(form))
                submitting = false
                onImported()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                submitting = false
                error = designSystemImportError(e)
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!submitting) onDismiss() },
        title = { Text("Import design system") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .imePadding(),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
            ) {
                Text(
                    text = "Source",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val sources = remember { DesignSystemImportSource.entries }
                OpdSegmentedChoice(
                    options = sources.map { it.label },
                    selectedIndex = sources.indexOf(source).coerceAtLeast(0),
                    onSelect = { index ->
                        sourceName = sources.getOrNull(index)?.name ?: sourceName
                        error = null
                    },
                    enabled = !submitting,
                )
                when (source) {
                    DesignSystemImportSource.GitHub -> {
                        OutlinedTextField(
                            value = url,
                            onValueChange = {
                                url = it
                                error = null
                            },
                            label = { Text("Repository URL") },
                            placeholder = { Text("https://github.com/owner/repo") },
                            singleLine = true,
                            enabled = !submitting,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = OpdSpacing.touchTarget),
                        )
                        OutlinedTextField(
                            value = branch,
                            onValueChange = { branch = it },
                            label = { Text("Branch (optional)") },
                            singleLine = true,
                            enabled = !submitting,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = OpdSpacing.touchTarget),
                        )
                    }

                    DesignSystemImportSource.Shadcn -> OutlinedTextField(
                        value = reference,
                        onValueChange = {
                            reference = it
                            error = null
                        },
                        label = { Text("Registry reference") },
                        placeholder = { Text("registry URL or owner/repo/item") },
                        singleLine = true,
                        enabled = !submitting,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = OpdSpacing.touchTarget),
                    )

                    DesignSystemImportSource.Local -> {
                        OutlinedTextField(
                            value = baseDir,
                            onValueChange = {
                                baseDir = it
                                error = null
                            },
                            label = { Text("Folder path") },
                            placeholder = { Text("/srv/design-system") },
                            singleLine = true,
                            enabled = !submitting,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = OpdSpacing.touchTarget),
                        )
                        Text(
                            text = "The folder on the computer running the design service.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name (optional)") },
                    singleLine = true,
                    enabled = !submitting,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = OpdSpacing.touchTarget),
                )
                if (submitting) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                val message = error
                if (message != null) {
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { submit() },
                enabled = !submitting,
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text(if (submitting) "Importing…" else "Import")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !submitting,
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text("Cancel")
            }
        },
    )
}

/** One design system: what it is, what it looks like, and a way to see it rendered. */
@Composable
internal fun DesignSystemDetailScreen(id: String, pick: Boolean, nav: NavHostController) {
    val api = rememberGatewayApi()
    val load = rememberOdCachedLoad("design-system:$id", id) { client ->
        val raw = client.odGet(OdPaths.designSystem(id))
        OdDesignSystemInfo(raw as? JsonObject ?: JsonObject(emptyMap()))
    }
    DesignScaffold(
        title = if (pick) "Choose a design system" else "Design system",
        onBack = { nav.popBackStack() },
    ) { modifier ->
        if (api == null) {
            UnpairedState(modifier)
            return@DesignScaffold
        }
        OdLoadBox(load = load, modifier = modifier.fillMaxSize()) { system ->
            val bottomBar = rememberBottomBarPadding()
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm)
                    .padding(bottom = bottomBar),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
            ) {
                Text(
                    text = system.title,
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.semantics { heading() },
                )
                system.summary?.takeIf { it.isNotBlank() }?.let { summary ->
                    Text(text = summary, style = MaterialTheme.typography.bodyLarge)
                }
                SectionCard("Details") {
                    KeyValue("Category", system.category)
                    KeyValue("Status", system.status)
                    KeyValue("Source", system.source)
                    SwatchRow(system.swatches)
                }
                Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
                    if (pick) {
                        Button(
                            onClick = {
                                deliverPick(
                                    nav,
                                    PickerKeys.DESIGN_SYSTEM_ID,
                                    system.id.ifBlank { id },
                                )
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = OpdSpacing.touchTarget),
                        ) {
                            Text("Use this design system")
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            nav.navigate(
                                HtmlPreviewRoute(
                                    title = "Preview · " + system.title,
                                    path = OdPaths.designSystemPreview(id),
                                ),
                            )
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = OpdSpacing.touchTarget),
                    ) {
                        Text("Preview")
                    }
                    OutlinedButton(
                        onClick = {
                            nav.navigate(
                                HtmlPreviewRoute(
                                    title = "Showcase · " + system.title,
                                    path = OdPaths.designSystemShowcase(id),
                                ),
                            )
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = OpdSpacing.touchTarget),
                    ) {
                        Text("Showcase")
                    }
                }
                system.body?.takeIf { it.isNotBlank() }?.let { body ->
                    SectionCard("About this design system") {
                        MarkdownBlock(body)
                    }
                }
            }
        }
    }
}
