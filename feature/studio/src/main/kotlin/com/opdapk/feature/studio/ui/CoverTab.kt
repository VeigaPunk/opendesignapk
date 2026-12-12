@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.opdapk.feature.studio.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.components.AssetThumbnail
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.ComposeTemplate
import com.opdapk.core.network.GatewayApi
import com.opdapk.feature.studio.state.StudioPlatforms
import com.opdapk.feature.studio.state.StudioUiState
import com.opdapk.feature.studio.state.StudioViewModel
import com.opdapk.feature.studio.state.coverSubtitleLimit
import com.opdapk.feature.studio.state.coverTitleLimit

/**
 * Composes a cover from a template, a platform, a background image and the two lines of text the
 * renderer draws on it.
 *
 * Everything the screen shows comes from the published catalogue: the template list, the platform
 * chips and the platform's cover size. A value the gateway does not publish stays absent instead of
 * being guessed, and every field problem is said in place, next to the control that caused it.
 */
@Composable
fun CoverTab(state: StudioUiState, viewModel: StudioViewModel, api: GatewayApi?) {
    val cover = state.cover
    val issues = state.coverIssues
    val platform = state.coverPlatform
    val titleLimit = coverTitleLimit(platform)
    val subtitleLimit = coverSubtitleLimit()
    val background = state.assets.firstOrNull { it.id == cover.backgroundAssetId }

    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(
            horizontal = OpdSpacing.lg,
            vertical = OpdSpacing.sm,
        ),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
    ) {
        item(key = "template") {
            StudioSection(
                title = "Template",
                subtitle = "The layout the gateway renders the title with.",
            ) {
                if (state.templates.isEmpty()) {
                    EmptyState(
                        title = "No templates",
                        message = "The gateway publishes no cover template, so a cover cannot be " +
                            "composed.",
                    )
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectableGroup(),
                        verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                    ) {
                        for (template in state.templates) {
                            TemplateRow(
                                template = template,
                                selected = cover.templateId == template.id,
                                onClick = { viewModel.setCoverTemplate(template.id) },
                            )
                        }
                    }
                }
                issues.template?.let { FieldIssue(it) }
            }
        }

        item(key = "platform") {
            StudioSection(title = "Platform") {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
                ) {
                    for (option in state.platforms) {
                        FilterChip(
                            selected = cover.platformId == option.id,
                            onClick = { viewModel.setCoverPlatform(option.id) },
                            label = { Text(option.name) },
                            modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                        )
                    }
                }
                val target = platform?.let(StudioPlatforms::coverTarget)
                if (target != null) {
                    target.dimensionLabel?.let { size -> InfoRow(label = "Cover size", value = size) }
                    if (target.formats.isNotEmpty()) {
                        InfoRow(label = "Formats", value = target.formats.joinToString(", "))
                    }
                }
                issues.platform?.let { FieldIssue(it) }
            }
        }

        item(key = "text") {
            StudioSection(
                title = "Title",
                subtitle = "Shown on the cover. The platform may cap the length.",
            ) {
                OutlinedTextField(
                    value = cover.title,
                    onValueChange = viewModel::setCoverTitle,
                    label = { Text("Title") },
                    minLines = 2,
                    isError = issues.title != null,
                    supportingText = {
                        Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
                            Text(
                                text = "${cover.title.length} / $titleLimit",
                                color = if (cover.title.length > titleLimit) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                            issues.title?.let { problem ->
                                Text(
                                    text = problem,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = cover.subtitle,
                    onValueChange = viewModel::setCoverSubtitle,
                    label = { Text("Subtitle") },
                    minLines = 2,
                    isError = issues.subtitle != null,
                    supportingText = {
                        Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
                            Text(
                                text = "${cover.subtitle.length} / $subtitleLimit",
                                color = if (cover.subtitle.length > subtitleLimit) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                            issues.subtitle?.let { problem ->
                                Text(
                                    text = problem,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        item(key = "background") {
            StudioSection(
                title = "Background",
                subtitle = "An image the gateway already holds.",
            ) {
                when {
                    cover.backgroundAssetId == null -> EmptyState(
                        title = "No background chosen",
                        message = "Pick an image from the library, or generate one in Generate.",
                        actionLabel = "Choose an image",
                        onAction = { viewModel.setBackgroundPicker(true) },
                    )

                    // The issue line below says the chosen background is gone and why submit waits.
                    background == null -> Unit

                    else -> {
                        AssetThumbnail(
                            model = api?.thumbnailUrl(background.id),
                            kind = background.kind,
                            headers = api?.authHeaders().orEmpty(),
                            contentDescription = background.name,
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(16f / 9f),
                        )
                        Text(
                            text = background.name,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            text = background.sizeLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (background.requiresDisclosure) {
                            Text(
                                text = "This background is AI-generated, so the cover is " +
                                    "disclosed as synthetic too.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(
                            onClick = { viewModel.setBackgroundPicker(true) },
                            modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                        ) {
                            Text("Change")
                        }
                    }
                }
                issues.background?.let { FieldIssue(it) }
            }
        }

        item(key = "notes") {
            NoteList(issues.notes)
        }

        item(key = "submit") {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
            ) {
                Button(
                    onClick = viewModel::submitCover,
                    enabled = state.canSubmitCover,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = OpdSpacing.touchTarget),
                ) {
                    if (state.coverSubmitting) {
                        CircularProgressIndicator(
                            modifier = Modifier
                                .size(20.dp)
                                .semantics { contentDescription = "Composing" },
                            color = LocalContentColor.current,
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(OpdSpacing.sm))
                    }
                    Text("Compose cover")
                }
                if (!issues.isClean) {
                    issues.first?.let { FieldIssue(it) }
                }
                state.coverError?.let { message ->
                    StudioMessageCard(
                        message = message,
                        onDismiss = viewModel::dismissCoverError,
                    )
                }
            }
        }
    }
}

/** One template option: a full-width tap target with the layout's name and its description. */
@Composable
private fun TemplateRow(
    template: ComposeTemplate,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.small,
        color = if (selected) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            Color.Transparent
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .selectable(
                    selected = selected,
                    role = Role.RadioButton,
                    onClick = onClick,
                )
                .heightIn(min = OpdSpacing.touchTarget)
                .padding(horizontal = OpdSpacing.md, vertical = OpdSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        ) {
            Text(
                text = template.name,
                style = MaterialTheme.typography.titleMedium,
            )
            template.description?.takeIf { it.isNotBlank() }?.let { description ->
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** A field problem, in the error colour, wrapping instead of clipping at large text sizes. */
@Composable
private fun FieldIssue(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.fillMaxWidth(),
    )
}
