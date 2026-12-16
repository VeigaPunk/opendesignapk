package com.opdapk.feature.design

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.opdapk.core.designsystem.theme.OpdFontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.components.ErrorState
import com.opdapk.core.designsystem.components.SkeletonCardList
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.obj
import com.opdapk.core.model.string
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

private const val TAB_DESIGN = 0
private const val TAB_PROMPT = 1

/**
 * The two template catalogues. Design templates describe a way of making a design; prompt
 * templates carry a written prompt. Each tab loads only its own catalogue, so switching tabs never
 * holds the other list in memory.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TemplatesScreen(pick: Boolean, nav: NavHostController) {
    val api = rememberGatewayApi()
    var tab by rememberSaveable { mutableIntStateOf(TAB_DESIGN) }
    var query by rememberSaveable { mutableStateOf("") }
    val load = rememberOdCachedLoad("templates:$tab", tab) { client ->
        val page = when (tab) {
            TAB_PROMPT -> client.odGet(OdPaths.PROMPT_TEMPLATES).catalogPage("promptTemplates")
            else -> client.odGet(OdPaths.DESIGN_TEMPLATES).catalogPage("designTemplates")
        }
        TemplatePage(tab, page.items.map(::OdSkillInfo))
    }
    val page = load.value?.takeIf { it.tab == tab }

    DesignScaffold(
        title = if (pick) "Choose a template" else "Templates",
        onBack = { nav.popBackStack() },
    ) { modifier ->
        if (api == null) {
            EmptyState(
                title = "Not connected",
                message = "Pair this device with the design service to browse templates.",
                modifier = modifier.fillMaxSize(),
            )
            return@DesignScaffold
        }
        Column(
            modifier = modifier
                .fillMaxSize()
                .padding(horizontal = OpdSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        ) {
            PrimaryTabRow(selectedTabIndex = tab) {
                Tab(
                    selected = tab == TAB_DESIGN,
                    onClick = { tab = TAB_DESIGN },
                    text = { Text("Design") },
                )
                Tab(
                    selected = tab == TAB_PROMPT,
                    onClick = { tab = TAB_PROMPT },
                    text = { Text("Prompt") },
                )
            }
            if (pick) {
                Text(
                    text = "Open a template, then choose Use this template.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            SearchField(
                value = query,
                onValueChange = { query = it },
                label = "Search templates",
            )
            when {
                page != null -> TemplateList(
                    page = page,
                    kind = if (tab == TAB_PROMPT) "prompt" else "design",
                    query = query,
                    pick = pick,
                    nav = nav,
                    modifier = Modifier.weight(1f),
                )

                load.error != null -> ErrorState(
                    title = "Templates did not load",
                    message = load.error,
                    onRetry = load.reload,
                    modifier = Modifier
                        .weight(1f)
                        .padding(vertical = OpdSpacing.sm),
                )

                else -> SkeletonCardList(
                    count = 4,
                    modifier = Modifier
                        .weight(1f)
                        .padding(vertical = OpdSpacing.sm),
                )
            }
        }
    }
}

@Composable
private fun TemplateList(
    page: TemplatePage,
    kind: String,
    query: String,
    pick: Boolean,
    nav: NavHostController,
    modifier: Modifier = Modifier,
) {
    if (page.rows.isEmpty()) {
        EmptyState(
            title = "No templates in this catalogue",
            message = "The design service answered with an empty list for this tab.",
            modifier = modifier,
        )
        return
    }
    val visible = remember(page.rows, query) {
        if (query.isBlank()) page.rows else page.rows.filter { it.matchesQuery(query) }
    }
    if (visible.isEmpty()) {
        EmptyState(
            title = "No templates match that search",
            message = "Try fewer words or a different term.",
            modifier = modifier,
        )
        return
    }
    val bottomBar = rememberBottomBarPadding()
    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(
            top = OpdSpacing.sm,
            bottom = OpdSpacing.sm + bottomBar,
        ),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
    ) {
        itemsIndexed(
            items = visible,
            key = { index, info -> info.id.ifBlank { "template-$index" } },
        ) { _, info ->
            TemplateCard(
                info = info,
                kind = kind,
                onClick = {
                    if (info.id.isNotBlank()) {
                        nav.navigate(
                            TemplateDetailRoute(kind = kind, id = info.id, pick = pick),
                        )
                    }
                },
            )
        }
    }
}

@Composable
private fun TemplateCard(info: OdSkillInfo, kind: String, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        enabled = info.id.isNotBlank(),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = OpdSpacing.touchTarget),
    ) {
        Column(
            modifier = Modifier.padding(OpdSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        ) {
            Text(
                text = if (kind == "prompt") info.title else info.name,
                style = MaterialTheme.typography.titleMedium,
            )
            info.description?.takeIf { it.isNotBlank() }?.let { description ->
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (kind == "prompt") {
                MetaLine(listOf(info.category, info.model, info.aspect))
            } else {
                MetaLine(listOf(info.mode, info.surface))
            }
        }
    }
}

/** The template record, its prompt text and its Markdown body, from either catalogue detail route. */
@Composable
internal fun TemplateDetailScreen(kind: String, id: String, pick: Boolean, nav: NavHostController) {
    val api = rememberGatewayApi()
    val isPrompt = kind == "prompt"
    val load = rememberOdCachedLoad("template:$kind:$id", kind, id) { client ->
        if (isPrompt) {
            client.odGet(OdPaths.promptTemplate(id)).promptTemplate()
        } else {
            client.odGet(OdPaths.designTemplate(id)).designTemplateRecord()
        }
    }
    val info = load.value
    val title = when {
        info == null -> if (isPrompt) "Prompt template" else "Design template"
        isPrompt -> info.title
        else -> info.name
    }

    DesignScaffold(title = title, onBack = { nav.popBackStack() }) { modifier ->
        if (api == null) {
            EmptyState(
                title = "Not connected",
                message = "Pair this device with the design service to open this template.",
                modifier = modifier.fillMaxSize(),
            )
            return@DesignScaffold
        }
        when {
            info != null -> TemplateDetailContent(
                info = info,
                isPrompt = isPrompt,
                id = id,
                pick = pick,
                nav = nav,
                modifier = modifier.fillMaxSize(),
            )

            load.loading -> SkeletonCardList(
                count = 4,
                modifier = modifier
                    .fillMaxSize()
                    .padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm),
            )

            load.error != null -> ErrorState(
                title = "That template did not load",
                message = load.error,
                onRetry = load.reload,
                modifier = modifier.fillMaxSize(),
            )

            else -> EmptyState(
                title = "That template is not available",
                message = "The design service did not send this template.",
                actionLabel = "Try again",
                onAction = load.reload,
                modifier = modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
private fun TemplateDetailContent(
    info: OdSkillInfo,
    isPrompt: Boolean,
    id: String,
    pick: Boolean,
    nav: NavHostController,
    modifier: Modifier = Modifier,
) {
    val bottomBar = rememberBottomBarPadding()
    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm)
            .padding(bottom = bottomBar),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
    ) {
        SectionCard(title = "About") {
            info.description?.takeIf { it.isNotBlank() }?.let { description ->
                Text(text = description, style = MaterialTheme.typography.bodyMedium)
            }
            KeyValue("Category", info.category)
            KeyValue("Mode", info.mode)
            KeyValue("Surface", info.surface)
            KeyValue("Model", info.model)
            KeyValue("Aspect", info.aspect)
            KeyValue("Tags", info.tags.joinToString(", "))
        }

        if (pick) {
            Button(
                onClick = { deliverPick(nav, PickerKeys.TEMPLATE_ID, id) },
                enabled = id.isNotBlank(),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text("Use this template")
            }
        }

        val prompt = if (isPrompt) promptText(info) else null
        if (prompt != null) {
            SectionCard(title = "Prompt") {
                PromptTextBlock(prompt)
            }
        }

        if (!isPrompt) {
            if (info.triggers.isNotEmpty()) {
                SectionCard(title = "Triggers") {
                    PillFlow(info.triggers)
                }
            }
            info.examplePrompt?.takeIf { it.isNotBlank() }?.let { example ->
                SectionCard(title = "Example prompt") {
                    PromptTextBlock(example)
                }
            }
            info.body?.takeIf { it.isNotBlank() }?.let { body ->
                SectionCard(title = "How this template works") {
                    MarkdownBlock(body)
                }
            }
        }

        templateExamplePath(isPrompt = isPrompt, id = id)?.let { path ->
            SectionCard(title = "Example") {
                Text(
                    text = "Opens a sample made with this template.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(
                    onClick = {
                        nav.navigate(
                            HtmlPreviewRoute(title = "Example · ${info.title}", path = path),
                        )
                    },
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text("Open example")
                }
            }
        }
    }
}

/**
 * The example route a template detail may open, or null when there is none. A prompt template's
 * example route answers its detail JSON, which is not a page: rendering that as HTML only shows
 * raw JSON, so a prompt template offers no example action at all.
 */
internal fun templateExamplePath(isPrompt: Boolean, id: String): String? =
    if (isPrompt || id.isBlank()) null else OdPaths.designTemplateExample(id)

/** The prompt a prompt-template record carries; a design template may only have a body. */
private fun promptText(info: OdSkillInfo): String? {
    val prompt = info.raw.string("prompt")?.takeIf { it.isNotBlank() }
    return prompt ?: info.body?.takeIf { it.isNotBlank() }
}

/** A design-template detail is the record itself; tolerate the `{designTemplate: …}` wrapper too. */
private fun JsonElement.designTemplateRecord(): OdSkillInfo? {
    val objectValue = this as? JsonObject ?: return null
    val inner = objectValue.obj("designTemplate") ?: objectValue
    return OdSkillInfo(inner)
}

private fun OdSkillInfo.matchesQuery(query: String): Boolean {
    val needle = query.trim()
    if (needle.isEmpty()) return true
    return listOfNotNull(name, title, description).any { it.contains(needle, ignoreCase = true) } ||
        tags.any { it.contains(needle, ignoreCase = true) }
}

@Composable
private fun MetaLine(parts: List<String?>) {
    val text = parts.filterNotNull().filter { it.isNotBlank() }.joinToString(" · ")
    if (text.isNotEmpty()) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun Pill(text: String) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shape = RoundedCornerShape(percent = 50),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = OpdSpacing.sm, vertical = OpdSpacing.xs),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PillFlow(values: List<String>) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
    ) {
        values.forEach { Pill(it) }
    }
}

/** A prompt as written, selectable and monospaced so its shape stays readable. */
@Composable
private fun PromptTextBlock(text: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        shape = RoundedCornerShape(8.dp),
    ) {
        SelectionContainer {
            Text(
                text = text.trim(),
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = OpdFontFamily),
                modifier = Modifier.padding(OpdSpacing.sm),
            )
        }
    }
}

private class TemplatePage(val tab: Int, val rows: List<OdSkillInfo>)
