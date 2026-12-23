@file:OptIn(ExperimentalMaterial3Api::class)
package com.opdapk.feature.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Wallpaper
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.components.FileNameText
import com.opdapk.core.designsystem.components.GatewayWaysForward
import com.opdapk.core.designsystem.components.LocalStandaloneMode
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.Asset
import com.opdapk.core.model.AssetKind
import com.opdapk.core.model.ComposeTemplate
import com.opdapk.core.model.Platform

/** The one expandable panel a sheet action can open; the string is what saved state holds. */
private const val PANEL_PROJECT = "project"
private const val PANEL_COVER = "cover"

/** The cover form's fields are capped at the gateway's title limit. */
private const val COVER_FIELD_LIMIT = 100

/** The gateway accepts only these reference formats for a Studio generation. */
private val STUDIO_REFERENCE_MIME_TYPES = setOf("image/png", "image/jpeg", "image/webp")

/**
 * Where an asset goes next: a Studio reference, the media pipeline, a Design project or a compose
 * cover. The first two leave the Library; the last two start a gateway job and close the sheet, so
 * the sheet never claims the work finished. Only one form is open at a time.
 */
@Composable
internal fun AssetActionsSheet(
    vm: LibraryViewModel,
    asset: Asset,
    onDismiss: () -> Unit,
    onUseAsReference: (String) -> Unit,
    onSendToPipeline: (String) -> Unit,
) {
    val projects by vm.projects.collectAsStateWithLifecycle()
    val projectsLoading by vm.projectsLoading.collectAsStateWithLifecycle()
    val projectsError by vm.projectsError.collectAsStateWithLifecycle()
    val platforms by vm.platforms.collectAsStateWithLifecycle()
    val templates by vm.templates.collectAsStateWithLifecycle()
    val catalogLoading by vm.catalogLoading.collectAsStateWithLifecycle()
    val catalogError by vm.catalogError.collectAsStateWithLifecycle()
    val actionBusy by vm.actionBusy.collectAsStateWithLifecycle()

    var panel by rememberSaveable { mutableStateOf<String?>(null) }
    val standalone = LocalStandaloneMode.current

    LaunchedEffect(panel) {
        when (panel) {
            PANEL_PROJECT -> vm.loadProjects()
            PANEL_COVER -> vm.loadPlatforms()
        }
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)),
            contentPadding = PaddingValues(horizontal = OpdSpacing.xl, vertical = OpdSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        ) {
            item {
                Column {
                    FileNameText(
                        name = asset.name.ifBlank { "Untitled asset" },
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.semantics { heading() },
                    )
                    Spacer(Modifier.height(OpdSpacing.xs))
                    Text(
                        text = "${asset.kind.displayName()} · ${formatBytes(asset.bytes)}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            val mime = asset.mime.trim().substringBefore(';').lowercase()
            val referenceSupported = mime in STUDIO_REFERENCE_MIME_TYPES
            item {
                SheetActionRow(
                    icon = Icons.Outlined.AutoAwesome,
                    title = "Use as a Studio reference",
                    description = if (referenceSupported) {
                        "Generate something new with this file as a reference."
                    } else {
                        "Studio references must be PNG, JPEG or WebP images; " +
                            "this file is ${asset.mime.ifBlank { "an unknown type" }}."
                    },
                    enabled = referenceSupported,
                    onClick = {
                        onDismiss()
                        onUseAsReference(asset.id)
                    },
                )
            }

            if (standalone != null) {
                item {
                    Column(
                        modifier = Modifier.padding(OpdSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
                    ) {
                        Text(
                            text = "Pipeline, Design projects and covers need a gateway on a computer.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        GatewayWaysForward(standalone)
                    }
                }
            } else {
                item {
                    SheetActionRow(
                        icon = Icons.Outlined.AccountTree,
                        title = "Send to Pipeline",
                        description = "Probe, plan, render and publish from this file.",
                        enabled = true,
                        onClick = {
                            onDismiss()
                            onSendToPipeline(asset.id)
                        },
                    )
                }

                item {
                    SheetActionRow(
                        icon = Icons.Outlined.FolderOpen,
                        title = "Send to a Design project",
                        description = "Upload this file into a project's files.",
                        enabled = true,
                        expanded = panel == PANEL_PROJECT,
                        onClick = {
                            panel = if (panel == PANEL_PROJECT) null else PANEL_PROJECT
                        },
                    )
                }
                if (panel == PANEL_PROJECT) {
                    item {
                        ProjectsPanel(
                            projects = projects,
                            loading = projectsLoading,
                            error = projectsError,
                            busy = actionBusy,
                            onRetry = vm::loadProjects,
                            onSend = { projectId ->
                                vm.pushOpenAsset(projectId)
                                onDismiss()
                            },
                        )
                    }
                }

                val imageOnly = asset.kind == AssetKind.IMAGE
                item {
                    SheetActionRow(
                        icon = Icons.Outlined.Wallpaper,
                        title = "Make a cover from this image",
                        description = if (imageOnly) {
                            "Compose a platform cover with this image as the background."
                        } else {
                            "Only an image can be a cover background."
                        },
                        enabled = imageOnly,
                        expanded = if (imageOnly) panel == PANEL_COVER else null,
                        onClick = {
                            if (imageOnly) {
                                panel = if (panel == PANEL_COVER) null else PANEL_COVER
                            }
                        },
                    )
                }
                if (imageOnly && panel == PANEL_COVER) {
                    item {
                        CoverPanel(
                            platforms = platforms,
                            templates = templates,
                            loading = catalogLoading,
                            error = catalogError,
                            busy = actionBusy,
                            onRetry = vm::loadPlatforms,
                            onStart = { platformId, title, subtitle, templateId ->
                                vm.composeCover(platformId, title, subtitle, templateId)
                                onDismiss()
                            },
                        )
                    }
                }
            }
        }
    }
}

/**
 * One full-width action. An expandable row carries a chevron and its open state; a disabled row
 * keeps its explanation so the reason is on screen instead of hidden in a disabled tap target.
 */
@Composable
private fun SheetActionRow(
    icon: ImageVector,
    title: String,
    description: String,
    enabled: Boolean,
    onClick: () -> Unit,
    expanded: Boolean? = null,
) {
    val contentColor = if (enabled) {
        MaterialTheme.colorScheme.onSurface
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    }
    val descriptionColor = if (enabled) {
        MaterialTheme.colorScheme.onSurfaceVariant
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {
                if (expanded != null) {
                    stateDescription = if (expanded) "Expanded" else "Collapsed"
                }
            }
            .heightIn(min = OpdSpacing.touchTarget)
            .padding(horizontal = OpdSpacing.sm, vertical = OpdSpacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.md),
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = contentColor)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = contentColor,
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = descriptionColor,
            )
        }
        if (expanded != null) {
            Icon(
                imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                contentDescription = null,
                tint = contentColor,
            )
        }
    }
}

