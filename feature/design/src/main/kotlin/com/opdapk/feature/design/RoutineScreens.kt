package com.opdapk.feature.design

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.navigation.NavHostController
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.obj
import com.opdapk.core.model.string
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** Scheduled routines, as the design service keeps them. */
@Composable
internal fun RoutinesScreen(nav: NavHostController) {
    val api = rememberGatewayApi()
    val load = rememberOdLoad { client -> client.odGet(OdPaths.ROUTINES) }

    DesignScaffold(
        title = "Routines",
        onBack = { nav.popBackStack() },
    ) { modifier ->
        if (api == null) {
            UnpairedState(modifier)
            return@DesignScaffold
        }
        OdLoadBox(
            load = load,
            modifier = modifier,
            emptyTitle = "No routines yet",
            emptyMessage = "Routines scheduled on the design service appear here with their schedule.",
            isEmpty = { answer -> answer.routines().isEmpty() },
        ) { answer ->
            val routines = answer.routines()
            val bottomBar = rememberBottomBarPadding()
            LazyColumn(
                modifier = modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = OpdSpacing.lg,
                    end = OpdSpacing.lg,
                    top = OpdSpacing.sm,
                    bottom = OpdSpacing.lg + bottomBar,
                ),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
            ) {
                items(routines, key = { it.id }) { routine ->
                    RoutineRow(routine = routine, onOpen = {
                        nav.navigate(RoutineDetailRoute(routine.id)) { launchSingleTop = true }
                    })
                }
            }
        }
    }
}

@Composable
private fun RoutineRow(routine: OdRoutine, onOpen: () -> Unit) {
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
            routine.description?.takeIf { it.isNotBlank() }?.let { description ->
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = listOf(
                    routine.schedule?.takeIf { it.isNotBlank() } ?: "No schedule",
                    if (routine.enabled) "Enabled" else "Paused",
                ).joinToString(" · "),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** One routine, with a confirmed way to start it now. */
@Composable
internal fun RoutineDetailScreen(id: String, nav: NavHostController) {
    val api = rememberGatewayApi()
    val load = rememberOdCachedLoad("routine:$id", id) { client -> client.odGet(OdPaths.routine(id)) }
    val scope = rememberCoroutineScope()
    var confirming by remember { mutableStateOf(false) }
    var starting by remember { mutableStateOf(false) }
    var actionError by remember { mutableStateOf<String?>(null) }
    var started by rememberSaveable { mutableStateOf(false) }
    var startedRunId by rememberSaveable { mutableStateOf<String?>(null) }
    var startedProjectId by rememberSaveable { mutableStateOf<String?>(null) }
    var startedConversationId by rememberSaveable { mutableStateOf<String?>(null) }
    var startedAgentRunId by rememberSaveable { mutableStateOf<String?>(null) }

    fun startRun() {
        val client = api ?: return
        if (starting) return
        starting = true
        actionError = null
        scope.launch {
            try {
                val answer = client.odPost(OdPaths.routineRun(id)) as? JsonObject
                val run = answer?.obj("run")
                startedRunId = run?.string("id")
                    ?: run?.string("runId")
                    ?: answer?.string("run")?.takeIf { it.isNotBlank() }
                    ?: answer?.string("runId")
                startedProjectId = answer?.string("projectId")
                    ?: load.value?.routineRecord()?.projectId
                startedConversationId = answer?.string("conversationId")
                startedAgentRunId = answer?.string("agentRunId")
                started = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                actionError = describe(e)
            } finally {
                starting = false
            }
        }
    }

    DesignScaffold(
        title = "Routine",
        onBack = { nav.popBackStack() },
    ) { modifier ->
        if (api == null) {
            UnpairedState(modifier)
            return@DesignScaffold
        }
        OdLoadBox(
            load = load,
            modifier = modifier,
            emptyTitle = "That routine is not here",
            emptyMessage = "The design service did not return this routine.",
        ) { answer ->
            val routine = answer.routineRecord()
            if (routine == null) {
                Text(
                    text = "The design service did not return a routine record.",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = modifier.padding(OpdSpacing.lg),
                )
                return@OdLoadBox
            }
            val bottomBar = rememberBottomBarPadding()
            Column(
                modifier = modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm)
                    .padding(bottom = bottomBar),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
            ) {
                SectionCard(title = routine.name) {
                    routine.description?.takeIf { it.isNotBlank() }?.let { description ->
                        Text(text = description, style = MaterialTheme.typography.bodyMedium)
                    }
                    KeyValue(label = "Schedule", value = routine.schedule)
                    KeyValue(label = "State", value = if (routine.enabled) "Enabled" else "Paused")
                    KeyValue(
                        label = "Last run",
                        value = formatTime(routine.lastRunAt) ?: "Never run",
                    )
                    KeyValue(label = "Project", value = routine.projectId)
                }
                if (started) {
                    SectionCard(title = "Run started") {
                        Text(
                            text = "The design service accepted the run and is working on it now.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        KeyValue(label = "Run", value = startedRunId)
                        KeyValue(label = "Project", value = startedProjectId)
                        KeyValue(label = "Conversation", value = startedConversationId)
                        KeyValue(label = "Agent run", value = startedAgentRunId)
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
                    onClick = { confirming = true },
                    enabled = !starting,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text(if (starting) "Starting…" else "Run now")
                }
            }
        }
    }

    if (confirming) {
        ConfirmDialog(
            title = "Run this routine now?",
            message = "Starting a run sends work to the design service, which may take a while " +
                "and uses your configured agent.",
            confirmLabel = "Run now",
            onConfirm = {
                confirming = false
                startRun()
            },
            onDismiss = { confirming = false },
        )
    }
}

/** The routine record, whether the answer is the record itself or wraps it in `routine`. */
private fun JsonElement?.routineRecord(): OdRoutine? {
    val outer = this as? JsonObject ?: return null
    return OdRoutine(outer.obj("routine") ?: outer)
}
