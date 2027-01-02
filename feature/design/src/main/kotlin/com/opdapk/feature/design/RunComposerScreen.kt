package com.opdapk.feature.design

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import com.opdapk.core.data.LocalAppGraph
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.network.GatewayException

/**
 * Starts one agent run for [projectId]. The message is required; the agent and model come from the
 * service's own list; the design system and skill are optional and can arrive from a picker or from
 * the project's saved choices. When [conversationId] is present the message follows up in that
 * conversation unless the switch is turned off, in which case the field is left out entirely.
 *
 * With [pluginId] the run uses that plugin: its access is listed in place of the design system and
 * skill, and the run cannot start before the plugin is installed.
 */
@Composable
internal fun RunComposerScreen(
    projectId: String,
    conversationId: String?,
    pluginId: String?,
    nav: NavHostController,
) {
    val api = rememberGatewayApi()
    if (api == null) {
        DesignScaffold(title = "New run", onBack = { nav.popBackStack() }) { contentModifier ->
            UnpairedState(modifier = contentModifier)
        }
        return
    }
    val graph = LocalAppGraph.current
    val starter: RunStartViewModel = viewModel(key = "run-start:$projectId") {
        RunStartViewModel(api = { graph.gateway.api?.asDesignRunApi() })
    }
    val startState by starter.state.collectAsStateWithLifecycle()
    val starting = startState.starting
    var message by rememberSaveable { mutableStateOf(startingMessage(pluginId)) }
    var agentId by rememberSaveable { mutableStateOf<String?>(null) }
    var modelId by rememberSaveable { mutableStateOf<String?>(null) }
    var designSystemId by rememberSaveable { mutableStateOf<String?>(null) }
    var skillId by rememberSaveable { mutableStateOf<String?>(null) }
    var followUp by rememberSaveable { mutableStateOf(true) }
    var prefilled by rememberSaveable { mutableStateOf(false) }
    var agentReady by remember { mutableStateOf(false) }
    val bottomBar = rememberBottomBarPadding()

    LaunchedEffect(startState.startedRunId) {
        val runId = startState.startedRunId ?: return@LaunchedEffect
        nav.navigate(RunDetailRoute(runId = runId, projectId = projectId)) {
            popUpTo<RunComposerRoute> { inclusive = true }
        }
    }

    val projectLoad = rememberOdCachedLoad("project:$projectId", projectId) { client -> client.odProject(projectId).project }
    val project = projectLoad.value

    LaunchedEffect(project) {
        val loaded = project ?: return@LaunchedEffect
        if (prefilled) return@LaunchedEffect
        if (designSystemId == null) designSystemId = loaded.designSystemId
        if (skillId == null) skillId = loaded.skillId
        prefilled = true
    }

    PickedIdEffect(nav, PickerKeys.DESIGN_SYSTEM_ID) { designSystemId = it }
    PickedIdEffect(nav, PickerKeys.SKILL_ID) { skillId = it }

    val pluginLoad = rememberOdLoad(pluginId) { client ->
        try {
            PluginLookup(pluginId?.let { client.odGet(OdPaths.plugin(it)).pluginRecord() })
        } catch (e: GatewayException) {
            if (e.isNotFound()) PluginLookup(null) else throw e
        }
    }
    val plugin = pluginLoad.value?.info

    val canStart = !starting &&
        (pluginId == null || plugin != null) &&
        agentReady &&
        !agentId.isNullOrBlank() &&
        message.isNotBlank()
    val title = project?.name?.takeIf { it.isNotBlank() }?.let { "New run · $it" } ?: "New run"

    DesignScaffold(title = title, onBack = { nav.popBackStack() }) { contentModifier ->
        Column(
            modifier = contentModifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm)
                .padding(bottom = bottomBar),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
        ) {
            projectLoad.error?.let { error ->
                InlineNotice(
                    text = "Project details did not load. $error",
                    onRetry = projectLoad.reload,
                )
            }

            if (pluginId != null) PluginRunSection(pluginId = pluginId, load = pluginLoad)

            SectionCard(title = "Message") {
                OutlinedTextField(
                    value = message,
                    onValueChange = { message = it },
                    label = { Text("Message") },
                    placeholder = { Text("Describe the design or the change you want") },
                    minLines = 6,
                    supportingText = {
                        Text(
                            if (conversationId != null) {
                                "A follow-up keeps this conversation and everything said so far."
                            } else {
                                "Describe what to design or change. The run starts with this message."
                            },
                        )
                    },
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Sentences,
                        keyboardType = KeyboardType.Text,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            SectionCard(title = "Agent and model") {
                AgentModelPicker(
                    selectedAgentId = agentId,
                    selectedModelId = modelId,
                    onSelect = { agent, model ->
                        agentId = agent
                        modelId = model
                    },
                    onReady = { agentReady = true },
                )
            }

            if (pluginId == null) {
                SectionCard(title = "Design system and skill") {
                    IdChooser(
                        label = "Design system",
                        id = designSystemId,
                        chooseLabel = "Choose design system",
                        onChoose = { nav.navigate(DesignSystemsRoute(pick = true)) },
                        onClear = { designSystemId = null },
                    )
                    HorizontalDivider()
                    IdChooser(
                        label = "Skill",
                        id = skillId,
                        chooseLabel = "Choose skill",
                        onChoose = { nav.navigate(SkillsRoute(pick = true)) },
                        onClear = { skillId = null },
                    )
                }
            }

            if (conversationId != null) {
                SectionCard(title = "Conversation") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = OpdSpacing.touchTarget)
                            .toggleable(
                                value = followUp,
                                role = Role.Switch,
                                onValueChange = { followUp = it },
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Follow up in this conversation",
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            Text(
                                text = "Turn this off to start a separate conversation.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = followUp, onCheckedChange = null)
                    }
                }
            }

            startState.error?.let { error -> InlineNotice(text = error) }

            Button(
                onClick = {
                    val chosenAgent = agentId ?: return@Button
                    starter.start(
                        runBody(
                            projectId = projectId,
                            message = message,
                            agentId = chosenAgent,
                            modelId = modelId,
                            conversationId = conversationId.takeIf { followUp },
                            designSystemId = designSystemId,
                            skillId = skillId,
                            plugin = plugin,
                        ),
                    )
                },
                enabled = canStart,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text(if (starting) "Starting…" else "Start run")
            }
            if (starting) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = "Starting the run" },
                )
            }
        }
    }
}

/** One optional id, shown with the actions that change or clear it. */
@Composable
private fun IdChooser(
    label: String,
    id: String?,
    chooseLabel: String,
    onChoose: () -> Unit,
    onClear: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = id ?: "None chosen",
            style = MaterialTheme.typography.bodyMedium,
            color = if (id == null) {
                MaterialTheme.colorScheme.onSurfaceVariant
            } else {
                MaterialTheme.colorScheme.onSurface
            },
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(
                onClick = onChoose,
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text(if (id == null) chooseLabel else "Change")
            }
            if (id != null) {
                TextButton(
                    onClick = onClear,
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text("Clear ${label.lowercase()}")
                }
            }
        }
    }
}

/** A failure the person can read, optionally with a retry; announced when it appears. */
@Composable
private fun InlineNotice(text: String, onRetry: (() -> Unit)? = null) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
        color = MaterialTheme.colorScheme.errorContainer,
        shape = MaterialTheme.shapes.medium,
    ) {
        Column(
            modifier = Modifier.padding(OpdSpacing.md),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            if (onRetry != null) {
                TextButton(
                    onClick = onRetry,
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text("Try again")
                }
            }
        }
    }
}
