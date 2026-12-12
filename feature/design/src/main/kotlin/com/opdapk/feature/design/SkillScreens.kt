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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.navigation.NavHostController
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.theme.OpdSpacing
import kotlinx.serialization.json.JsonObject

/** The skill catalogue: 169 small records, searched by name, description and triggers. */
@Composable
internal fun SkillsScreen(pick: Boolean, nav: NavHostController) {
    val api = rememberGatewayApi()
    val load = rememberOdCachedLoad("skills") { client ->
        client.odCatalog("skills", "skills").items
            .map { OdSkillInfo(it.raw) }
            .filter { it.id.isNotBlank() }
            .distinctBy { it.id }
    }
    var query by rememberSaveable { mutableStateOf("") }
    DesignScaffold(
        title = if (pick) "Choose a skill" else "Skills",
        onBack = { nav.popBackStack() },
    ) { modifier ->
        if (api == null) {
            UnpairedState(modifier)
            return@DesignScaffold
        }
        Column(modifier = modifier.fillMaxSize()) {
            SearchField(
                value = query,
                onValueChange = { query = it },
                label = "Search skills",
                modifier = Modifier.padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm),
            )
            OdLoadBox(
                load = load,
                modifier = Modifier.fillMaxSize(),
                emptyTitle = "No skills",
                emptyMessage = "Skills offered by the gateway appear here.",
                isEmpty = { it.isEmpty() },
            ) { skills ->
                val filtered = remember(query, skills) { filterSkills(skills, query) }
                if (filtered.isEmpty()) {
                    EmptyState(
                        title = "No matches",
                        message = "No skill matches that search.",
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
                        items(filtered, key = { it.id }) { skill ->
                            SkillRow(
                                skill = skill,
                                onClick = {
                                    if (pick) {
                                        deliverPick(nav, PickerKeys.SKILL_ID, skill.id)
                                    } else {
                                        nav.navigate(SkillDetailRoute(skill.id))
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

private fun filterSkills(skills: List<OdSkillInfo>, query: String): List<OdSkillInfo> {
    val term = query.trim()
    if (term.isEmpty()) return skills
    return skills.filter { skill ->
        skill.name.contains(term, ignoreCase = true) ||
            skill.description?.contains(term, ignoreCase = true) == true ||
            skill.triggers.any { it.contains(term, ignoreCase = true) }
    }
}

@Composable
private fun SkillRow(skill: OdSkillInfo, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(OpdSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        ) {
            Text(
                text = skill.name,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            skill.category?.takeIf { it.isNotBlank() }?.let { category ->
                Text(
                    text = category,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            skill.description?.takeIf { it.isNotBlank() }?.let { description ->
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** One skill: what it does, when it applies, and its example page when the gateway has one. */
@Composable
internal fun SkillDetailScreen(id: String, pick: Boolean, nav: NavHostController) {
    val api = rememberGatewayApi()
    val load = rememberOdCachedLoad("skill:$id", id) { client ->
        val raw = client.odGet(OdPaths.skill(id))
        OdSkillInfo(raw as? JsonObject ?: JsonObject(emptyMap()))
    }
    DesignScaffold(
        title = if (pick) "Choose a skill" else "Skill",
        onBack = { nav.popBackStack() },
    ) { modifier ->
        if (api == null) {
            UnpairedState(modifier)
            return@DesignScaffold
        }
        OdLoadBox(load = load, modifier = modifier.fillMaxSize()) { skill ->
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
                    text = skill.name,
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.semantics { heading() },
                )
                skill.description?.takeIf { it.isNotBlank() }?.let { description ->
                    Text(text = description, style = MaterialTheme.typography.bodyLarge)
                }
                SectionCard("Details") {
                    KeyValue("Mode", skill.mode)
                    KeyValue("Surface", skill.surface)
                    KeyValue("Source", skill.source)
                    KeyValue("Category", skill.category)
                }
                if (skill.triggers.isNotEmpty()) {
                    SectionCard("Triggers") {
                        TriggerChips(skill.triggers)
                    }
                }
                skill.examplePrompt?.takeIf { it.isNotBlank() }?.let { prompt ->
                    SectionCard("Example prompt") {
                        Text(text = prompt, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
                    if (pick) {
                        Button(
                            onClick = {
                                deliverPick(nav, PickerKeys.SKILL_ID, skill.id.ifBlank { id })
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = OpdSpacing.touchTarget),
                        ) {
                            Text("Use this skill")
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            nav.navigate(
                                HtmlPreviewRoute(
                                    title = "Example · " + skill.name,
                                    path = OdPaths.skillExample(id),
                                ),
                            )
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = OpdSpacing.touchTarget),
                    ) {
                        Text("Example")
                    }
                }
                skill.body?.takeIf { it.isNotBlank() }?.let { body ->
                    SectionCard("How it works") {
                        MarkdownBlock(body)
                    }
                }
            }
        }
    }
}

/** Trigger phrases as tags: they describe the skill, so they are not controls. */
@Composable
private fun TriggerChips(triggers: List<String>) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
    ) {
        triggers.forEach { trigger ->
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Text(
                    text = trigger,
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(
                        horizontal = OpdSpacing.sm,
                        vertical = OpdSpacing.xs,
                    ),
                )
            }
        }
    }
}
