package com.opdcode.ui.keys

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.components.OpdCard
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdcode.data.ApiKey
import com.opdcode.data.ModelList
import com.opdcode.engine.net.explain
import com.opdcode.ui.common.LocalGraph
import com.opdcode.ui.common.OpdBar
import com.opdcode.ui.common.Quiet

@Composable
fun KeysScreen(onBack: () -> Unit, onAdd: () -> Unit, onEdit: (String) -> Unit) {
    val graph = LocalGraph.current
    val keys by graph.keys.keys.collectAsState()
    val lists by graph.models.lists.collectAsState()
    val list = rememberLazyListState()
    Scaffold(
        topBar = { OpdBar("Keys", list.canScrollBackward, onBack) },
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = onAdd, icon = { Icon(Icons.Outlined.Add, contentDescription = "Add a key") }, text = { Text("Add a key") })
        },
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        if (keys.isEmpty()) {
            EmptyState(
                "No keys yet", "Add a key from any provider to start building. You can add several, also from the same provider.",
                Icons.Outlined.Key, modifier = Modifier.padding(padding).fillMaxSize(),
            )
        } else {
            LazyColumn(
                state = list, modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(OpdSpacing.lg, OpdSpacing.md, OpdSpacing.lg, OpdSpacing.xxl * 3),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
            ) {
                items(keys, key = { it.id }) { key ->
                    KeyRow(key, lists[key.id], onEdit = { onEdit(key.id) }, onEnable = { graph.keys.setEnabled(key.id, it) })
                }
                item { Quiet("A key that is off keeps its settings, but its models are not offered.", Modifier.padding(OpdSpacing.sm)) }
            }
        }
    }
}

@Composable
private fun KeyRow(key: ApiKey, models: ModelList?, onEdit: () -> Unit, onEnable: (Boolean) -> Unit) {
    OpdCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(
                modifier = Modifier.weight(1f).clickable(onClickLabel = "Edit", onClick = onEdit)
                    .heightIn(min = OpdSpacing.touchTarget).padding(OpdSpacing.lg),
            ) {
                Text(key.label, style = MaterialTheme.typography.titleSmall)
                Quiet(listOf(if (key.preset.customAddress) key.baseUrl else key.host, if (key.hint.isEmpty()) "" else "ends in ${key.hint}").filter { it.isNotEmpty() }.joinToString(" · "))
                val error = models?.error
                when {
                    models?.loading == true -> Quiet("Loading models")
                    error != null -> Text(error.explain(key.label).title, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    models != null && models.models.isNotEmpty() -> Quiet("${models.models.size} models")
                }
            }
            Switch(
                checked = key.enabled, onCheckedChange = onEnable,
                modifier = Modifier.padding(end = OpdSpacing.lg).semantics { contentDescription = "Use ${key.label}" },
            )
        }
    }
}