/** The Design-project picker opened under its action row. */
@Composable
private fun ProjectsPanel(
    projects: List<ProjectChoice>,
    loading: Boolean,
    error: String?,
    busy: Boolean,
    onRetry: () -> Unit,
    onSend: (String) -> Unit,
) {
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    val selected = projects.firstOrNull { it.id == selectedId }?.id

    PanelSurface {
        when {
            loading -> LoadingRow(text = "Loading projects")
            error != null -> RetryBlock(error = error, onRetry = onRetry)
            projects.isEmpty() -> EmptyState(
                title = "No projects",
                message = "Create a project in Design first.",
            )
            else -> {
                Column(
                    modifier = Modifier.selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
                ) {
                    Text("Design projects", style = MaterialTheme.typography.titleSmall)
                    projects.forEach { project ->
                        ChoiceRow(
                            label = project.name,
                            selected = project.id == selected,
                            onSelect = { selectedId = project.id },
                        )
                    }
                }
                Text(
                    text = "Sending this starts a job; you can follow it under Jobs.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (busy) {
                    LoadingRow(text = "Sending…", description = "Sending")
                }
                Button(
                    onClick = { selected?.let(onSend) },
                    enabled = selected != null && !busy,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text("Send to project")
                }
            }
        }
    }
}

