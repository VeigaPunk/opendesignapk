@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.opdapk.core.designsystem.theme.OpdFontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import com.opdapk.core.data.LocalAppGraph
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.components.ErrorState
import com.opdapk.core.designsystem.components.SkeletonCardList
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.obj
import com.opdapk.core.model.string
import com.opdapk.core.network.GatewayApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.ZoneId

private enum class AutomationsTab(val label: String) {
    Routines("Routines"),
    Templates("Templates"),
    Proposals("Proposals"),
}

/** Automations hub: routines, automation templates and evolution proposals in three tabs. */
@Composable
internal fun RoutinesScreen(nav: NavHostController) {
    val api = rememberGatewayApi()
    val snackbarHost = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var tabName by rememberSaveable { mutableStateOf(AutomationsTab.Routines.name) }
    val tab = AutomationsTab.entries.firstOrNull { it.name == tabName } ?: AutomationsTab.Routines
    val routinesLoad = rememberOdLoad("routines") { client ->
        parseRoutinesResponse(client.odGet(OdPaths.ROUTINES))
    }
    var showCreate by rememberSaveable { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    var createError by remember { mutableStateOf<String?>(null) }

    fun openCreate() {
        createError = null
        showCreate = true
    }

    fun submitCreate(form: RoutineForm) {
        if (creating) return
        val problem = validateRoutineForm(form)
        if (problem != null) {
            createError = problem
            return
        }
        val client = api
        if (client == null) {
            createError = "This phone is not paired with a gateway."
            return
        }
        creating = true
        createError = null
        scope.launch {
            try {
                client.odPost(OdPaths.ROUTINES, buildRoutineCreateBody(form))
                creating = false
                showCreate = false
                createError = null
                routinesLoad.reload()
                snackbarHost.showSnackbar("Routine created")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                creating = false
                createError = describe(e)
            }
        }
    }

    DesignScaffold(
        title = "Automations",
        onBack = { nav.popBackStack() },
        snackbar = snackbarHost,
        actions = {
            if (tab == AutomationsTab.Routines) {
                IconButton(
                    onClick = { openCreate() },
                    modifier = Modifier.size(OpdSpacing.touchTarget),
                ) {
                    Icon(Icons.Outlined.Add, contentDescription = "Add routine")
                }
            }
        },
    ) { modifier ->
        Column(modifier = modifier.fillMaxSize()) {
            AutomationsTabs(selected = tab, onSelect = { tabName = it.name })
            when (tab) {
                AutomationsTab.Routines -> RoutinesTab(
                    modifier = Modifier.fillMaxSize(),
                    api = api,
                    load = routinesLoad,
                    onCreate = { openCreate() },
                    onOpen = { id ->
                        nav.navigate(RoutineDetailRoute(id)) { launchSingleTop = true }
                    },
                )

                AutomationsTab.Templates -> TemplatesTab(
                    modifier = Modifier.fillMaxSize(),
                    api = api,
                    onOpen = { id ->
                        nav.navigate(AutomationTemplateDetailRoute(id)) { launchSingleTop = true }
                    },
                )

                AutomationsTab.Proposals -> ProposalsTab(
                    modifier = Modifier.fillMaxSize(),
                    api = api,
                    snackbar = snackbarHost,
                )
            }
        }
    }

    if (showCreate) {
        RoutineCreateDialog(
            creating = creating,
            error = createError,
            onDismiss = {
                if (!creating) {
                    showCreate = false
                    createError = null
                }
            },
            onSubmit = ::submitCreate,
        )
    }
}

@Composable
private fun AutomationsTabs(selected: AutomationsTab, onSelect: (AutomationsTab) -> Unit) {
    val tabs = remember { AutomationsTab.entries }
    PrimaryScrollableTabRow(
        selectedTabIndex = tabs.indexOf(selected).coerceAtLeast(0),
        edgePadding = OpdSpacing.lg,
        containerColor = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        tabs.forEach { item ->
            Tab(
                selected = item == selected,
                onClick = { onSelect(item) },
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                text = {
                    Text(
                        text = item.label,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = if (item == selected) Modifier.semantics { heading() } else Modifier,
                    )
                },
            )
        }
    }
}

@Composable
private fun RoutinesTab(
    modifier: Modifier,
    api: GatewayApi?,
    load: OdLoad<List<AutomationRoutine>>,
    onCreate: () -> Unit,
    onOpen: (String) -> Unit,
) {
    if (api == null) {
        UnpairedState(modifier)
        return
    }
    OdLoadBox(
        load = load,
        modifier = modifier,
        skeletonRows = 4,
    ) { routines ->
        if (routines.isEmpty()) {
            EmptyState(
                title = "No routines yet",
                message = "Routines scheduled on the design service appear here with their schedule.",
                actionLabel = "Add routine",
                onAction = onCreate,
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState()),
            )
            return@OdLoadBox
        }
        val bottomBar = rememberBottomBarPadding()
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = OpdSpacing.lg,
                end = OpdSpacing.lg,
                top = OpdSpacing.sm,
                bottom = OpdSpacing.lg + bottomBar,
            ),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        ) {
            items(routines, key = { it.id }) { routine ->
                RoutineRow(routine = routine, onOpen = { onOpen(routine.id) })
            }
        }
    }
}

