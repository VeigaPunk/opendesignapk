package com.opdapk.feature.design

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.opdapk.core.designsystem.theme.OpdFontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.navigation.NavHostController
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.theme.OpdSpacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Create a project with just a name, or with a design system and a skill chosen from the catalogs.
 * The pickers hand their ids back through [PickedIdEffect]; the ids are saved so a rotation does not
 * ask the user to choose again.
 */
@Composable
internal fun NewProjectScreen(nav: NavHostController, initialName: String?) {
    val api = rememberGatewayApi()
    val scope = rememberCoroutineScope()
    var name by rememberSaveable(initialName) { mutableStateOf(initialName.orEmpty()) }
    var designSystemId by rememberSaveable { mutableStateOf<String?>(null) }
    var skillId by rememberSaveable { mutableStateOf<String?>(null) }
    var templateId by rememberSaveable { mutableStateOf<String?>(null) }
    var attempted by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val bottomBar = rememberBottomBarPadding()

    PickedIdEffect(nav, PickerKeys.DESIGN_SYSTEM_ID) { designSystemId = it }
    PickedIdEffect(nav, PickerKeys.SKILL_ID) { skillId = it }
    PickedIdEffect(nav, PickerKeys.TEMPLATE_ID) { templateId = it }

    fun create() {
        val client = api ?: return
        val trimmed = name.trim()
        if (trimmed.isEmpty()) {
            attempted = true
            return
        }
        attempted = true
        busy = true
        error = null
        scope.launch {
            try {
                val body = buildJsonObject {
                    put("name", trimmed)
                    designSystemId?.let { put("designSystemId", it) }
                    skillId?.let { put("skillId", it) }
                    templateId?.let { put("templateId", it) }
                }
                val created = client.odCreateProject(body).project
                val id = created?.id.orEmpty()
                if (id.isBlank()) {
                    error = "The gateway accepted the request but did not name the new project."
                } else {
                    nav.navigate(ProjectDetailRoute(id)) {
                        popUpTo<NewProjectRoute> { inclusive = true }
                        launchSingleTop = true
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = describe(e)
            } finally {
                busy = false
            }
        }
    }

    DesignScaffold(
        title = "New project",
        onBack = { nav.popBackStack() },
    ) { content ->
        if (api == null) {
            EmptyState(
                title = "Not paired",
                message = "Pair this phone with a design gateway to create a project.",
                modifier = Modifier.fillMaxSize().then(content),
            )
            return@DesignScaffold
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .then(content)
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.md)
                .padding(bottom = bottomBar),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.lg),
        ) {
            OutlinedTextField(
                value = name,
                onValueChange = {
                    name = it
                    if (it.isNotBlank()) attempted = false
                },
                label = { Text("Project name") },
                singleLine = true,
                isError = attempted && name.isBlank(),
                supportingText = if (attempted && name.isBlank()) {
                    { Text("Give the project a name.") }
                } else {
                    null
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = OpdSpacing.touchTarget),
            )

            SectionCard(
                title = "Design system",
                subtitle = "Optional. Sets the colours, type and surfaces the project starts from.",
            ) {
                ChosenIdRow(
                    value = designSystemId,
                    chooseLabel = "Choose a design system",
                    clearDescription = "Clear design system",
                    onChoose = { nav.navigate(DesignSystemsRoute(pick = true)) },
                    onClear = { designSystemId = null },
                )
            }

            SectionCard(
                title = "Skill",
                subtitle = "Optional. Adds standing instructions to every run of this project.",
            ) {
                ChosenIdRow(
                    value = skillId,
                    chooseLabel = "Choose a skill",
                    clearDescription = "Clear skill",
                    onChoose = { nav.navigate(SkillsRoute(pick = true)) },
                    onClear = { skillId = null },
                )
            }

            SectionCard(
                title = "Template",
                subtitle = "Optional. Starts the project from a design template on the service.",
            ) {
                ChosenIdRow(
                    value = templateId,
                    chooseLabel = "Choose a template",
                    clearDescription = "Clear template",
                    onChoose = { nav.navigate(TemplatesRoute(pick = true)) },
                    onClear = { templateId = null },
                )
            }

            error?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            Button(
                onClick = ::create,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text(if (busy) "Creating…" else "Create project")
            }
        }
    }
}

/** A chosen catalog id with a way to clear it, or a button that opens the matching picker. */
@Composable
private fun ChosenIdRow(
    value: String?,
    chooseLabel: String,
    clearDescription: String,
    onChoose: () -> Unit,
    onClear: () -> Unit,
) {
    if (value == null) {
        OutlinedButton(
            onClick = onChoose,
            modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
        ) {
            Text(chooseLabel)
        }
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = OpdFontFamily),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        IconButton(
            onClick = onClear,
            modifier = Modifier.size(OpdSpacing.touchTarget),
        ) {
            Icon(Icons.Outlined.Close, contentDescription = clearDescription)
        }
    }
    Text(
        text = "Chosen from the catalogue. Clear it to pick a different one.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
