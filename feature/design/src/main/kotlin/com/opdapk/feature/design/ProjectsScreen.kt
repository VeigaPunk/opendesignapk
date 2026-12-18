package com.opdapk.feature.design

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import com.opdapk.core.data.LocalAppGraph
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.components.ErrorState
import com.opdapk.core.designsystem.components.SkeletonCardList
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.OdProject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The project list: the entry point of the Design area. A [projectId] carried by the route marks the
 * project that was just opened; every other row opens its own detail screen.
 */
@Composable
internal fun ProjectsScreen(nav: NavHostController, projectId: String?) {
    val api = rememberGatewayApi()
    val graph = LocalAppGraph.current
    val load = rememberOdCachedLoad("projects") { client -> client.odProjects() }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    var showImportZip by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<OdProject?>(null) }
    var duplicating by remember { mutableStateOf<String?>(null) }
    var noticesOpen by rememberSaveable { mutableStateOf(false) }
    val noticesVm: RunNoticesViewModel = viewModel(key = "run-notices") {
        RunNoticesViewModel { graph.gateway.api?.asDesignRunApi() }
    }
    val noticesState by noticesVm.state.collectAsStateWithLifecycle()

    // A modest 20 s poll while the Design home is on screen; refresh is single-flight and the
    // cursor travels as `after=` so nothing is replayed twice.
    LaunchedEffect(api) {
        if (api == null) return@LaunchedEffect
        while (isActive) {
            noticesVm.refresh()
            delay(RUN_NOTICES_POLL_MS)
        }
    }

    val projects = remember(load.value) { load.value?.projects.orEmpty() }
    val filter = query.trim()
    val visible = remember(projects, filter) {
        if (filter.isEmpty()) projects else projects.filter { it.name.contains(filter, ignoreCase = true) }
    }
    val refreshing = load.loading && load.value != null

    LaunchedEffect(load.error, load.value) {
        val message = load.error
        if (message != null && load.value != null) snackbar.showSnackbar(message)
    }

    fun duplicate(project: OdProject) {
        if (duplicating != null) return
        val client = api ?: return
        val copyName = project.name.ifBlank { "Untitled project" } + " copy"
        duplicating = project.id
        scope.launch {
            try {
                client.odPost(
                    OdPaths.projectDuplicate(project.id),
                    JsonObject(mapOf("name" to JsonPrimitive(copyName))),
                )
                load.reload()
                snackbar.showSnackbar("Duplicated as \"$copyName\"")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                snackbar.showSnackbar(describe(e))
            } finally {
                duplicating = null
            }
        }
    }

    fun delete(project: OdProject) {
        val client = api ?: return
        scope.launch {
            try {
                client.odDeleteProject(project.id)
                load.reload()
                snackbar.showSnackbar("Deleted \"${project.name.ifBlank { "Untitled project" }}\"")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                snackbar.showSnackbar(describe(e))
            }
        }
    }

    DesignScaffold(
        title = "Design projects",
        onBack = null,
        snackbar = snackbar,
        actions = {
            IconButton(
                onClick = {
                    load.reload()
                    noticesVm.refresh()
                },
                modifier = Modifier.size(OpdSpacing.touchTarget),
            ) {
                Icon(Icons.Outlined.Refresh, contentDescription = "Reload projects")
            }
            IconButton(
                onClick = { nav.navigate(NewProjectRoute()) },
                modifier = Modifier.size(OpdSpacing.touchTarget),
            ) {
                Icon(Icons.Outlined.Add, contentDescription = "New project")
            }
            ProjectMenu(
                onCreate = { nav.navigate(NewProjectRoute()) },
                onImportZip = { showImportZip = true },
                onImportFolder = { nav.navigate(ImportFolderRoute()) },
                onClip = { nav.navigate(ClipRoute()) },
                onCatalogs = { nav.navigate(CatalogsRoute) },
                onRuns = { nav.navigate(RunsRoute()) },
                onNotices = { noticesOpen = true },
            )
        },
    ) { content ->
        Column(modifier = Modifier.fillMaxSize().then(content)) {
            if (projects.isNotEmpty() || query.isNotEmpty()) {
                SearchField(
                    value = query,
                    onValueChange = { query = it },
                    label = "Search projects",
                    modifier = Modifier.padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm),
                )
            }
            PullToRefreshBox(
                isRefreshing = refreshing,
                onRefresh = { load.reload() },
                modifier = Modifier.fillMaxSize(),
            ) {
                when {
                    api == null -> Box(
                        modifier = Modifier.fillMaxSize().padding(horizontal = OpdSpacing.lg),
                        contentAlignment = Alignment.Center,
                    ) {
                        EmptyState(
                            title = "Not paired",
                            message = "Pair this phone with a design gateway to see its projects.",
                        )
                    }

                    load.value == null && load.error != null -> Box(
                        modifier = Modifier.fillMaxSize().padding(horizontal = OpdSpacing.lg),
                        contentAlignment = Alignment.Center,
                    ) {
                        ErrorState(
                            title = "Projects did not load",
                            message = load.error,
                            onRetry = { load.reload() },
                        )
                    }

                    load.value == null -> SkeletonCardList(
                        count = 4,
                        modifier = Modifier.padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm),
                    )

                    else -> ProjectList(
                        projects = visible,
                        selectedId = projectId,
                        emptyMessage = if (filter.isEmpty()) null else "Nothing matches \"$filter\".",
                        onOpen = { nav.navigate(ProjectDetailRoute(it.id)) { launchSingleTop = true } },
                        onDuplicate = ::duplicate,
                        canDuplicate = duplicating == null,
                        onDelete = { pendingDelete = it },
                        onPreview = { nav.navigate(PreviewRoute(it.id, it.entryFile)) },
                        onCreate = { nav.navigate(NewProjectRoute()) },
                        onClearSearch = { query = "" },
                        notices = noticesState.notices,
                        onOpenNotices = { noticesOpen = true },
                    )
                }
            }
        }
    }

    pendingDelete?.let { project ->
        ConfirmDialog(
            title = "Delete this project?",
            message = "\"${project.name.ifBlank { "Untitled project" }}\" and its files are removed from the design service. This cannot be undone.",
            confirmLabel = "Delete",
            destructive = true,
            onConfirm = {
                pendingDelete = null
                delete(project)
            },
            onDismiss = { pendingDelete = null },
        )
    }

    if (showImportZip) {
        ImportZipDialog(
            api = api,
            onDismiss = {
                showImportZip = false
                load.reload()
            },
            onOpenProject = { project ->
                showImportZip = false
                load.reload()
                nav.navigate(ProjectDetailRoute(project.id)) { launchSingleTop = true }
            },
        )
    }

    if (noticesOpen) {
        RunNoticesDialog(
            state = noticesState,
            onDismiss = { noticesOpen = false },
            onClear = noticesVm::clear,
            onRefresh = noticesVm::refresh,
            onOpenRun = { notice ->
                noticesOpen = false
                nav.navigate(RunDetailRoute(notice.runId, notice.projectId))
            },
        )
    }
}

