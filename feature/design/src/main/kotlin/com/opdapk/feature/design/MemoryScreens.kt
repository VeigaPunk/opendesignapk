@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.opdapk.feature.design

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.navigation.NavHostController
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.theme.OpdSpacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonNull

private const val MEMORY_RELOAD_KEY = "memory_reload"

private enum class MemoryView(val label: String) {
    List("List"),
    Tree("Tree"),
}

/** Saved memories the design service keeps: a flat list and its folder tree, both searchable. */
@Composable
internal fun MemoryScreen(nav: NavHostController) {
    val entry = nav.currentBackStackEntry
    val api = rememberGatewayApi()
    var refreshToken by remember { mutableIntStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    var viewName by rememberSaveable { mutableStateOf(MemoryView.List.name) }
    val view = MemoryView.entries.firstOrNull { it.name == viewName } ?: MemoryView.List
    val load = rememberOdCachedLoad("memory", refreshToken) { client ->
        client.odGet(OdPaths.MEMORY).memoryList()
    }

    LaunchedEffect(entry) {
        val handle = entry?.savedStateHandle ?: return@LaunchedEffect
        handle.getStateFlow<String?>(MEMORY_RELOAD_KEY, null).collect { pending ->
            if (pending != null) {
                handle.remove<String>(MEMORY_RELOAD_KEY)
                refreshToken++
            }
        }
    }

    DesignScaffold(
        title = "Memory",
        onBack = { nav.popBackStack() },
        actions = {
            IconButton(
                onClick = { refreshToken++ },
                enabled = api != null,
                modifier = Modifier.size(OpdSpacing.touchTarget),
            ) {
                Icon(Icons.Outlined.Refresh, contentDescription = "Refresh memories")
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
                label = "Search memories",
                modifier = Modifier.padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm),
            )
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = OpdSpacing.lg),
                horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
            ) {
                MemoryView.entries.forEach { item ->
                    FilterChip(
                        selected = view == item,
                        onClick = { viewName = item.name },
                        label = { Text(item.label) },
                        modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                    )
                }
            }
            when (view) {
                MemoryView.List -> MemoryListContent(load = load, query = query, nav = nav)
                MemoryView.Tree -> {
                    val treeLoad = rememberOdCachedLoad("memory-tree", refreshToken) { client ->
                        client.odGet(OdPaths.MEMORY_TREE).memoryTree()
                    }
                    MemoryTreeContent(load = treeLoad, query = query, nav = nav)
                }
            }
        }
    }
}

@Composable
private fun MemoryListContent(
    load: OdLoad<OdMemoryList>,
    query: String,
    nav: NavHostController,
) {
    OdLoadBox(
        load = load,
        modifier = Modifier.fillMaxSize(),
        isEmpty = { false },
    ) { list ->
        val filtered = remember(query, list.entries) { filterMemories(list.entries, query) }
        val bottomBar = rememberBottomBarPadding()
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = OpdSpacing.lg,
                end = OpdSpacing.lg,
                top = OpdSpacing.xs,
                bottom = OpdSpacing.sm + bottomBar,
            ),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        ) {
            item { MemoryStateCard(list) }
            when {
                list.entries.isEmpty() -> item {
                    EmptyState(
                        title = "No memories",
                        message = "Memories the design service keeps appear here.",
                    )
                }

                filtered.isEmpty() -> item {
                    EmptyState(
                        title = "No matches",
                        message = "No memory matches that search.",
                    )
                }

                else -> items(filtered, key = { it.id }) { memory ->
                    MemoryRow(memory = memory, onOpen = {
                        nav.navigate(MemoryDetailRoute(memory.id)) { launchSingleTop = true }
                    })
                }
            }
        }
    }
}

