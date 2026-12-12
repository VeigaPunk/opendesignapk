@file:OptIn(
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
)

package com.opdapk.feature.studio.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.components.SchemaForm
import com.opdapk.core.designsystem.schema.SchemaValues
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.AmrModel
import com.opdapk.core.model.Platform
import com.opdapk.core.model.obj
import com.opdapk.core.model.string
import com.opdapk.feature.studio.state.AudioKind
import com.opdapk.feature.studio.state.GenerationKind
import com.opdapk.feature.studio.state.ModelOption
import com.opdapk.feature.studio.state.StudioModels
import com.opdapk.feature.studio.state.StudioPlatforms
import com.opdapk.feature.studio.state.StudioUiState
import com.opdapk.feature.studio.state.StudioViewModel
import com.opdapk.feature.studio.state.promptLimitOf
import com.opdapk.feature.studio.state.unsupportedFieldsOf
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The generate screen: one flow for images, video and audio, built only from what the catalogue
 * publishes. Every control writes through the view model, so nothing here keeps local form state.
 */
@Composable
fun GenerateTab(state: StudioUiState, viewModel: StudioViewModel) {
    val kind = state.form.kind
    val limit = promptLimitOf(state.form, state.model)

    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
    ) {
        if (state.loading) {
            item(key = "loading") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = OpdSpacing.touchTarget)
                        .semantics(mergeDescendants = true) { contentDescription = "Loading" },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(OpdSpacing.md),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(OpdSpacing.xl), strokeWidth = 2.dp)
                    Text(
                        text = "Refreshing the model list.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        item(key = "kind") {
            KindSelector(selected = kind, onSelect = viewModel::setKind)
        }

        item(key = "model") {
            ModelSection(state = state, onSelect = viewModel::setModel)
        }

        item(key = "platform") {
            PlatformSection(state = state, onSelect = viewModel::setPlatform)
        }

        item(key = "prompt") {
            PromptSection(state = state, limit = limit, viewModel = viewModel)
        }

        item(key = "parameters") {
            ParametersSection(state = state, viewModel = viewModel)
        }

        if (kind != GenerationKind.AUDIO) {
            item(key = "references") {
                ReferencesSection(state = state, viewModel = viewModel)
            }
        }

        item(key = "submit") {
            SubmitSection(state = state, viewModel = viewModel)
        }
    }
}

@Composable
private fun KindSelector(selected: GenerationKind, onSelect: (GenerationKind) -> Unit) {
    val kinds = GenerationKind.entries
    SingleChoiceSegmentedButtonRow(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
    ) {
        kinds.forEachIndexed { index, kind ->
            SegmentedButton(
                selected = kind == selected,
                onClick = { onSelect(kind) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = kinds.size),
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                label = { Text(kind.label) },
            )
        }
    }
}