/** The top-bar overflow: everything that creates a project besides the plain create action. */
@Composable
private fun ProjectMenu(
    onCreate: () -> Unit,
    onImportZip: () -> Unit,
    onImportFolder: () -> Unit,
    onClip: () -> Unit,
    onCatalogs: () -> Unit,
    onRuns: () -> Unit,
    onNotices: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(
            onClick = { open = true },
            modifier = Modifier.size(OpdSpacing.touchTarget),
        ) {
            Icon(Icons.Outlined.MoreVert, contentDescription = "More actions")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text("New project") },
                onClick = {
                    open = false
                    onCreate()
                },
            )
            DropdownMenuItem(
                text = { Text("Import ZIP") },
                onClick = {
                    open = false
                    onImportZip()
                },
            )
            DropdownMenuItem(
                text = { Text("Import folder (advanced)") },
                onClick = {
                    open = false
                    onImportFolder()
                },
            )
            DropdownMenuItem(
                text = { Text("Clip a link") },
                onClick = {
                    open = false
                    onClip()
                },
            )
            DropdownMenuItem(
                text = { Text("Catalogues") },
                onClick = {
                    open = false
                    onCatalogs()
                },
            )
            DropdownMenuItem(
                text = { Text("Runs") },
                onClick = {
                    open = false
                    onRuns()
                },
            )
            DropdownMenuItem(
                text = { Text("Run notices") },
                onClick = {
                    open = false
                    onNotices()
                },
            )
        }
    }
}

@Composable
private fun ProjectList(
    projects: List<OdProject>,
    selectedId: String?,
    emptyMessage: String?,
    onOpen: (OdProject) -> Unit,
    onDuplicate: (OdProject) -> Unit,
    canDuplicate: Boolean,
    onDelete: (OdProject) -> Unit,
    onPreview: (OdProject) -> Unit,
    onCreate: () -> Unit,
    onClearSearch: () -> Unit,
    notices: List<OdRunNotice>,
    onOpenNotices: () -> Unit,
) {
    val bottomBar = rememberBottomBarPadding()
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = OpdSpacing.lg,
            end = OpdSpacing.lg,
            top = OpdSpacing.sm,
            bottom = OpdSpacing.xl + bottomBar,
        ),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
    ) {
        if (notices.isNotEmpty()) {
            item(key = "notices") {
                RunNoticesBanner(notices = notices, onClick = onOpenNotices)
            }
        }
        if (projects.isEmpty()) {
            item {
                Box(
                    modifier = Modifier.fillParentMaxSize().padding(horizontal = OpdSpacing.sm),
                    contentAlignment = Alignment.Center,
                ) {
                    if (emptyMessage == null) {
                        EmptyState(
                            title = "No projects yet",
                            message = "Create a project here, import one from a ZIP or a folder, or clip a link.",
                            actionLabel = "New project",
                            onAction = onCreate,
                        )
                    } else {
                        EmptyState(
                            title = "No matching projects",
                            message = emptyMessage,
                            actionLabel = "Clear search",
                            onAction = onClearSearch,
                        )
                    }
                }
            }
        } else {
            items(projects, key = { it.id }) { project ->
                ProjectRow(
                    project = project,
                    selected = project.id == selectedId,
                    onOpen = { onOpen(project) },
                    onDuplicate = { onDuplicate(project) },
                    canDuplicate = canDuplicate,
                    onDelete = { onDelete(project) },
                    onPreview = { onPreview(project) },
                )
            }
        }
    }
}

