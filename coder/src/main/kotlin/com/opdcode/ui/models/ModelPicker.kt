package com.opdcode.ui.models

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.components.StatusPill
import com.opdapk.core.designsystem.components.StatusTone
import com.opdapk.core.designsystem.components.edgeFade
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdcode.data.ApiKey
import com.opdcode.data.ModelList
import com.opdcode.data.ModelRef
import com.opdcode.data.Settings
import com.opdcode.data.sum
import com.opdcode.engine.net.explain
import com.opdcode.engine.provider.ModelInfo
import com.opdcode.ui.common.ActionRow
import com.opdcode.ui.common.LocalGraph
import com.opdcode.ui.common.OpdBar
import com.opdcode.ui.common.Quiet
import com.opdcode.ui.common.SearchField
import com.opdcode.ui.common.SectionTitle
import com.opdcode.ui.common.TextDialog
import com.opdcode.ui.common.dollars
import com.opdcode.ui.common.shortCount
import com.opdcode.ui.usage.STALE_MILLIS
import com.opdcode.ui.usage.usageSummary

/** One line of the picker's list. */
sealed interface PickerRow {
    data class Title(val text: String, val keyId: String? = null, val sectionKey: String = "") : PickerRow
    data class Model(val ref: ModelRef, val model: ModelInfo, val keyLabel: String, val section: String, val sectionKey: String = "") : PickerRow
}

/** Puts favourites and recent models first, then every key's list, all narrowed by [query] and [keyId]. */
fun pickerRows(keys: List<ApiKey>, lists: Map<String, ModelList>, settings: Settings, query: String, keyId: String?): List<PickerRow> {
    val enabled = keys.filter { it.enabled && (keyId == null || it.id == keyId) }
    val words = query.trim().lowercase().split(' ').filter { it.isNotEmpty() }
    fun matches(model: ModelInfo, key: ApiKey): Boolean {
        val text = "${model.id} ${model.name} ${key.label} ${key.preset.name}".lowercase()
        return words.all { it in text }
    }
    fun section(title: String, id: String, refs: List<ModelRef>, ofKey: String? = null): List<PickerRow> {
        val rows = refs.mapNotNull { ref ->
            val key = enabled.firstOrNull { it.id == ref.keyId } ?: return@mapNotNull null
            val model = lists[key.id]?.models?.firstOrNull { it.id == ref.modelId } ?: ModelInfo(ref.modelId, unconfirmed = true)
            if (matches(model, key)) PickerRow.Model(ref, model, key.label, title, id) else null
        }
        return if (rows.isEmpty()) emptyList() else listOf(PickerRow.Title(title, ofKey, id)) + rows
    }
    val top = section("Favourites", "favourites", settings.favourites) +
        section("Recent", "recent", settings.recents.filter { it !in settings.favourites }.take(3))
    return top + enabled.flatMap { key -> section(key.label, "key:${key.id}", lists[key.id]?.models.orEmpty().map { ModelRef(key.id, it.id) }, key.id) }
}

/** LazyColumn keys follow the section's id, not its title, so keys with the same name never collide. */
fun pickerRowKey(row: PickerRow): String =
    if (row is PickerRow.Model) "${row.sectionKey}|${row.ref.keyId}|${row.ref.modelId}" else "title|${(row as PickerRow.Title).sectionKey}"