@Composable
private fun RoutineRow(routine: AutomationRoutine, onOpen: () -> Unit) {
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
                text = routine.name,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = listOf(
                    formatRoutineSchedule(routine.schedule),
                    if (routine.enabled) "Enabled" else "Paused",
                ).joinToString(" · "),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "Last run: ${formatRoutineLastRun(routine.lastRun)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun RoutineCreateDialog(
    creating: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onSubmit: (RoutineForm) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf("") }
    var prompt by rememberSaveable { mutableStateOf("") }
    var kindName by rememberSaveable { mutableStateOf(RoutineScheduleKind.Daily.name) }
    var minute by rememberSaveable { mutableStateOf("0") }
    var time by rememberSaveable { mutableStateOf("09:00") }
    var timezone by rememberSaveable { mutableStateOf(ZoneId.systemDefault().id) }
    var weekday by rememberSaveable { mutableIntStateOf(1) }
    val kind = RoutineScheduleKind.entries.firstOrNull { it.name == kindName } ?: RoutineScheduleKind.Daily
    val form = RoutineForm(
        name = name,
        prompt = prompt,
        kind = kind,
        minute = minute,
        time = time,
        timezone = timezone,
        weekday = weekday,
    )

    AlertDialog(
        onDismissRequest = { if (!creating) onDismiss() },
        title = { Text("New routine") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .imePadding(),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name") },
                    singleLine = true,
                    enabled = !creating,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = OpdSpacing.touchTarget),
                )
                OutlinedTextField(
                    value = prompt,
                    onValueChange = { prompt = it },
                    label = { Text("Prompt") },
                    minLines = 4,
                    maxLines = 8,
                    enabled = !creating,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = OpdSpacing.touchTarget),
                )
                Text(
                    text = "Schedule",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
                ) {
                    RoutineScheduleKind.entries.forEach { item ->
                        FilterChip(
                            selected = kind == item,
                            onClick = { kindName = item.name },
                            enabled = !creating,
                            label = { Text(item.label) },
                            modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                        )
                    }
                }
                if (kind == RoutineScheduleKind.Hourly) {
                    OutlinedTextField(
                        value = minute,
                        onValueChange = { minute = it },
                        label = { Text("Minute (0-59)") },
                        singleLine = true,
                        enabled = !creating,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = OpdSpacing.touchTarget),
                    )
                } else {
                    OutlinedTextField(
                        value = time,
                        onValueChange = { time = it },
                        label = { Text("Time (HH:MM)") },
                        placeholder = { Text("09:00") },
                        singleLine = true,
                        enabled = !creating,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = OpdSpacing.touchTarget),
                    )
                    if (kind == RoutineScheduleKind.Weekly) {
                        Text(
                            text = "Weekday",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
                        ) {
                            (0..6).forEach { day ->
                                FilterChip(
                                    selected = weekday == day,
                                    onClick = { weekday = day },
                                    enabled = !creating,
                                    label = { Text(weekdayName(day).take(3)) },
                                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                                )
                            }
                        }
                    }
                    OutlinedTextField(
                        value = timezone,
                        onValueChange = { timezone = it },
                        label = { Text("Time zone") },
                        placeholder = { Text("Europe/London") },
                        singleLine = true,
                        enabled = !creating,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = OpdSpacing.touchTarget),
                    )
                }
                Text(
                    text = "Each run creates a new project.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (error != null) {
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSubmit(form) },
                enabled = !creating,
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text(if (creating) "Creating…" else "Create")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !creating,
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text("Cancel")
            }
        },
    )
}