/** The cover form opened under its action row. */
@Composable
private fun CoverPanel(
    platforms: List<Platform>,
    templates: List<ComposeTemplate>,
    loading: Boolean,
    error: String?,
    busy: Boolean,
    onRetry: () -> Unit,
    onStart: (platformId: String, title: String, subtitle: String?, templateId: String?) -> Unit,
) {
    var platformId by rememberSaveable { mutableStateOf<String?>(null) }
    var title by rememberSaveable { mutableStateOf("") }
    var subtitle by rememberSaveable { mutableStateOf("") }
    var templateId by rememberSaveable { mutableStateOf<String?>(null) }
    val selectedPlatform = platforms.firstOrNull { it.id == platformId }?.id
    // A template that vanished from a reload falls back to Default instead of being submitted.
    val selectedTemplate = templateId?.let { id -> templates.firstOrNull { it.id == id }?.id }

    PanelSurface {
        when {
            loading -> LoadingRow(text = "Loading platforms")
            error != null -> RetryBlock(error = error, onRetry = onRetry)
            platforms.isEmpty() -> EmptyState(
                title = "No platforms",
                message = "The gateway has no platform profiles to compose a cover for.",
            )
            else -> {
                Column(
                    modifier = Modifier.selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
                ) {
                    Text("Platform", style = MaterialTheme.typography.titleSmall)
                    platforms.forEach { platform ->
                        ChoiceRow(
                            label = platform.name.ifBlank { humanLabel(platform.id) },
                            selected = platform.id == selectedPlatform,
                            onSelect = { platformId = platform.id },
                        )
                    }
                }
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it.take(COVER_FIELD_LIMIT) },
                    label = { Text("Title (required)") },
                    singleLine = true,
                    supportingText = { Text("${title.length}/$COVER_FIELD_LIMIT") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = subtitle,
                    onValueChange = { subtitle = it.take(COVER_FIELD_LIMIT) },
                    label = { Text("Subtitle (optional)") },
                    singleLine = true,
                    supportingText = { Text("${subtitle.length}/$COVER_FIELD_LIMIT") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Column(
                    modifier = Modifier.selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
                ) {
                    Text("Template", style = MaterialTheme.typography.titleSmall)
                    ChoiceRow(
                        label = "Default",
                        selected = selectedTemplate == null,
                        onSelect = { templateId = null },
                    )
                    templates.forEach { template ->
                        ChoiceRow(
                            label = template.name.ifBlank { humanLabel(template.id) },
                            selected = selectedTemplate == template.id,
                            onSelect = { templateId = template.id },
                        )
                    }
                }
                Text(
                    text = "Starting a cover creates a job; the finished image appears in the Library.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(
                    onClick = {
                        selectedPlatform?.let { id ->
                            onStart(
                                id,
                                title.trim(),
                                subtitle.trim().ifBlank { null },
                                selectedTemplate,
                            )
                        }
                    },
                    enabled = selectedPlatform != null && title.isNotBlank() && !busy,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text("Start cover")
                }
            }
        }
    }
}

/** A selectable row for a project, platform or template choice. */
@Composable
private fun ChoiceRow(
    label: String,
    selected: Boolean,
    onSelect: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = OpdSpacing.touchTarget)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .padding(vertical = OpdSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(OpdSpacing.sm))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f),
        )
    }
}

/** The low surface every expanded form sits on. */
@Composable
private fun PanelSurface(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
    ) {
        Column(
            modifier = Modifier.padding(OpdSpacing.md),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
            content = content,
        )
    }
}

/** A progress row a screen reader announces as one loading sentence. */
@Composable
private fun LoadingRow(text: String, description: String = text) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = OpdSpacing.touchTarget)
            .semantics(mergeDescendants = true) { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
    ) {
        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
        Text(text = text, style = MaterialTheme.typography.bodyMedium)
    }
}

/** A failed catalog or project read, with the one action that can fix it. */
@Composable
private fun RetryBlock(error: String, onRetry: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
        Text(
            text = error,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
        )
        OutlinedButton(
            onClick = onRetry,
            modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
        ) {
            Text("Try again")
        }
    }
}

/** `Video`, `Document`: the kind as a word, never the wire identifier. */
private fun AssetKind.displayName(): String = when (this) {
    AssetKind.IMAGE -> "Image"
    AssetKind.VIDEO -> "Video"
    AssetKind.AUDIO -> "Audio"
    AssetKind.DOCUMENT -> "Document"
    AssetKind.OTHER -> "Other"
    AssetKind.UNKNOWN -> "Unknown"
}