@Composable
fun ModelPicker(selected: ModelRef?, onPick: (ModelRef) -> Unit, onBack: () -> Unit, onAddKey: () -> Unit, onOpenKeys: () -> Unit = onAddKey) {
    BackHandler(onBack = onBack)
    val graph = LocalGraph.current
    val keys by graph.keys.keys.collectAsState()
    val lists by graph.models.lists.collectAsState()
    val settings by graph.settings.settings.collectAsState()
    val usage by graph.usage.usage.collectAsState()
    val enabled = keys.filter { it.enabled }
    var query by rememberSaveable { mutableStateOf("") }
    var keyId by rememberSaveable { mutableStateOf<String?>(null) }
    var typing by rememberSaveable { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val rows = remember(keys, lists, settings, query, keyId) { pickerRows(keys, lists, settings, query, keyId) }

    LaunchedEffect(enabled.map { it.id }) { enabled.forEach { graph.refreshUsage(it.id, STALE_MILLIS) } }
    LaunchedEffect(enabled.map { it.id }) { enabled.filter { graph.models.isStale(it.id) }.forEach { graph.refreshModels(it.id) } }
    // A shorter list starts at its top, not wherever the longer one was.
    LaunchedEffect(query, keyId) { listState.scrollToItem(0) }

    Scaffold(
        topBar = {
            OpdBar("Pick a model", listState.canScrollBackward, onBack) {
                IconButton(onClick = { enabled.forEach { graph.refreshModels(it.id) } }, enabled = enabled.isNotEmpty()) {
                    Icon(Icons.Outlined.Refresh, contentDescription = "Load the lists again")
                }
            }
        },
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        if (enabled.isEmpty()) {
            EmptyState(
                if (keys.isEmpty()) "No keys yet" else "All keys are off",
                if (keys.isEmpty()) "Models come from your own keys. Add one to see what it offers." else "Turn a key on in Keys, or add another one.",
                Icons.Outlined.Key, if (keys.isEmpty()) "Add a key" else "Open Keys",
                if (keys.isEmpty()) onAddKey else onOpenKeys, Modifier.padding(padding).fillMaxSize(),
            )
            return@Scaffold
        }
        Column(Modifier.fillMaxSize().padding(padding)) {
            Column(Modifier.padding(horizontal = OpdSpacing.lg)) {
                SearchField(query, { query = it }, "Search models")
                if (enabled.size > 1) KeyFilter(enabled, keyId) { keyId = it }
            }
            Box(Modifier.fillMaxWidth().heightIn(min = 4.dp)) {
                if (enabled.any { lists[it.id]?.loading == true }) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = OpdSpacing.xxl)) {
                enabled.filter { keyId == null || it.id == keyId }.forEach { key ->
                    lists[key.id]?.error?.let { error ->
                        item(key = "error-${key.id}") {
                            val text = error.explain(key.label)
                            Problem(text.title, text.message)
                        }
                    }
                }
                items(rows, key = ::pickerRowKey) { row ->
                    when (row) {
                        is PickerRow.Title -> Column(Modifier.padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.xs)) {
                            SectionTitle(row.text)
                            row.keyId?.let { id -> usageSummary(usage[id], graph.ledger.today(id).sum()) }?.let { Quiet(it) }
                        }
                        is PickerRow.Model -> ModelRow(
                            row, row.ref == selected, row.ref in settings.favourites,
                            onPick = { onPick(row.ref) }, onFavourite = { graph.settings.toggleFavourite(row.ref) },
                        )
                    }
                }
                if (rows.isEmpty() && query.isNotBlank()) {
                    item { Quiet("No model matches “$query”.", Modifier.padding(OpdSpacing.lg)) }
                }
                val withoutTools = settings.withoutTools.filter { ref -> enabled.any { it.id == ref.keyId } && (keyId == null || ref.keyId == keyId) }
                if (withoutTools.isNotEmpty()) {
                    item(key = "retry-tools") {
                        ActionRow(Icons.Outlined.Refresh, "Try tools again", "Models that said they cannot use tools will try using them again") {
                            graph.settings.update { it.copy(withoutTools = it.withoutTools - withoutTools.toSet()) }
                        }
                    }
                }
                item(key = "typed") {
                    HorizontalDivider(Modifier.padding(vertical = OpdSpacing.sm))
                    ActionRow(Icons.Outlined.Keyboard, "Type a model name", "For a model the provider's list leaves out") { typing = true }
                }
            }
        }
    }

    if (typing) {
        var target by rememberSaveable { mutableStateOf(keyId ?: enabled.first().id) }
        TextDialog(
            title = "Type a model name", label = "Model name, as in the provider's docs", initial = query.trim(), action = "Use it",
            onDismiss = { typing = false },
            problem = { name -> if (name.any(Char::isWhitespace)) "A model name has no spaces." else null },
            extra = { if (enabled.size > 1) KeyFilter(enabled, target, all = false) { target = it ?: target } },
        ) { name ->
            graph.models.addTyped(target, name)
            onPick(ModelRef(target, name))
        }
    }
}

@Composable
private fun KeyFilter(keys: List<ApiKey>, selected: String?, all: Boolean = true, onSelect: (String?) -> Unit) {
    val scroll = rememberScrollState()
    Row(
        modifier = Modifier.edgeFade(scroll, horizontal = true, color = MaterialTheme.colorScheme.surface).horizontalScroll(scroll),
        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
    ) {
        if (all) FilterChip(selected = selected == null, onClick = { onSelect(null) }, label = { Text("All keys") })
        keys.forEach { key -> FilterChip(selected = selected == key.id, onClick = { onSelect(key.id) }, label = { Text(key.label) }) }
    }
}

@Composable
private fun Problem(title: String, message: String) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer, shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth().padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.xs).semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Column(Modifier.padding(OpdSpacing.md)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(message, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun ModelRow(row: PickerRow.Model, selected: Boolean, favourite: Boolean, onPick: () -> Unit, onFavourite: () -> Unit) {
    val model = row.model
    Surface(color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(
                modifier = Modifier.weight(1f).clickable(onClickLabel = "Use this model", onClick = onPick)
                    .heightIn(min = 56.dp).padding(start = OpdSpacing.lg, top = OpdSpacing.sm, bottom = OpdSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(model.name, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (model.id != model.name) Quiet(model.id)
                val facts = facts(model, row.keyLabel.takeIf { it != row.section })
                if (facts.isNotEmpty()) Quiet(facts)
                Badges(model)
            }
            IconToggleButton(checked = favourite, onCheckedChange = { onFavourite() }, modifier = Modifier.padding(end = OpdSpacing.xs)) {
                Icon(
                    if (favourite) Icons.Outlined.Star else Icons.Outlined.StarBorder,
                    contentDescription = if (favourite) "Remove ${model.name} from favourites" else "Add ${model.name} to favourites",
                    tint = if (favourite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun Badges(model: ModelInfo) {
    val badges = buildList {
        if (model.tools == true) add("Tools")
        if (model.tools == false) add("No tools")
        if (model.vision == true) add("Images")
        if (model.reasoning == true) add("Reasoning")
        if (model.unconfirmed) add("Not confirmed")
    }
    if (badges.isEmpty()) return
    Row(horizontalArrangement = Arrangement.spacedBy(OpdSpacing.xs), modifier = Modifier.padding(top = 2.dp)) {
        badges.forEach { StatusPill(it, StatusTone.Neutral) }
    }
}

/** What the provider says about a model, on one line; nothing is guessed. */
fun facts(model: ModelInfo, keyLabel: String?): String = buildList {
    keyLabel?.let { add(it) }
    model.contextTokens?.let { add("${shortCount(it)} context") }
    model.maxOutputTokens?.let { add("${shortCount(it)} out") }
    val input = model.inputPrice
    val output = model.outputPrice
    if (input != null && output != null) add(if (input == 0.0 && output == 0.0) "free" else "${dollars(input)} in, ${dollars(output)} out per 1M")
}.joinToString(" · ")
