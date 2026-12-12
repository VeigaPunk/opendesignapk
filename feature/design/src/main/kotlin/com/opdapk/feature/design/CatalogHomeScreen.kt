package com.opdapk.feature.design

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.heading
import androidx.navigation.NavHostController
import com.opdapk.core.designsystem.theme.OpdSpacing

/**
 * The way into every catalogue the gateway offers. Six destinations, each one line of description,
 * so the menu opens instantly instead of loading six catalogues no one has asked for yet.
 */
@Composable
internal fun CatalogHomeScreen(nav: NavHostController) {
    val entries = remember(nav) {
        listOf(
            CatalogEntry(
                title = "Design systems",
                description = "Colours, type and surfaces a project can follow.",
                open = { nav.navigate(DesignSystemsRoute()) },
            ),
            CatalogEntry(
                title = "Skills",
                description = "Working methods the assistant follows while it designs.",
                open = { nav.navigate(SkillsRoute()) },
            ),
            CatalogEntry(
                title = "Templates",
                description = "Starting points for a design task or for a prompt.",
                open = { nav.navigate(TemplatesRoute()) },
            ),
            CatalogEntry(
                title = "Plugins",
                description = "Extra tools a project can use, installed on the gateway.",
                open = { nav.navigate(PluginsRoute) },
            ),
            CatalogEntry(
                title = "Brands",
                description = "Colours, type and marks captured from a brand.",
                open = { nav.navigate(BrandsRoute) },
            ),
            CatalogEntry(
                title = "Routines",
                description = "Saved jobs you can run again whenever you need them.",
                open = { nav.navigate(RoutinesRoute) },
            ),
        )
    }
    DesignScaffold(
        title = "Catalogs",
        onBack = { nav.popBackStack() },
    ) { modifier ->
        val bottomBar = rememberBottomBarPadding()
        LazyColumn(
            modifier = modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = OpdSpacing.lg,
                end = OpdSpacing.lg,
                top = OpdSpacing.sm,
                bottom = OpdSpacing.sm + bottomBar,
            ),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        ) {
            item {
                Text(
                    text = "Everything the gateway offers to shape a project.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = OpdSpacing.xs),
                )
            }
            items(entries, key = { it.title }) { entry ->
                CatalogEntryCard(entry)
            }
        }
    }
}

private class CatalogEntry(
    val title: String,
    val description: String,
    val open: () -> Unit,
)

@Composable
private fun CatalogEntryCard(entry: CatalogEntry) {
    Card(onClick = entry.open, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(OpdSpacing.lg),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(OpdSpacing.md),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
            ) {
                Text(
                    text = entry.title,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = entry.description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.ArrowForward,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
