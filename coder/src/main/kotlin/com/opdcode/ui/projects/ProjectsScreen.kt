package com.opdcode.ui.projects

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.components.OpdCard
import com.opdapk.core.designsystem.components.StatusPill
import com.opdapk.core.designsystem.components.StatusTone
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdcode.data.Project
import com.opdcode.engine.agent.ProjectKind
import com.opdcode.run.ActiveRun
import com.opdcode.ui.catalogue.Swatches
import com.opdcode.ui.common.LocalGraph
import com.opdcode.ui.common.OpdBar
import com.opdcode.ui.common.Quiet
import com.opdcode.ui.common.timeAgo
import com.opdcode.ui.usage.UsageStrip

@Composable
fun ProjectsScreen(onOpen: (String) -> Unit, onNew: () -> Unit, onSettings: () -> Unit, onKeys: () -> Unit) {
    val graph = LocalGraph.current
    val projects by graph.projects.projects.collectAsState()
    val active by graph.runs.active.collectAsState()
    val grid = rememberLazyGridState()
    Scaffold(
        topBar = {
            OpdBar("OPD Code", grid.canScrollBackward, onBack = null) {
                IconButton(onClick = onSettings) { Icon(Icons.Outlined.Settings, contentDescription = "Settings and keys") }
            }
        },
        floatingActionButton = {
            if (projects.isNotEmpty()) {
                ExtendedFloatingActionButton(onClick = onNew, icon = { Icon(Icons.Outlined.Add, contentDescription = "New project") }, text = { Text("New project") })
            }
        },
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        if (projects.isEmpty()) {
            Column(Modifier.padding(padding).fillMaxSize()) {
                UsageStrip(onKeys, Modifier.padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm))
                EmptyState(
                    "Nothing built yet", "Describe a website, a script, a game or an app in any language, and a model writes the files while you watch.",
                    Icons.Outlined.Code, "New project", onNew, Modifier.weight(1f).fillMaxWidth(),
                )
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(320.dp), state = grid, modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(OpdSpacing.lg, OpdSpacing.md, OpdSpacing.lg, OpdSpacing.xxl * 3),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm), horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
            ) {
                item(key = "usage", span = { GridItemSpan(maxLineSpan) }) { UsageStrip(onKeys, Modifier.padding(bottom = OpdSpacing.sm)) }
                items(projects, key = { it.id }) { project ->
                    ProjectCard(project, active.firstOrNull { it.projectId == project.id }) { onOpen(project.id) }
                }
            }
        }
    }
}

@Composable
private fun ProjectCard(project: Project, run: ActiveRun?, onOpen: () -> Unit) {
    val catalogue = LocalGraph.current.catalogue
    val system = catalogue.system(project.designSystem)
    OpdCard(onClick = onOpen) {
        Column(Modifier.padding(OpdSpacing.lg), verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
            Text(project.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
                val facts = listOfNotNull(timeAgo(project.updated), "Code".takeIf { project.kind == ProjectKind.CODE }, system?.name, catalogue.template(project.template)?.name)
                Quiet(facts.joinToString(" · "), Modifier.weight(1f))
                if (system != null) Swatches(system.swatches, 16)
            }
            if (run != null) StatusPill(run.doing, if (run.waiting) StatusTone.Success else StatusTone.Active)
        }
    }
}