@Composable
private fun ModelSection(state: StudioUiState, onSelect: (String) -> Unit) {
    val options = state.modelOptions
    val chosenId = state.form.modelId
    val chosen = state.model

    StudioSection(title = "Model") {
        if (options.isEmpty()) {
            EmptyState(
                title = "No models for this kind",
                message = "The gateway's catalogue has no model that generates this kind of media.",
            )
        }
        options.forEach { option ->
            ModelRow(
                option = option,
                isSelected = option.model.id == chosenId,
                onSelect = onSelect,
            )
        }
        if (chosen != null && options.none { it.model.id == chosen.id }) {
            // The chosen model is kept on screen even when the catalogue no longer offers it here.
            ModelRow(
                option = ModelOption(
                    model = chosen,
                    reason = StudioModels.unavailableReason(chosen) ?: state.issues.model,
                ),
                isSelected = true,
                onSelect = onSelect,
            )
        } else if (chosen == null && chosenId != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = OpdSpacing.touchTarget),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
            ) {
                Text(text = chosenId, style = MaterialTheme.typography.bodyLarge)
                Text(
                    text = "The catalogue no longer lists this model. Choose another one.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun ModelRow(option: ModelOption, isSelected: Boolean, onSelect: (String) -> Unit) {
    val model = option.model
    Surface(
        shape = MaterialTheme.shapes.small,
        color = if (isSelected) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHighest
        },
        contentColor = if (isSelected) {
            MaterialTheme.colorScheme.onSecondaryContainer
        } else {
            MaterialTheme.colorScheme.onSurface
        },
        modifier = Modifier
            .fillMaxWidth()
            .selectable(
                selected = isSelected,
                enabled = option.available,
                role = Role.RadioButton,
                onClick = { onSelect(model.id) },
            )
            .semantics(mergeDescendants = true) {
                if (isSelected) selected = true
                if (!option.available) {
                    contentDescription = "${model.name}, unavailable. ${option.reason.orEmpty()}"
                }
            }
            .heightIn(min = OpdSpacing.touchTarget),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(OpdSpacing.md),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        ) {
            Text(text = model.name, style = MaterialTheme.typography.titleSmall)
            if (model.roles.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
                    verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
                ) {
                    model.roles.forEach { role -> TagChip(text = role.replace('_', ' ')) }
                }
            }
            model.notes?.takeIf { it.isNotBlank() }?.let { notes ->
                Text(
                    text = notes,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            CostLine(estimate = model.estimate)
            option.reason?.let { reason ->
                Text(
                    text = reason,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun PlatformSection(state: StudioUiState, onSelect: (String?) -> Unit) {
    StudioSection(
        title = "Platform",
        subtitle = "Optional. The platform sets the size, shape and clip length.",
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        ) {
            FilterChip(
                selected = state.form.platformId == null,
                onClick = { onSelect(null) },
                label = { Text("None") },
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            )
            state.platforms.forEach { platform ->
                FilterChip(
                    selected = state.form.platformId == platform.id,
                    onClick = { onSelect(platform.id) },
                    label = { Text(platform.name) },
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                )
            }
        }
        val platform = state.platform
        if (platform != null) {
            when (state.form.kind) {
                GenerationKind.IMAGE -> ImageTargetRows(platform)
                GenerationKind.VIDEO -> VideoTargetRows(platform)
                GenerationKind.AUDIO -> Unit
            }
        }
        state.issues.platform?.let { issue ->
            Text(
                text = issue,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun ImageTargetRows(platform: Platform) {
    val cover = StudioPlatforms.coverTarget(platform) ?: return
    cover.dimensionLabel?.let { InfoRow(label = "Picture size", value = it) }
    cover.formats.takeIf { it.isNotEmpty() }?.let {
        InfoRow(label = "Formats", value = it.joinToString(", "))
    }
}

@Composable
private fun VideoTargetRows(platform: Platform) {
    val clip = StudioPlatforms.clipTarget(platform) ?: return
    clip.aspectLabel?.let { InfoRow(label = "Aspect ratio", value = it) }
    clip.maxSeconds?.let { InfoRow(label = "Longest clip", value = "$it seconds") }
}

@Composable
private fun PromptSection(state: StudioUiState, limit: Int, viewModel: StudioViewModel) {
    val isAudio = state.form.kind == GenerationKind.AUDIO
    val title = if (isAudio) "Text" else "Prompt"
    val overLimit = state.form.prompt.length > limit

    StudioSection(title = title) {
        OutlinedTextField(
            value = state.form.prompt,
            onValueChange = viewModel::setPrompt,
            label = { Text(title) },
            minLines = 4,
            isError = state.issues.prompt != null,
            supportingText = {
                Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
                    Text(
                        text = "${state.form.prompt.length} / $limit",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (overLimit) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                    state.issues.prompt?.let { issue ->
                        Text(
                            text = issue,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(
                onClick = viewModel::improvePrompt,
                enabled = !state.drafting,
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            ) {
                if (state.drafting) {
                    CircularProgressIndicator(
                        modifier = Modifier
                            .size(OpdSpacing.xl)
                            .semantics {
                                contentDescription = "Drafting a prompt"
                                stateDescription = "In progress"
                            },
                        strokeWidth = 2.dp,
                        color = LocalContentColor.current,
                    )
                    Spacer(Modifier.width(OpdSpacing.sm))
                }
                Text("Improve prompt")
            }
        }
        state.draftNote?.let { note ->
            Text(
                text = note,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        NoteList(state.issues.notes)
    }
}

@Composable
private fun ParametersSection(state: StudioUiState, viewModel: StudioViewModel) {
    val model = state.model
    val kind = state.form.kind

    StudioSection(
        title = "Parameters",
        subtitle = "From the model's published request schema.",
    ) {
        if (model != null) {
            when (kind) {
                GenerationKind.IMAGE -> OutputSizeControl(
                    model = model,
                    params = state.form.params,
                    withReferences = state.form.referenceIds.isNotEmpty(),
                    notes = state.issues.notes,
                    onChange = viewModel::setParams,
                )

                GenerationKind.VIDEO -> DurationControl(
                    model = model,
                    platform = state.platform,
                    selectedSeconds = state.form.durationSec,
                    issue = state.issues.duration,
                    onSelect = { seconds -> viewModel.setDuration(seconds) },
                )

                GenerationKind.AUDIO -> if (StudioModels.audioKind(model) == AudioKind.SPEECH) {
                    VoiceControl(
                        voices = StudioModels.voices(model),
                        selected = state.form.voice,
                        issue = state.issues.voice,
                        onSelect = viewModel::setVoice,
                    )
                }
            }
        }
        val schema = model?.let(StudioModels::formSchema)
        when {
            schema == null -> EmptyState(
                title = "No parameters published",
                message = "This model publishes no request schema, so there is nothing to configure.",
            )

            else -> {
                val excluded = StudioModels.formExcluded(model) + when {
                    kind == GenerationKind.IMAGE && state.form.referenceIds.isNotEmpty() -> setOf("size")
                    else -> emptySet()
                }
                SchemaForm(
                    schema = schema,
                    values = state.form.params,
                    onChange = viewModel::setParams,
                    excludedKeys = excluded,
                    unsupported = if (kind == GenerationKind.AUDIO) {
                        emptyMap()
                    } else {
                        unsupportedFieldsOf(state.form, model)
                    },
                )
            }
        }
        if (model != null && StudioModels.supportsSeed(model)) {
            SeedControl(
                seedText = state.form.seedText,
                issue = state.issues.seed,
                onChange = viewModel::setSeed,
            )
        }
    }
}

@Composable
private fun OutputSizeControl(
    model: AmrModel,
    params: JsonObject,
    withReferences: Boolean,
    notes: List<String>,
    onChange: (JsonObject) -> Unit,
) {
    val pairs = StudioModels.outputPairs(model, withReferences)
    if (pairs.isEmpty()) return

    val current = params.obj("output")
    val currentAspect = current?.string("aspect_ratio")
    val currentResolution = current?.string("resolution")
    val selected = pairs.firstOrNull {
        it.aspectRatio == currentAspect && it.resolution == currentResolution
    }
    var expanded by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
        ExposedDropdownMenuBox(
            expanded = expanded,
            onExpandedChange = { expanded = it },
            modifier = Modifier.fillMaxWidth(),
        ) {
            OutlinedTextField(
                value = selected?.label ?: "Not set",
                onValueChange = {},
                readOnly = true,
                label = { Text("Output size") },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                modifier = Modifier
                    .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, true)
                    .fillMaxWidth()
                    .heightIn(min = OpdSpacing.touchTarget),
            )
            ExposedDropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
            ) {
                pairs.forEach { pair ->
                    DropdownMenuItem(
                        text = { Text(pair.label) },
                        onClick = {
                            expanded = false
                            onChange(
                                SchemaValues.setObject(
                                    values = params,
                                    key = "output",
                                    nested = JsonObject(
                                        mapOf(
                                            "aspect_ratio" to JsonPrimitive(pair.aspectRatio),
                                            "resolution" to JsonPrimitive(pair.resolution),
                                        ),
                                    ),
                                ),
                            )
                        },
                        modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                    )
                }
            }
        }
        NoteList(notes)
    }
}

@Composable
private fun DurationControl(
    model: AmrModel,
    platform: Platform?,
    selectedSeconds: Int?,
    issue: String?,
    onSelect: (Int) -> Unit,
) {
    val durations = StudioModels.supportedDurations(model, platform)
    if (durations.isEmpty()) {
        EmptyState(
            title = "No durations published",
            message = "This model publishes no clip length, so the gateway cannot set one.",
        )
        return
    }

    Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
        Text(text = "Clip length", style = MaterialTheme.typography.bodyLarge)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        ) {
            durations.forEach { seconds ->
                FilterChip(
                    selected = selectedSeconds == seconds,
                    onClick = { onSelect(seconds) },
                    label = { Text("$seconds seconds") },
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                )
            }
        }
        issue?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun VoiceControl(
    voices: List<String>,
    selected: String?,
    issue: String?,
    onSelect: (String?) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val enabled = voices.isNotEmpty()

    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { if (enabled) expanded = it },
        modifier = Modifier.fillMaxWidth(),
    ) {
        OutlinedTextField(
            value = selected.orEmpty(),
            onValueChange = {},
            readOnly = true,
            enabled = enabled,
            label = { Text("Voice") },
            isError = issue != null,
            supportingText = {
                Text(
                    text = when {
                        !enabled -> "This model publishes no voices to choose from."
                        issue != null -> issue
                        else -> "The voice the model speaks in."
                    },
                )
            },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled)
                .fillMaxWidth()
                .heightIn(min = OpdSpacing.touchTarget),
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            voices.forEach { voice ->
                DropdownMenuItem(
                    text = { Text(voice) },
                    onClick = {
                        expanded = false
                        onSelect(voice)
                    },
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                )
            }
        }
    }
}

@Composable
private fun SeedControl(seedText: String, issue: String?, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = seedText,
        onValueChange = onChange,
        label = { Text("Seed") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        isError = issue != null,
        supportingText = {
            Text(text = issue ?: "Leave empty to let the provider choose.")
        },
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun ReferencesSection(state: StudioUiState, viewModel: StudioViewModel) {
    val model = state.model

    StudioSection(
        title = "References",
        subtitle = "Images from Library the model should follow.",
    ) {
        if (model != null) {
            val max = StudioModels.referenceMax(model)
            val summary = when {
                !StudioModels.acceptsReferences(model) -> "This model does not take reference images."
                max != null -> "Up to $max image(s)."
                else -> "This model publishes no reference limit."
            }
            Text(
                text = summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        ) {
            Button(
                onClick = { viewModel.setReferencePicker(true) },
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text("Choose images")
            }
            if (state.form.referenceIds.isNotEmpty()) {
                TextButton(
                    onClick = viewModel::clearReferences,
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text("Clear")
                }
            }
        }
        state.form.referenceIds.forEach { assetId ->
            val asset = state.assets.firstOrNull { it.id == assetId }
            val name = when {
                asset == null -> "Missing image"
                asset.name.isBlank() -> "Untitled image"
                else -> asset.name
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = OpdSpacing.touchTarget),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = name,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    onClick = { viewModel.toggleReference(assetId) },
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = "Remove $name",
                    )
                }
            }
        }
        state.issues.references?.let { issue ->
            Text(
                text = issue,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun SubmitSection(state: StudioUiState, viewModel: StudioViewModel) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
    ) {
        BudgetLine(state.budget)
        Button(
            onClick = viewModel::submit,
            enabled = state.canSubmit,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = OpdSpacing.touchTarget),
        ) {
            if (state.submitting) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .size(OpdSpacing.xl)
                        .semantics {
                            contentDescription = "Submitting"
                            stateDescription = "In progress"
                        },
                    strokeWidth = 2.dp,
                    color = LocalContentColor.current,
                )
                Spacer(Modifier.width(OpdSpacing.sm))
            }
            Text(submitLabel(state.form.kind))
        }
        if (!state.issues.isClean) {
            state.issues.first?.let { issue ->
                Text(
                    text = issue,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
        state.submitError?.let { error ->
            StudioMessageCard(message = error, onDismiss = viewModel::dismissSubmitError)
        }
        if (state.models.isNotEmpty()) {
            state.catalogueError?.let { error ->
                StudioMessageCard(message = error, onRetry = viewModel::refresh)
            }
        }
    }
}

private fun submitLabel(kind: GenerationKind): String = when (kind) {
    GenerationKind.IMAGE -> "Generate image"
    GenerationKind.VIDEO -> "Generate video"
    GenerationKind.AUDIO -> "Generate audio"
}
