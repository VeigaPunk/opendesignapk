package com.opdapk.feature.design

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.theme.OpdSpacing
import java.util.Locale

/**
 * Chooses an agent and one of the models that agent itself lists.
 *
 * Only available agents are offered, and only the models an agent lists are selectable, so the
 * screen can never send a model id the service did not name. When a saved selection no longer
 * exists, the first available agent and its default model take its place. [onSelect] also receives
 * a null model for an agent that lists none, so the caller can leave the field out of the request.
 * [onReady] fires once the agent list has loaded, which lets the caller keep its Start action off
 * until the selection has been checked against the service's answer.
 */
@Composable
internal fun AgentModelPicker(
    selectedAgentId: String?,
    selectedModelId: String?,
    onSelect: (agentId: String, modelId: String?) -> Unit,
    onReady: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val load = rememberOdCachedLoad("agents", OdPaths.AGENTS) { api -> api.odGet(OdPaths.AGENTS).agents() }
    val available = remember(load.value) {
        load.value.orEmpty().filter { it.available && it.id.isNotBlank() }
    }
    val chosenAgent = available.firstOrNull { it.id == selectedAgentId } ?: available.firstOrNull()
    val chosenModel = chosenAgent?.let { agent ->
        agent.models.firstOrNull { it.id == selectedModelId } ?: agent.defaultModel
    }
    val select by rememberUpdatedState(onSelect)
    val ready by rememberUpdatedState(onReady)

    LaunchedEffect(load.value, selectedAgentId, selectedModelId) {
        val agents = load.value ?: return@LaunchedEffect
        ready()
        val agent = agents.firstOrNull { it.available && it.id.isNotBlank() && it.id == selectedAgentId }
            ?: agents.firstOrNull { it.available && it.id.isNotBlank() }
            ?: return@LaunchedEffect
        val model = agent.models.firstOrNull { it.id == selectedModelId } ?: agent.defaultModel
        if (agent.id != selectedAgentId || model?.id != selectedModelId) {
            select(agent.id, model?.id)
        }
    }

    OdLoadBox(
        load = load,
        modifier = modifier.fillMaxWidth(),
        emptyTitle = "No agent is installed",
        emptyMessage = "The design service did not list an agent this app can start, so a run cannot begin yet.",
        skeletonRows = 2,
        isEmpty = { agents -> agents.none { it.available && it.id.isNotBlank() } },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
            ) {
                Text(
                    text = "Agent",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                available.forEach { agent ->
                    AgentRow(agent = agent, selected = agent.id == chosenAgent?.id) {
                        onSelect(agent.id, agent.defaultModel?.id)
                    }
                }
            }
            if (chosenAgent != null) {
                HorizontalDivider(modifier = Modifier.padding(vertical = OpdSpacing.sm))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
                ) {
                    Text(
                        text = "Model",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (chosenAgent.models.isEmpty()) {
                        Text(
                            text = "This agent does not list models. The design service uses its own default.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        chosenAgent.models.forEach { model ->
                            ModelRow(
                                model = model,
                                selected = model.id == chosenModel?.id,
                            ) {
                                onSelect(chosenAgent.id, model.id)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AgentRow(agent: OdAgent, selected: Boolean, onSelect: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = OpdSpacing.touchTarget)
            .selectable(selected = selected, onClick = onSelect, role = Role.RadioButton)
            .padding(vertical = OpdSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
    ) {
        RadioButton(selected = selected, onClick = null)
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = agent.name,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            agent.version?.takeIf { it.isNotBlank() }?.let { version ->
                Text(
                    text = "Version $version",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ModelRow(model: OdAgentModel, selected: Boolean, onSelect: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = OpdSpacing.touchTarget)
            .selectable(selected = selected, onClick = onSelect, role = Role.RadioButton)
            .padding(vertical = OpdSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
    ) {
        RadioButton(selected = selected, onClick = null)
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = model.label,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            modelPriceLabel(model)?.let { price ->
                Text(
                    text = price,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val labels = listOfNotNull(
                model.cost?.takeIf { it.isNotBlank() }?.let { "Cost: $it" },
                model.capability?.takeIf { it.isNotBlank() }?.let { "Capability: $it" },
            )
            if (labels.isNotEmpty()) {
                Text(
                    text = labels.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** `$0.12 in · $0.48 out per million tokens`, or null when the service gave no price. */
private fun modelPriceLabel(model: OdAgentModel): String? {
    val input = model.inputPriceUsdPerMillion
    val output = model.outputPriceUsdPerMillion
    if (input == null && output == null) return null
    val parts = buildList {
        input?.let { add("${usd(it)} in") }
        output?.let { add("${usd(it)} out") }
    }
    return parts.joinToString(" · ") + " per million tokens"
}

private fun usd(value: Double): String {
    val safe = value.coerceAtLeast(0.0)
    val text = if (safe % 1.0 == 0.0) {
        String.format(Locale.US, "%.0f", safe)
    } else {
        String.format(Locale.US, "%.2f", safe)
    }
    return "$$text"
}