@Composable
private fun TemplatesTab(
    modifier: Modifier,
    api: GatewayApi?,
    onOpen: (String) -> Unit,
) {
    if (api == null) {
        UnpairedState(modifier)
        return
    }
    val load = rememberOdLoad("automation-templates") { client ->
        parseAutomationTemplates(client.odGet(AutomationPaths.AUTOMATION_TEMPLATES))
    }
    var query by rememberSaveable { mutableStateOf("") }
    Column(modifier = modifier.fillMaxSize()) {
        SearchField(
            value = query,
            onValueChange = { query = it },
            label = "Search templates",
            modifier = Modifier.padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm),
        )
        OdLoadBox(
            load = load,
            modifier = Modifier.fillMaxSize(),
            emptyTitle = "No automation templates",
            emptyMessage = "Templates offered by the design service appear here.",
            isEmpty = { it.isEmpty() },
        ) { templates ->
            val filtered = remember(query, templates) { filterAutomationTemplates(templates, query) }
            if (filtered.isEmpty()) {
                EmptyState(
                    title = "No matches",
                    message = "No template matches that search.",
                    modifier = Modifier.padding(horizontal = OpdSpacing.lg),
                )
            } else {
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
                    items(filtered, key = { it.id }) { template ->
                        AutomationTemplateCard(template, onOpen = { onOpen(template.id) })
                    }
                }
            }
        }
    }
}

