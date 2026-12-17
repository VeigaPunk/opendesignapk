package com.opdapk.feature.design

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.navigation.NavHostController
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.obj
import com.opdapk.core.model.string
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** `POST /clip` body: trims text fields and targets an existing project or a new one. */
internal fun buildClipBody(
    url: String,
    title: String,
    html: String,
    projectId: String?,
    newProjectName: String,
): JsonObject {
    val trimmedTitle = title.trim()
    val trimmedProjectId = projectId?.trim()?.takeIf { it.isNotEmpty() }
    val trimmedName = newProjectName.trim()
    val target = when {
        trimmedProjectId != null -> buildJsonObject { put("projectId", trimmedProjectId) }
        trimmedName.isNotEmpty() -> buildJsonObject { put("newProjectName", trimmedName) }
        else -> null
    }
    return buildJsonObject {
        put("url", url.trim())
        if (trimmedTitle.isNotEmpty()) put("title", trimmedTitle)
        if (html.isNotBlank()) put("html", html)
        if (target != null) put("target", target)
    }
}

/**
 * Saves a page into a design project. A link alone keeps a reference with its title and URL;
 * pasted HTML is clipped as page content.
 */
@Composable
internal fun ClipScreen(
    url: String?,
    title: String?,
    projectId: String?,
    nav: NavHostController,
) {
    val api = rememberGatewayApi()
    val scope = rememberCoroutineScope()
    var link by rememberSaveable { mutableStateOf(url.orEmpty()) }
    var pageTitle by rememberSaveable { mutableStateOf(title.orEmpty()) }
    var html by rememberSaveable { mutableStateOf("") }
    var newProjectName by rememberSaveable { mutableStateOf("") }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var submitting by remember { mutableStateOf(false) }
    val bottomBar = rememberBottomBarPadding()

    fun submit() {
        val client = api ?: return
        val trimmedLink = link.trim()
        val problem = when {
            trimmedLink.isEmpty() -> "Add the page's link."
            !isHttpUrl(trimmedLink) ->
                "Enter a full link starting with http:// or https://."
            else -> null
        }
        if (problem != null) {
            error = problem
            return
        }
        error = null
        submitting = true
        scope.launch {
            try {
                val targetProjectId = projectId?.trim()?.takeIf { it.isNotEmpty() }
                val body = buildClipBody(
                    url = trimmedLink,
                    title = pageTitle,
                    html = html,
                    projectId = targetProjectId,
                    newProjectName = newProjectName,
                )
                val answer = client.odPost(OdPaths.CLIP, body) as? JsonObject
                val clippedProjectId = answer?.obj("project")?.string("id")
                if (clippedProjectId.isNullOrBlank()) {
                    error = "The page was saved, but the design service did not say which project it used."
                } else if (targetProjectId != null && clippedProjectId == targetProjectId) {
                    nav.popBackStack()
                } else {
                    nav.navigate(ProjectDetailRoute(clippedProjectId)) { launchSingleTop = true }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = describe(e)
            } finally {
                submitting = false
            }
        }
    }

    DesignScaffold(
        title = "Clip a page",
        onBack = { nav.popBackStack() },
    ) { modifier ->
        if (api == null) {
            UnpairedState(modifier)
            return@DesignScaffold
        }
        Column(
            modifier = modifier
                .fillMaxSize()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm)
                .padding(bottom = bottomBar),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
        ) {
            SectionCard(title = "What gets saved") {
                Text(
                    text = "A link saves a reference to the page: its title and URL.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = "HTML you paste is clipped into the project.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            SectionCard(title = "Page") {
                OutlinedTextField(
                    value = link,
                    onValueChange = { link = it },
                    label = { Text("Page link") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    supportingText = { Text("http:// or https://") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = OpdSpacing.touchTarget),
                )
                OutlinedTextField(
                    value = pageTitle,
                    onValueChange = { pageTitle = it },
                    label = { Text("Page title (optional)") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = OpdSpacing.touchTarget),
                )
                OutlinedTextField(
                    value = html,
                    onValueChange = { html = it },
                    label = { Text("Page HTML (optional)") },
                    supportingText = { Text("Paste the page's HTML to clip its content.") },
                    minLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            SectionCard(title = "Target") {
                if (projectId != null) {
                    Text(
                        text = "Adding the page to the project you came from.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                } else {
                    OutlinedTextField(
                        value = newProjectName,
                        onValueChange = { newProjectName = it },
                        label = { Text("New project name (optional)") },
                        singleLine = true,
                        supportingText = { Text("Leave empty to name the project from the page title.") },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = OpdSpacing.touchTarget),
                    )
                }
            }
            error?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Button(
                onClick = { submit() },
                enabled = !submitting,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text(if (submitting) "Clipping…" else "Clip page")
            }
        }
    }
}