/** One project: name, status, its catalogs, and the actions that do not need the detail screen. */
@Composable
private fun ProjectRow(
    project: OdProject,
    selected: Boolean,
    onOpen: () -> Unit,
    onDuplicate: () -> Unit,
    canDuplicate: Boolean,
    onDelete: () -> Unit,
    onPreview: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    // At font scale 2.0 the status chip and the menu leave too little room for the name, which then
    // breaks mid-word ("Gatewa"/"y med…"). Give the name the row and put the status under it.
    val stackedHeader = LocalDensity.current.fontScale > 1.3f
    Card(
        onClick = onOpen,
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
            contentColor = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
        ),
    ) {
        Column(
            modifier = Modifier.padding(OpdSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
                ) {
                    Text(
                        text = project.name.ifBlank { "Untitled project" },
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (stackedHeader) {
                        project.status?.let { StatusChip(it) }
                    }
                    if (selected) {
                        Text(
                            text = "Opened",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                }
                if (!stackedHeader) {
                    project.status?.let { StatusChip(it) }
                }
                Box {
                    IconButton(
                        onClick = { menuOpen = true },
                        modifier = Modifier.size(OpdSpacing.touchTarget),
                    ) {
                        Icon(
                            Icons.Outlined.MoreVert,
                            contentDescription = "Actions for ${project.name.ifBlank { "this project" }}",
                        )
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text("Duplicate") },
                            onClick = {
                                menuOpen = false
                                onDuplicate()
                            },
                            enabled = canDuplicate,
                        )
                        DropdownMenuItem(
                            text = { Text("Open preview") },
                            onClick = {
                                menuOpen = false
                                onPreview()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Delete") },
                            onClick = {
                                menuOpen = false
                                onDelete()
                            },
                        )
                    }
                }
            }
            KeyValue("Design system", project.designSystemId)
            KeyValue("Skill", project.skillId)
            formatTime(project.updatedAt)?.let { KeyValue("Updated", it) }
        }
    }
}

@Composable
private fun RunNoticesBanner(notices: List<OdRunNotice>, onClick: () -> Unit) {
    val latest = notices.lastOrNull()
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = OpdSpacing.touchTarget),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Column(
            modifier = Modifier.padding(OpdSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        ) {
            Text(
                text = if (notices.size == 1) "1 run notice" else "${notices.size} run notices",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            if (latest != null) {
                val project = latest.projectName ?: latest.projectId ?: "A project"
                val whenText = formatTime(latest.at)
                Text(
                    text = listOfNotNull(project, latest.label, whenText).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun RunNoticesDialog(
    state: RunNoticesState,
    onDismiss: () -> Unit,
    onClear: () -> Unit,
    onRefresh: () -> Unit,
    onOpenRun: (OdRunNotice) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Run notices") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
            ) {
                state.error?.let { error ->
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (state.notices.isEmpty()) {
                    Text(
                        text = if (state.loading) "Checking for notices…" else "No run notices right now.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    state.notices.reversed().forEach { notice ->
                        Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
                            Text(
                                text = notice.projectName ?: notice.projectId ?: "A project",
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val meta = listOfNotNull(notice.label, formatTime(notice.at)).joinToString(" · ")
                            Text(
                                text = meta,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            TextButton(
                                onClick = { onOpenRun(notice) },
                                enabled = notice.runId.isNotBlank(),
                                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                            ) {
                                Text("Open run")
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onRefresh,
                enabled = !state.loading,
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text("Refresh")
            }
        },
        dismissButton = {
            Row {
                if (state.notices.isNotEmpty()) {
                    TextButton(
                        onClick = onClear,
                        modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                    ) {
                        Text("Clear")
                    }
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text("Close")
                }
            }
        },
    )
}

/** A project status in plain words: `not_started` reads as "Not started". */
internal fun statusLabel(status: String?): String {
    val raw = status?.trim().orEmpty()
    if (raw.isEmpty()) return ""
    return raw.replace('_', ' ').replaceFirstChar { it.uppercase() }
}

@Composable
private fun StatusChip(status: String) {
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        shape = CircleShape,
    ) {
        Text(
            text = statusLabel(status),
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = OpdSpacing.sm, vertical = OpdSpacing.xs),
        )
    }
}