@Composable
private fun AutomationTemplateCard(template: AutomationTemplate, onOpen: () -> Unit) {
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
                text = template.title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val description = template.purpose.takeIf { it.isNotBlank() } ?: template.description
            if (description.isNotBlank()) {
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (template.description.isNotBlank() && template.description != template.purpose) {
                Text(
                    text = template.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val meta = buildList {
                if (template.triggerKinds.isNotEmpty()) {
                    add("Triggers: ${template.triggerKinds.joinToString(", ")}")
                }
                add(if (template.stages.size == 1) "1 stage" else "${template.stages.size} stages")
                if (template.reviewPolicy.isNotBlank()) add("Review: ${template.reviewPolicy}")
            }.joinToString(" · ")
            Text(
                text = meta,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            if (template.tags.isNotEmpty()) {
                Text(
                    text = "Tags: ${template.tags.joinToString(", ")}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** One automation template in full: purpose, triggers, sinks, review policy and every stage. */
@Composable
internal fun AutomationTemplateDetailScreen(id: String, nav: NavHostController) {
    val api = rememberGatewayApi()
    val load = rememberOdLoad("automation-template:$id", id) { client ->
        parseAutomationTemplateResponse(client.odGet(AutomationPaths.automationTemplate(id)))
    }

    DesignScaffold(
        title = "Automation template",
        onBack = { nav.popBackStack() },
    ) { modifier ->
        if (api == null) {
            UnpairedState(modifier)
            return@DesignScaffold
        }
        val template = load.value
        when {
            load.loading && template == null -> SkeletonCardList(count = 3, modifier = modifier)

            load.error != null && template == null -> ErrorState(
                title = "That template did not load",
                message = load.error,
                onRetry = { load.reload() },
                modifier = modifier,
            )

            template == null -> EmptyState(
                title = "That template is not here",
                message = "The design service did not return this automation template.",
                modifier = modifier,
            )

            else -> {
                val bottomBar = rememberBottomBarPadding()
                Column(
                    modifier = modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm)
                        .padding(bottom = bottomBar),
                    verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
                ) {
                    SectionCard(title = template.title) {
                        if (template.purpose.isNotBlank()) {
                            Text(
                                text = template.purpose,
                                style = MaterialTheme.typography.bodyLarge,
                            )
                        }
                        if (template.description.isNotBlank() && template.description != template.purpose) {
                            Text(
                                text = template.description,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (template.tags.isNotEmpty()) {
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                                verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
                            ) {
                                template.tags.forEach { tag -> ServiceChip(tag) }
                            }
                        }
                    }
                    SectionCard(title = "Details") {
                        KeyValue("ID", template.id.takeIf { it.isNotBlank() })
                        KeyValue(
                            "Review policy",
                            template.reviewPolicy.takeIf { it.isNotBlank() }?.let(::readableLabel),
                        )
                        KeyValue(
                            "Token compression",
                            template.tokenCompression.takeIf { it.isNotBlank() }?.let(::readableLabel),
                        )
                        KeyValue("Triggers", template.triggerKinds.joinToString(", ").takeIf { it.isNotBlank() })
                        KeyValue("Sources", template.sourceKinds.joinToString(", ").takeIf { it.isNotBlank() })
                        KeyValue("Outputs", template.outputSinks.joinToString(", ").takeIf { it.isNotBlank() })
                    }
                    SectionCard(
                        title = "Stages",
                        subtitle = when (template.stages.size) {
                            0 -> null
                            1 -> "1 stage"
                            else -> "${template.stages.size} stages"
                        },
                    ) {
                        if (template.stages.isEmpty()) {
                            Text(
                                text = "This template lists no stages.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            template.stages.forEachIndexed { index, stage ->
                                if (index > 0) HorizontalDivider()
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = OpdSpacing.xs),
                                    verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
                                ) {
                                    Text(
                                        text = stage.title.takeIf { it.isNotBlank() } ?: stage.id,
                                        style = MaterialTheme.typography.titleSmall,
                                    )
                                    val meta = listOfNotNull(
                                        stage.id.takeIf { it.isNotBlank() }?.let { "ID $it" },
                                        stage.kind.takeIf { it.isNotBlank() }?.let(::readableLabel),
                                    ).joinToString(" · ")
                                    if (meta.isNotBlank()) {
                                        Text(
                                            text = meta,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    stage.description?.let { description ->
                                        Text(
                                            text = description,
                                            style = MaterialTheme.typography.bodySmall,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProposalsTab(modifier: Modifier, api: GatewayApi?, snackbar: SnackbarHostState) {
    if (api == null) {
        UnpairedState(modifier)
        return
    }
    val scope = rememberCoroutineScope()
    var pendingOnly by rememberSaveable { mutableStateOf(true) }
    val load = rememberOdLoad("automation-proposals", pendingOnly) { client ->
        val answer = if (pendingOnly) {
            client.odGet(AutomationPaths.AUTOMATION_PROPOSALS, mapOf("status" to "pending-review"))
        } else {
            client.odGet(AutomationPaths.AUTOMATION_PROPOSALS)
        }
        parseAutomationProposals(answer)
    }
    var openProposalId by rememberSaveable { mutableStateOf<String?>(null) }

    Column(modifier = modifier.fillMaxSize()) {
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm),
            horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        ) {
            FilterChip(
                selected = pendingOnly,
                onClick = { pendingOnly = true },
                label = { Text("Pending") },
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            )
            FilterChip(
                selected = !pendingOnly,
                onClick = { pendingOnly = false },
                label = { Text("All") },
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            )
        }
        OdLoadBox(
            load = load,
            modifier = Modifier.fillMaxSize(),
            emptyTitle = if (pendingOnly) "No proposals to review" else "No proposals yet",
            emptyMessage = if (pendingOnly) {
                "Proposals waiting for review appear here."
            } else {
                "Automation proposals appear here with their status."
            },
            isEmpty = { it.isEmpty() },
        ) { proposals ->
            val bottomBar = rememberBottomBarPadding()
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = OpdSpacing.lg,
                    end = OpdSpacing.lg,
                    top = OpdSpacing.sm,
                    bottom = OpdSpacing.lg + bottomBar,
                ),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
            ) {
                items(proposals, key = { it.id }) { proposal ->
                    ProposalRow(proposal = proposal, onOpen = { openProposalId = proposal.id })
                }
            }
        }
    }

    val proposalId = openProposalId
    if (proposalId != null) {
        ProposalDetailDialog(
            id = proposalId,
            api = api,
            onDismiss = { openProposalId = null },
            onChanged = { message ->
                openProposalId = null
                load.reload()
                scope.launch { snackbar.showSnackbar(message) }
            },
        )
    }
}

@Composable
private fun ProposalRow(proposal: AutomationProposal, onOpen: () -> Unit) {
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
                text = proposal.title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (proposal.summary.isNotBlank()) {
                Text(
                    text = proposal.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val meta = buildList {
                if (proposal.status.isNotBlank()) add(proposal.status)
                val updated = formatProposalTimestamp(proposal.updatedAt, proposal.updatedAtRaw)
                if (updated != null) add("Updated $updated")
                if (proposal.targetKind.isNotBlank()) add(proposal.targetKind)
                if (proposal.action.isNotBlank()) add(proposal.action)
            }.joinToString(" · ")
            if (meta.isNotBlank()) {
                Text(
                    text = meta,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ProposalDetailDialog(
    id: String,
    api: GatewayApi,
    onDismiss: () -> Unit,
    onChanged: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val load = rememberOdLoad("proposal:$id", id) { client ->
        parseProposalResponse(client.odGet(AutomationPaths.proposal(id)))
    }
    var confirmingApply by remember { mutableStateOf(false) }
    var confirmingReject by remember { mutableStateOf(false) }
    var rejectReason by rememberSaveable { mutableStateOf("") }
    var pendingAction by remember { mutableStateOf<String?>(null) }
    var actionError by remember { mutableStateOf<String?>(null) }

    fun apply() {
        if (pendingAction != null) return
        confirmingApply = false
        pendingAction = "apply"
        actionError = null
        scope.launch {
            try {
                api.odPost(AutomationPaths.proposalApply(id), buildProposalApplyBody())
                pendingAction = null
                onChanged("Proposal applied")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                pendingAction = null
                actionError = describe(e)
            }
        }
    }

    fun reject() {
        if (pendingAction != null) return
        confirmingReject = false
        pendingAction = "reject"
        actionError = null
        val body = buildProposalRejectBody(rejectReason)
        scope.launch {
            try {
                api.odPost(AutomationPaths.proposalReject(id), body)
                pendingAction = null
                onChanged("Proposal rejected")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                pendingAction = null
                actionError = describe(e)
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (pendingAction == null) onDismiss() },
        title = {
            Text(
                text = load.value?.title?.takeIf { it.isNotBlank() } ?: "Proposal",
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .imePadding(),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
            ) {
                val proposal = load.value
                val error = load.error
                when {
                    load.loading && proposal == null -> Text(
                        text = "Loading proposal…",
                        style = MaterialTheme.typography.bodyMedium,
                    )

                    error != null && proposal == null -> {
                        Text(
                            text = error,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                        OutlinedButton(
                            onClick = load.reload,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = OpdSpacing.touchTarget),
                        ) {
                            Text("Try again")
                        }
                    }

                    proposal == null -> Text(
                        text = "The design service did not return this proposal.",
                        style = MaterialTheme.typography.bodyMedium,
                    )

                    else -> ProposalDetailContent(
                        proposal = proposal,
                        enabled = pendingAction == null,
                        pendingAction = pendingAction,
                        error = actionError,
                        onApply = { confirmingApply = true },
                        onReject = {
                            rejectReason = ""
                            confirmingReject = true
                        },
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { if (pendingAction == null) onDismiss() },
                enabled = pendingAction == null,
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text("Close")
            }
        },
    )

    if (confirmingApply) {
        ConfirmDialog(
            title = "Apply this proposal?",
            message = "The design service writes this change into the target it names. This cannot be undone from here.",
            confirmLabel = "Apply",
            onConfirm = { apply() },
            onDismiss = { confirmingApply = false },
        )
    }
    if (confirmingReject) {
        AlertDialog(
            onDismissRequest = { if (pendingAction == null) confirmingReject = false },
            title = { Text("Reject this proposal?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
                    Text(
                        text = "The proposal is marked rejected and will not be applied.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    OutlinedTextField(
                        value = rejectReason,
                        onValueChange = { rejectReason = it },
                        label = { Text("Reason (optional)") },
                        minLines = 2,
                        maxLines = 4,
                        enabled = pendingAction == null,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = OpdSpacing.touchTarget),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { reject() },
                    enabled = pendingAction == null,
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text("Reject", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirmingReject = false },
                    enabled = pendingAction == null,
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun ProposalDetailContent(
    proposal: AutomationProposal,
    enabled: Boolean,
    pendingAction: String?,
    error: String?,
    onApply: () -> Unit,
    onReject: () -> Unit,
) {
    Text(
        text = proposal.summary,
        style = MaterialTheme.typography.bodyMedium,
    )
    KeyValue("Status", proposal.status)
    KeyValue("Target", proposal.targetKind)
    KeyValue("Action", proposal.action)
    KeyValue("Review policy", proposal.reviewPolicy)
    KeyValue("Updated", formatProposalTimestamp(proposal.updatedAt, proposal.updatedAtRaw))
    KeyValue("Target ref", proposal.targetRef)
    proposal.patch.format?.let { KeyValue("Patch format", it) }
    proposal.patch.diffSummary?.let { KeyValue("Diff summary", it) }
    proposal.patch.before?.takeIf { it.isNotBlank() }?.let { ProposalPatchText("Before", it) }
    proposal.patch.after?.takeIf { it.isNotBlank() }?.let { ProposalPatchText("After", it) }
    if (error != null) {
        Text(
            text = error,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
        )
    }
    Button(
        onClick = onApply,
        enabled = enabled,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = OpdSpacing.touchTarget),
    ) {
        Text(if (pendingAction == "apply") "Applying…" else "Apply")
    }
    OutlinedButton(
        onClick = onReject,
        enabled = enabled,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = OpdSpacing.touchTarget),
    ) {
        Text(if (pendingAction == "reject") "Rejecting…" else "Reject")
    }
}

@Composable
private fun ProposalPatchText(label: String, text: String) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
            shape = RoundedCornerShape(8.dp),
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = OpdFontFamily),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 220.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(OpdSpacing.sm),
            )
        }
    }
}

/** One routine, with its schedule, state, actions and run history. */
@Composable
internal fun RoutineDetailScreen(id: String, nav: NavHostController) {
    val api = rememberGatewayApi()
    val load = rememberOdLoad("routine:$id", id) { client -> fetchRoutineDetail(client, id) }
    val runsLoad = rememberOdLoad("routine-runs:$id", id) { client ->
        parseRoutineRuns(client.odGet(AutomationPaths.routineRuns(id), mapOf("limit" to "20")))
    }
    val snackbarHost = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val graph = LocalAppGraph.current
    val starter: RunStartViewModel = viewModel(key = "routine-run:$id") {
        RunStartViewModel(api = { graph.gateway.api?.asDesignRunApi() })
    }
    val startState by starter.state.collectAsStateWithLifecycle()
    val starting = startState.starting
    val actionError = startState.error
    var confirmingRun by remember { mutableStateOf(false) }
    var confirmingDelete by remember { mutableStateOf(false) }
    var pendingAction by remember { mutableStateOf<String?>(null) }
    var localRoutine by remember(id) { mutableStateOf<AutomationRoutine?>(null) }
    var started by rememberSaveable { mutableStateOf(false) }
    var startedRunId by rememberSaveable { mutableStateOf<String?>(null) }
    var startedProjectId by rememberSaveable { mutableStateOf<String?>(null) }
    var startedConversationId by rememberSaveable { mutableStateOf<String?>(null) }
    var startedAgentRunId by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(runsLoad.error) {
        runsLoad.error?.let { snackbarHost.showSnackbar(it) }
    }

    LaunchedEffect(startState.started) {
        val answer = startState.started ?: return@LaunchedEffect
        val run = answer.obj("run")
        startedRunId = run?.string("id")
            ?: run?.string("runId")
            ?: answer.string("run")?.takeIf { it.isNotBlank() }
            ?: answer.string("runId")
        val routineValue = localRoutine ?: load.value
        startedProjectId = answer.string("projectId") ?: routineValue?.target?.projectId
        startedConversationId = answer.string("conversationId")
        startedAgentRunId = answer.string("agentRunId")
        started = true
        starter.opened()
        runsLoad.reload()
    }

    fun toggleEnabled(current: AutomationRoutine) {
        if (pendingAction != null) return
        val client = api ?: return
        val target = !current.enabled
        pendingAction = "toggle"
        scope.launch {
            try {
                val answer = client.odPatch(
                    AutomationPaths.routine(id),
                    buildRoutineEnabledPatch(target),
                )
                localRoutine = parseRoutineResponse(answer) ?: current.copy(enabled = target)
                pendingAction = null
                snackbarHost.showSnackbar(if (target) "Routine resumed" else "Routine paused")
                load.reload()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                pendingAction = null
                snackbarHost.showSnackbar(describe(e))
            }
        }
    }

    fun deleteRoutine() {
        if (pendingAction != null) return
        confirmingDelete = false
        val client = api ?: return
        pendingAction = "delete"
        scope.launch {
            try {
                client.odDelete(AutomationPaths.routine(id))
                pendingAction = null
                nav.popBackStack()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                pendingAction = null
                snackbarHost.showSnackbar(describe(e))
            }
        }
    }

    DesignScaffold(
        title = "Routine",
        onBack = { nav.popBackStack() },
        snackbar = snackbarHost,
    ) { modifier ->
        if (api == null) {
            UnpairedState(modifier)
            return@DesignScaffold
        }
        val loaded = load.value
        val found = localRoutine ?: loaded
        when {
            load.loading && loaded == null -> SkeletonCardList(count = 3, modifier = modifier)

            load.error != null && loaded == null -> ErrorState(
                title = "That routine did not load",
                message = load.error,
                onRetry = { load.reload() },
                modifier = modifier,
            )

            found == null -> EmptyState(
                title = "That routine is not here",
                message = "The design service did not list this routine.",
                modifier = modifier,
            )

            else -> {
                val bottomBar = rememberBottomBarPadding()
                Column(
                    modifier = modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm)
                        .padding(bottom = bottomBar),
                    verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
                ) {
                    SectionCard(title = found.name) {
                        if (found.prompt.isNotBlank()) {
                            Text(
                                text = found.prompt,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 8,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        KeyValue("Schedule", formatRoutineSchedule(found.schedule))
                        KeyValue("Target", formatRoutineTarget(found.target))
                        KeyValue("State", if (found.enabled) "Enabled" else "Paused")
                        KeyValue("Next run", formatRoutineNextRun(found.nextRunAt))
                        KeyValue("Last run", formatRoutineLastRun(found.lastRun))
                    }
                    if (started) {
                        SectionCard(title = "Run started") {
                            Text(
                                text = "The design service accepted the run and is working on it now.",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            KeyValue("Run", startedRunId)
                            KeyValue("Project", startedProjectId)
                            KeyValue("Conversation", startedConversationId)
                            KeyValue("Agent run", startedAgentRunId)
                            val agentRunId = startedAgentRunId
                            if (agentRunId != null) {
                                Button(
                                    onClick = {
                                        nav.navigate(
                                            RunDetailRoute(
                                                runId = agentRunId,
                                                projectId = startedProjectId,
                                            ),
                                        ) { launchSingleTop = true }
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = OpdSpacing.touchTarget),
                                ) {
                                    Text("Open run")
                                }
                            }
                        }
                    }
                    actionError?.let { message ->
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Button(
                        onClick = { confirmingRun = true },
                        enabled = !starting,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = OpdSpacing.touchTarget),
                    ) {
                        Text(if (starting) "Starting…" else "Run now")
                    }
                    OutlinedButton(
                        onClick = { toggleEnabled(found) },
                        enabled = pendingAction == null,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = OpdSpacing.touchTarget),
                    ) {
                        Text(
                            when {
                                pendingAction == "toggle" && found.enabled -> "Pausing…"
                                pendingAction == "toggle" -> "Resuming…"
                                found.enabled -> "Pause routine"
                                else -> "Resume routine"
                            },
                        )
                    }
                    OutlinedButton(
                        onClick = { confirmingDelete = true },
                        enabled = pendingAction == null,
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = OpdSpacing.touchTarget),
                    ) {
                        Text(if (pendingAction == "delete") "Deleting…" else "Delete routine")
                    }
                    SectionCard(
                        title = "Run history",
                        trailing = {
                            IconButton(
                                onClick = { runsLoad.reload() },
                                enabled = !runsLoad.loading,
                                modifier = Modifier.size(OpdSpacing.touchTarget),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Refresh,
                                    contentDescription = "Refresh run history",
                                )
                            }
                        },
                    ) {
                        RoutineRunsSection(
                            runsLoad = runsLoad,
                            onOpenRun = { agentRunId, projectId ->
                                nav.navigate(
                                    RunDetailRoute(runId = agentRunId, projectId = projectId),
                                ) { launchSingleTop = true }
                            },
                        )
                    }
                }
            }
        }
    }

    if (confirmingRun) {
        ConfirmDialog(
            title = "Run this routine now?",
            message = "Starting a run sends work to the design service, which may take a while " +
                "and uses your configured agent.",
            confirmLabel = "Run now",
            onConfirm = {
                confirmingRun = false
                starter.runRoutine(id)
            },
            onDismiss = { confirmingRun = false },
        )
    }
    if (confirmingDelete) {
        ConfirmDialog(
            title = "Delete this routine?",
            message = "The routine stops running and is removed from the design service. Past runs stay in its history.",
            confirmLabel = "Delete",
            destructive = true,
            onConfirm = { deleteRoutine() },
            onDismiss = { if (pendingAction == null) confirmingDelete = false },
        )
    }
}

@Composable
private fun RoutineRunsSection(
    runsLoad: OdLoad<List<RoutineRun>>,
    onOpenRun: (String, String?) -> Unit,
) {
    val runs = runsLoad.value
    val error = runsLoad.error
    when {
        runsLoad.loading && runs == null -> Text(
            text = "Loading runs…",
            style = MaterialTheme.typography.bodyMedium,
        )

        error != null && runs == null -> {
            Text(
                text = error,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
            OutlinedButton(
                onClick = runsLoad.reload,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text("Try again")
            }
        }

        runs.isNullOrEmpty() -> Text(
            text = "No runs yet.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        else -> {
            if (error != null) {
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            runs.forEachIndexed { index, run ->
                if (index > 0) HorizontalDivider()
                RoutineRunRow(run = run, onOpenRun = onOpenRun)
            }
        }
    }
}

@Composable
private fun RoutineRunRow(run: RoutineRun, onOpenRun: (String, String?) -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
    ) {
        val heading = buildList {
            add(run.status.takeIf { it.isNotBlank() } ?: "Unknown status")
            run.trigger.takeIf { it.isNotBlank() }?.let { add("Trigger: $it") }
        }.joinToString(" · ")
        Text(
            text = heading,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        val started = formatTime(run.startedAt)
        val completed = formatTime(run.completedAt)
        val times = buildList {
            if (started != null) add("Started $started")
            if (completed != null) add("Completed $completed")
        }.joinToString(" · ")
        if (times.isNotBlank()) {
            Text(
                text = times,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        run.summary?.takeIf { it.isNotBlank() }?.let { summary ->
            Text(
                text = summary,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val failure = run.error?.takeIf { it.isNotBlank() }
            ?: run.errorCode?.takeIf { it.isNotBlank() }
        if (failure != null) {
            Text(
                text = failure,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val agentRunId = run.agentRunId
        if (!agentRunId.isNullOrBlank()) {
            OutlinedButton(
                onClick = { onOpenRun(agentRunId, run.projectId) },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text("Open run")
            }
        }
    }
}

private suspend fun fetchRoutineDetail(client: GatewayApi, id: String): AutomationRoutine? {
    var detailFailure: Throwable? = null
    try {
        parseRoutineResponse(client.odGet(AutomationPaths.routine(id)))?.let { return it }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        detailFailure = e
    }
    val list = try {
        parseRoutinesResponse(client.odGet(OdPaths.ROUTINES))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        throw detailFailure ?: e
    }
    return list.firstOrNull { it.id == id }
}
