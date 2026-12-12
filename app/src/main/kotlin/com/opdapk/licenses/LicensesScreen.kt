package com.opdapk.licenses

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
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.dropUnlessResumed
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.shell.openWebLink

/**
 * Lists every open-source component the APK ships, grouped by family. The list is deliberately
 * search-free: it is short enough to scan, and every row links to the project it comes from.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LicensesScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val onBackClick = dropUnlessResumed { onBack() }
    var refusedEntry by rememberSaveable { mutableStateOf<String?>(null) }
    val grouped = remember { Licenses.entries.groupBy { it.group } }
    val listState = rememberLazyListState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Open-source licences") },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        // The insets are consumed by the list container, before the scrollable content, so no row
        // ever hides under the status, navigation or cutout bars.
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            state = listState,
            contentPadding = PaddingValues(
                start = OpdSpacing.lg,
                end = OpdSpacing.lg,
                top = OpdSpacing.md,
                bottom = OpdSpacing.xxl,
            ),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        ) {
            item(key = "intro") {
                Text(
                    text = "OPD Studio is built on these components. Every one is listed with its licence and version.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            grouped.forEach { (group, entries) ->
                item(key = "group-${group.name}") {
                    Text(
                        text = group.title,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier
                            .padding(top = OpdSpacing.md, bottom = OpdSpacing.xs)
                            .semantics { heading() },
                    )
                }
                items(entries, key = { it.name }) { entry ->
                    LicenseRow(
                        entry = entry,
                        refused = refusedEntry == entry.name,
                        onOpen = {
                            refusedEntry = if (openWebLink(context, entry.url)) null else entry.name
                        },
                    )
                }
            }
            item(key = "bsd-notice") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(OpdSpacing.lg),
                        verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                    ) {
                        Text(
                            text = "BSD-3-Clause notice",
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.semantics { heading() },
                        )
                        Text(
                            text = "${Licenses.protobufEntry.name} · ${Licenses.protobufEntry.version}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(Licenses.protobufNotice, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun LicenseRow(entry: LicenseEntry, refused: Boolean, onOpen: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = OpdSpacing.touchTarget)
                    .padding(
                        start = OpdSpacing.lg,
                        end = OpdSpacing.sm,
                        top = OpdSpacing.sm,
                        bottom = OpdSpacing.sm,
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = OpdSpacing.sm)
                        .semantics(mergeDescendants = true) {},
                ) {
                    Text(text = entry.name, style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = "${entry.license} · ${entry.version}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(
                    onClick = onOpen,
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text("Project page")
                }
            }
            if (refused) {
                Text(
                    text = "Only web links can be opened.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .padding(start = OpdSpacing.lg, end = OpdSpacing.lg, bottom = OpdSpacing.sm)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
    }
}