@Composable
private fun MemoryTreeContent(
    load: OdLoad<OdMemoryTree>,
    query: String,
    nav: NavHostController,
) {
    OdLoadBox(
        load = load,
        modifier = Modifier.fillMaxSize(),
        emptyTitle = "No memories",
        emptyMessage = "Memories the design service keeps appear here.",
        isEmpty = { it.nodes.isEmpty() },
    ) { tree ->
        val sections = remember(query, tree.nodes) { tree.sections(query) }
        if (sections.isEmpty()) {
            EmptyState(
                title = "No matches",
                message = "No memory matches that search.",
                modifier = Modifier.padding(horizontal = OpdSpacing.lg),
            )
        } else {
            val bottomBar = rememberBottomBarPadding()
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = OpdSpacing.lg,
                    end = OpdSpacing.lg,
                    top = OpdSpacing.xs,
                    bottom = OpdSpacing.sm + bottomBar,
                ),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
            ) {
                items(sections, key = { it.id }) { section ->
                    MemoryTreeSectionCard(section = section, onOpen = { memoryId ->
                        nav.navigate(MemoryDetailRoute(memoryId)) { launchSingleTop = true }
                    })
                }
            }
        }
    }
}

@Composable
private fun MemoryTreeSectionCard(
    section: OdMemoryTreeSection,
    onOpen: (String) -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(OpdSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        ) {
            Text(
                text = section.title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
            section.description?.let { description ->
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = if (section.entries.size == 1) "1 entry" else "${section.entries.size} entries",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (section.entries.isEmpty()) {
                Text(
                    text = "No memories in this folder.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                section.entries.forEach { entry ->
                    HorizontalDivider()
                    MemoryTreeEntryRow(entry = entry, onOpen = { onOpen(entry.id) })
                }
            }
        }
    }
}

@Composable
private fun MemoryTreeEntryRow(entry: OdMemoryTreeNode, onOpen: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = OpdSpacing.touchTarget)
            .clickable(role = Role.Button, onClick = onOpen)
            .padding(vertical = OpdSpacing.xs),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
    ) {
        Text(
            text = entry.name,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        entry.description?.let { description ->
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val meta = listOfNotNull(
            entry.type.takeIf { it.isNotBlank() }?.let(::readableLabel),
            entry.updatedAt,
        ).joinToString(" · ")
        if (meta.isNotBlank()) {
            Text(
                text = meta,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun MemoryStateCard(list: OdMemoryList) {
    SectionCard(title = "Memory state") {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        ) {
            if (list.enabled) ServicePositiveBadge("Enabled") else ServiceNeutralBadge("Disabled")
            ServiceChip(if (list.entries.size == 1) "1 entry" else "${list.entries.size} entries")
        }
        list.chatExtractionEnabled?.let { KeyValue("Chat extraction", if (it) "Enabled" else "Disabled") }
        list.profileEnabled?.let { KeyValue("Profile", if (it) "Enabled" else "Disabled") }
        list.rewriteEnabled?.let { KeyValue("Rewrite", if (it) "Enabled" else "Disabled") }
        list.verifyEnabled?.let { KeyValue("Verify", if (it) "Enabled" else "Disabled") }
    }
}

@Composable
private fun MemoryRow(memory: OdMemoryEntry, onOpen: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = OpdSpacing.touchTarget)
            .clickable(onClick = onOpen),
    ) {
        Column(
            modifier = Modifier.padding(OpdSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        ) {
            Text(
                text = memory.name,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            memory.description?.let { description ->
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = listOfNotNull(
                    memory.type.takeIf { it.isNotBlank() }?.let(::readableLabel),
                    memory.source?.let(::sanitizeDisplayUrl),
                    memory.updatedAt,
                ).joinToString(" · "),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** One memory in full, with an explicit edit mode that validates before writing. */
@Composable
internal fun MemoryDetailScreen(id: String, nav: NavHostController) {
    val api = rememberGatewayApi()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var reloadToken by remember { mutableIntStateOf(0) }
    val load = rememberOdLoad(id, reloadToken) { client ->
        if (!isValidMemoryId(id)) return@rememberOdLoad JsonNull
        client.odGet(OdPaths.memory(id))
    }
    var editing by rememberSaveable { mutableStateOf(false) }
    var editName by rememberSaveable { mutableStateOf("") }
    var editDescription by rememberSaveable { mutableStateOf("") }
    var editBody by rememberSaveable { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var editError by rememberSaveable { mutableStateOf<String?>(null) }

    fun beginEdit(entry: OdMemoryEntryDetail) {
        val problem = memoryIdProblem(id)
        if (problem != null) {
            scope.launch { snackbar.showSnackbar(problem) }
            return
        }
        editName = entry.name
        editDescription = entry.description.orEmpty()
        editBody = entry.body
        editError = null
        editing = true
    }

    fun saveEdit(entry: OdMemoryEntryDetail) {
        if (saving) return
        val problem = memoryEditProblem(id, editName)
        if (problem != null) {
            editError = problem
            return
        }
        val client = api ?: return
        val trimmedName = editName.trim()
        val trimmedDescription = editDescription.trim()
        val body = editBody
        saving = true
        editError = null
        scope.launch {
            try {
                client.odPut(
                    OdPaths.memory(id),
                    buildMemoryUpdate(entry.type, trimmedName, trimmedDescription, body),
                )
                editing = false
                reloadToken++
                nav.previousBackStackEntry?.savedStateHandle?.set(MEMORY_RELOAD_KEY, "1")
                snackbar.showSnackbar("Memory saved.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val message = describe(e)
                editError = message
                snackbar.showSnackbar(message)
            } finally {
                saving = false
            }
        }
    }

    DesignScaffold(
        title = "Memory",
        onBack = { nav.popBackStack() },
        snackbar = snackbar,
    ) { modifier ->
        if (api == null) {
            UnpairedState(modifier)
            return@DesignScaffold
        }
        OdLoadBox(
            load = load,
            modifier = modifier,
            skeletonRows = 2,
            emptyTitle = "Memory not found",
            emptyMessage = "The design service did not return this memory.",
            isEmpty = { it.memoryEntryDetail() == null },
        ) { answer ->
            val entry = answer.memoryEntryDetail() ?: return@OdLoadBox
            val bottomBar = rememberBottomBarPadding()
            if (editing) {
                Column(
                    modifier = modifier
                        .fillMaxSize()
                        .imePadding()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm)
                        .padding(bottom = bottomBar),
                    verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
                ) {
                    Text(
                        text = "Edit memory",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.semantics { heading() },
                    )
                    if (entry.type.isNotBlank()) {
                        Text(
                            text = "Type is kept as ${readableLabel(entry.type)}.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    OutlinedTextField(
                        value = editName,
                        onValueChange = { editName = it },
                        label = { Text("Name") },
                        singleLine = true,
                        enabled = !saving,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = editDescription,
                        onValueChange = { editDescription = it },
                        label = { Text("Description") },
                        maxLines = 4,
                        enabled = !saving,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = editBody,
                        onValueChange = { editBody = it },
                        label = { Text("Body") },
                        minLines = 6,
                        maxLines = 12,
                        enabled = !saving,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    editError?.let { message ->
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Button(
                        onClick = { saveEdit(entry) },
                        enabled = !saving,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = OpdSpacing.touchTarget),
                    ) {
                        Text(if (saving) "Saving…" else "Save")
                    }
                    OutlinedButton(
                        onClick = {
                            editing = false
                            editError = null
                        },
                        enabled = !saving,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = OpdSpacing.touchTarget),
                    ) {
                        Text("Cancel")
                    }
                }
            } else {
                Column(
                    modifier = modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm)
                        .padding(bottom = bottomBar),
                    verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
                ) {
                    Text(
                        text = entry.name,
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.semantics { heading() },
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
                    ) {
                        if (entry.type.isNotBlank()) ServiceChip(readableLabel(entry.type))
                        entry.source?.let(::sanitizeDisplayUrl)?.let { ServiceChip(it) }
                    }
                    entry.description?.let { description ->
                        Text(text = description, style = MaterialTheme.typography.bodyLarge)
                    }
                    SectionCard(title = "Details") {
                        KeyValue("Type", entry.type.takeIf { it.isNotBlank() }?.let(::readableLabel))
                        KeyValue("Source", entry.source?.let(::sanitizeDisplayUrl))
                        KeyValue("Updated", entry.updatedAt)
                    }
                    SectionCard(title = "Body") {
                        if (entry.body.isBlank()) {
                            Text(
                                text = "This memory has no body text.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            Text(text = entry.body, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    OutlinedButton(
                        onClick = { beginEdit(entry) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = OpdSpacing.touchTarget),
                    ) {
                        Text("Edit")
                    }
                }
            }
        }
    }
}
