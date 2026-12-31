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
import com.opdapk.core.connect.ui.rememberToolLicences
import com.opdapk.core.connect.ui.toolLicences
import com.opdapk.core.designsystem.components.OpdCard
import com.opdapk.core.designsystem.components.opdTopBarColors
import com.opdapk.core.designsystem.components.opdTopBarExpandedHeight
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
    val tool = rememberToolLicences()
    var toolOpen by rememberSaveable { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Open-source licences", maxLines = 2) },
                expandedHeight = opdTopBarExpandedHeight(),
                colors = opdTopBarColors(scrolled = listState.canScrollBackward),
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
                    text = "OPD Studio is built on these components. Every one is listed with its licence and " +
                        "version; a row whose Android artifact carries no code says so, and a row that ships " +
                        "as an asset or a resource names the APK entry it lands in.",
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
            item(key = "licence-texts-header") {
                Text(
                    text = "Licence texts",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier
                        .padding(top = OpdSpacing.md, bottom = OpdSpacing.xs)
                        .semantics { heading() },
                )
            }
            item(key = "licence-texts-intro") {
                Text(
                    text = "The full texts the APK carries, byte for byte as the upstream projects ship them.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            items(Licenses.licenceTexts, key = { "text-${it.assetPath}" }) { text ->
                LicenceTextCard(text)
            }
            toolLicences(tool, toolOpen) { toolOpen = !toolOpen }
        }
    }
}

/**
 * One licence text, read from the copy bundled under `assets/licenses/`. The card starts collapsed
 * so the list stays scannable; expanded it shows the whole text, which the list scrolls, so nothing
 * is clipped at any font scale.
 */
@Composable
private fun LicenceTextCard(text: LicenseText) {
    val context = LocalContext.current
    var expanded by rememberSaveable(text.assetPath) { mutableStateOf(false) }
    val body = remember(text.assetPath) {
        runCatching {
            context.assets.open(text.assetPath).bufferedReader().use { it.readText() }
        }.getOrElse { "The bundled text could not be read." }
    }
    OpdCard {
        Column(
            modifier = Modifier.padding(OpdSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        ) {
            Text(
                text = text.title,
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.semantics { heading() },
            )
            TextButton(
                onClick = { expanded = !expanded },
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text(if (expanded) "Hide full text" else "Show full text")
            }
            if (expanded) {
                Text(text = body, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun LicenseRow(entry: LicenseEntry, refused: Boolean, onOpen: () -> Unit) {
    OpdCard {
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
                    entry.shipsIn?.let { path ->
                        Text(
                            text = "Shipped in $path",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (entry.aliasOnly) {
                        Text(
                            text = "Alias module: Gradle uses it for version alignment, no Android code ships from it.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    entry.note?.let { note ->
                        Text(
                            text = note,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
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
