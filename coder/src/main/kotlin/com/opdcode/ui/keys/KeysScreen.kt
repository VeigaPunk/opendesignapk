package com.opdcode.ui.keys

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.components.OpdCard
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdcode.data.ApiKey
import com.opdcode.data.KeyUsageState
import com.opdcode.data.ModelList
import com.opdcode.data.UsageEntry
import com.opdcode.engine.net.explain
import com.opdcode.ui.common.LocalGraph
import com.opdcode.ui.common.LocalMessages
import com.opdcode.ui.common.OpdBar
import com.opdcode.ui.common.Quiet
import com.opdcode.ui.common.openInBrowser
import com.opdcode.ui.usage.KeyUsageDetails
import com.opdcode.ui.usage.STALE_MILLIS
import java.time.LocalDate

@Composable
fun KeysScreen(onBack: () -> Unit, onAdd: () -> Unit, onEdit: (String) -> Unit) {
    val graph = LocalGraph.current
    val keys by graph.keys.keys.collectAsState()
    val lists by graph.models.lists.collectAsState()
    val usage by graph.usage.usage.collectAsState()
    val entries by graph.ledger.entries.collectAsState()
    val list = rememberLazyGridState()
    LaunchedEffect(keys.map { it.id }) { keys.filter { it.enabled }.forEach { graph.refreshUsage(it.id, STALE_MILLIS) } }
    Scaffold(
        topBar = {
            OpdBar("Keys and usage", list.canScrollBackward, onBack) {
                if (keys.isNotEmpty()) {
                    IconButton(onClick = { keys.filter { it.enabled }.forEach { graph.refreshUsage(it.id) } }) {
                        Icon(Icons.Outlined.Refresh, contentDescription = "Load the usage again")
                    }
                }
            }
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = onAdd, icon = { Icon(Icons.Outlined.Add, contentDescription = null) }, text = { Text("Add a key") })
        },
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        if (keys.isEmpty()) {
            EmptyState(
                "No keys yet", "Paste a key from omp pass, Vercel, Open Design or any other provider. You can add several, also from the same provider.",
                Icons.Outlined.Key, modifier = Modifier.padding(padding).fillMaxSize(),
            )
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(340.dp), state = list, modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(OpdSpacing.lg, OpdSpacing.md, OpdSpacing.lg, OpdSpacing.xxl * 3),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.md), horizontalArrangement = Arrangement.spacedBy(OpdSpacing.md),
            ) {
                items(keys, key = { it.id }) { key ->
                    val month = remember(entries, key.id) { graph.ledger.month(key.id) }
                    KeyCard(key, lists[key.id], usage[key.id] ?: KeyUsageState(), month, onEdit = { onEdit(key.id) }, onEnable = { graph.keys.setEnabled(key.id, it) })
                }
                item(span = { GridItemSpan(maxLineSpan) }) { Quiet("A key that is off keeps its settings, but its models are not offered.", Modifier.padding(OpdSpacing.sm)) }
            }
        }
    }
}

@Composable
private fun KeyCard(key: ApiKey, models: ModelList?, usage: KeyUsageState, month: List<UsageEntry>, onEdit: () -> Unit, onEnable: (Boolean) -> Unit) {
    val context = LocalContext.current
    val messages = LocalMessages.current
    OpdCard {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(
                    modifier = Modifier.weight(1f).clickable(onClickLabel = "Edit", onClick = onEdit)
                        .heightIn(min = OpdSpacing.touchTarget).padding(OpdSpacing.lg),
                ) {
                    Text(key.label, style = MaterialTheme.typography.titleMedium)
                    val count = models?.models?.size ?: 0
                    val facts = listOf(
                        if (key.preset.customAddress) key.baseUrl else key.host, if (key.hint.isEmpty()) "" else "ends in ${key.hint}",
                        if (models?.loading == true) "loading models" else if (count > 0) "$count models" else "",
                    )
                    Quiet(facts.filter { it.isNotEmpty() }.joinToString(" · "))
                    models?.error?.let { Text(it.explain(key.label).title, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                }
                Switch(
                    checked = key.enabled, onCheckedChange = onEnable,
                    modifier = Modifier.padding(end = OpdSpacing.lg).semantics { contentDescription = "Use ${key.label}" },
                )
            }
            if (key.enabled) {
                Column(Modifier.padding(start = OpdSpacing.lg, end = OpdSpacing.lg, bottom = OpdSpacing.md)) {
                    KeyUsageDetails(key, usage, month, LocalDate.now().toString())
                    key.preset.accountUrl?.let { url ->
                        TextButton(onClick = { if (!openInBrowser(context, url)) messages("No browser is installed. The address is $url") }, contentPadding = PaddingValues(0.dp)) {
                            Text("Open the ${key.preset.name} account page")
                        }
                    }
                }
            }
        }
    }
}
