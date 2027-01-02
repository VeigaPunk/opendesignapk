@file:OptIn(
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
)

package com.opdapk.feature.studio.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.components.OpdCard
import com.opdapk.core.designsystem.components.SchemaForm
import com.opdapk.core.designsystem.components.connectionText
import com.opdapk.core.designsystem.schema.SchemaFields
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.AmrModel
import com.opdapk.core.model.Asset
import com.opdapk.core.model.Platform
import com.opdapk.core.network.GatewayApi
import com.opdapk.core.voice.ui.VoiceButton
import com.opdapk.feature.studio.state.AudioKind
import com.opdapk.feature.studio.state.GenerationKind
import com.opdapk.feature.studio.state.ModelOption
import com.opdapk.feature.studio.state.PromptHelp
import com.opdapk.feature.studio.state.StudioModels
import com.opdapk.feature.studio.state.StudioPlatforms
import com.opdapk.feature.studio.state.StudioTab
import com.opdapk.feature.studio.state.StudioUiState
import com.opdapk.feature.studio.state.StudioViewModel
import com.opdapk.feature.studio.state.promptLimitOf
import com.opdapk.feature.studio.state.unsupportedFieldsOf
import kotlin.math.roundToInt

/**
 * The generate screen: one flow for images, video and audio, built only from what the catalogue
 * publishes. The prompt comes first, the model is one card that opens the full list, and the send
 * button stays in reach. Every control writes through the view model, so nothing here keeps local
 * form state.
 */
@Composable
fun GenerateTab(state: StudioUiState, viewModel: StudioViewModel, api: GatewayApi?) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        // Landscape, an open keyboard and large text leave too little height for a fixed bar; the
        // button then takes its place at the end of the form.
        val pinned = maxHeight >= PINNED_SUBMIT_MIN_HEIGHT * LocalDensity.current.fontScale.coerceAtLeast(1f)
        Column(modifier = Modifier.fillMaxSize()) {
            GenerateForm(
                state = state,
                viewModel = viewModel,
                api = api,
                submitInForm = !pinned,
                modifier = Modifier.weight(1f),
            )
            if (pinned) {
                Surface(color = MaterialTheme.colorScheme.surface) {
                    Column {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        SubmitSection(
                            state = state,
                            viewModel = viewModel,
                            modifier = Modifier.padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.sm),
                        )
                    }
                }
            }
        }
    }
}

private val PINNED_SUBMIT_MIN_HEIGHT = 420.dp

@Composable
private fun GenerateForm(
    state: StudioUiState,
    viewModel: StudioViewModel,
    api: GatewayApi?,
    submitInForm: Boolean,
    modifier: Modifier = Modifier,
) {
    val kind = state.form.kind
    val model = state.model
    val recent = remember(state.jobs, state.assets) { recentResults(state) }
    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = OpdSpacing.lg, vertical = OpdSpacing.md),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.lg),
    ) {
        if (state.loading) {
            item(key = "loading") {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = "Refreshing the model list" },
                )
            }
        }

        item(key = "kind") {
            KindTiles(selected = kind, onSelect = viewModel::setKind)
        }

        item(key = "prompt") {
            PromptSection(state = state, limit = promptLimitOf(state.form, state.model), viewModel = viewModel)
        }

        if (kind != GenerationKind.AUDIO) {
            item(key = "style") {
                StylePicker(prompt = state.form.prompt, onPrompt = viewModel::setPrompt)
            }
        } else if (model?.let(StudioModels::audioKind) == AudioKind.MUSIC) {
            item(key = "style") {
                MusicStylePicker(prompt = state.form.prompt, onPrompt = viewModel::setPrompt)
            }
        }

        if (kind == GenerationKind.IMAGE && model != null && showsOutputSize(state, model)) {
            item(key = "shape") {
                ShapePicker(
                    model = model,
                    params = state.form.params,
                    withReferences = state.form.referenceIds.isNotEmpty(),
                    notes = state.issues.notes,
                    onChange = viewModel::setParams,
                )
            }
        }

        if (kind != GenerationKind.AUDIO) {
            item(key = "references") {
                ReferencesSection(state = state, viewModel = viewModel, api = api)
            }
        }

        item(key = "model") {
            ModelSection(state = state, onSelect = viewModel::setModel)
        }

        // Platforms and their sizes are a gateway's list; the model's own sizes are under Shape.
        if (!state.standalone) {
            item(key = "platform") {
                PlatformSection(state = state, onSelect = viewModel::setPlatform)
            }
        }

        if (kind == GenerationKind.VIDEO && model != null) {
            item(key = "duration") {
                DurationControl(
                    model = model,
                    platform = state.platform,
                    selectedSeconds = state.form.durationSec,
                    issue = state.shownIssues.duration,
                    onSelect = { seconds -> viewModel.setDuration(seconds) },
                )
            }
        }

        if (kind == GenerationKind.AUDIO && model != null && StudioModels.audioKind(model) == AudioKind.SPEECH) {
            item(key = "voice") {
                VoiceControl(
                    voices = StudioModels.voices(model),
                    selected = state.form.voice,
                    issue = state.shownIssues.voice,
                    onSelect = viewModel::setVoice,
                )
            }
        }

        if (model != null && moreOptions(model).isNotEmpty()) {
            item(key = "parameters") {
                MoreOptionsSection(state = state, model = model, viewModel = viewModel)
            }
        }

        if (submitInForm) {
            item(key = "submit") {
                SubmitSection(state = state, viewModel = viewModel)
            }
        }

        if (recent.isNotEmpty()) {
            item(key = "recent") {
                RecentStrip(
                    results = recent,
                    api = api,
                    onOpen = { jobId ->
                        viewModel.openJob(jobId)
                        viewModel.selectTab(StudioTab.JOBS)
                    },
                )
            }
        }
    }
}

/** The latest files Studio made, each with the job it came from. */
private fun recentResults(state: StudioUiState): List<Pair<String, Asset>> {
    val byId = state.assets.associateBy { it.id }
    return state.studioJobs
        .sortedByDescending { it.createdAt.orEmpty() }
        .flatMap { job -> job.assetIds.mapNotNull { id -> byId[id]?.let { job.id to it } } }
        .distinctBy { (_, asset) -> asset.id }
        .take(RECENT_RESULTS)
}

private const val RECENT_RESULTS = 12

/** The chosen model with everything needed to judge it, and the full list one tap away. */
@Composable
private fun ModelSection(state: StudioUiState, onSelect: (String) -> Unit) {
    val options = state.modelOptions
    val chosenId = state.form.modelId
    // The chosen model is kept on screen even when the catalogue no longer offers it here.
    val chosen = options.firstOrNull { it.model.id == chosenId }
        ?: state.model?.let { ModelOption(it, StudioModels.unavailableReason(it) ?: state.issues.model) }
    var choosing by rememberSaveable { mutableStateOf(false) }

    OpdCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(OpdSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Model",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = chosen?.model?.name ?: chosenId ?: "None chosen",
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
                if (options.any { it.model.id != chosenId }) {
                    TextButton(
                        onClick = { choosing = true },
                        modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                    ) {
                        Text(
                            text = if (chosen == null) "Choose" else "Change",
                            modifier = Modifier.semantics {
                                contentDescription = if (chosen == null) "Choose a model" else "Change the model"
                            },
                        )
                    }
                }
            }
            when {
                chosen != null -> ModelNotes(chosen, state.form.kind)
                chosenId != null -> ModelProblem("The catalogue no longer lists this model. Choose another one.")
                options.isEmpty() -> ModelProblem(
                    connectionText(
                        gateway = "The gateway's catalogue has no model for this kind of media.",
                        standalone = "Your Open Design account has no model for this kind of media.",
                    ),
                )
                else -> state.shownIssues.model?.let { ModelProblem(it) }
            }
        }
    }

    if (choosing) {
        ModelSheet(
            kind = state.form.kind,
            options = options,
            chosenId = chosenId,
            onSelect = { id ->
                if (id != chosenId) onSelect(id)
                choosing = false
            },
            onDismiss = { choosing = false },
        )
    }
}

@Composable
private fun ModelProblem(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
    )
}

/** What a model is good for, what it costs and why it cannot be used, for the card and the list. */
@Composable
private fun ModelNotes(option: ModelOption, kind: GenerationKind) {
    val model = option.model
    val tags = StudioModels.distinctTags(model, kind)
    if (tags.isNotEmpty()) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        ) {
            tags.forEach { tag -> TagChip(text = tag) }
        }
    }
    val notes = StudioModels.useCases(model) + listOfNotNull(model.notes?.takeIf { it.isNotBlank() })
    notes.forEach { note ->
        Text(
            text = note,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    CostLine(estimate = model.estimate)
    option.reason?.let { ModelProblem(it) }
}

@Composable
private fun ModelSheet(
    kind: GenerationKind,
    options: List<ModelOption>,
    chosenId: String?,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup(),
            contentPadding = PaddingValues(
                start = OpdSpacing.lg,
                end = OpdSpacing.lg,
                bottom = OpdSpacing.xl,
            ),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        ) {
            item(key = "title") {
                Text(
                    text = "${kind.label} models",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.semantics { heading() },
                )
            }
            items(options, key = { "model-${it.model.id}" }) { option ->
                ModelRow(
                    option = option,
                    kind = kind,
                    isSelected = option.model.id == chosenId,
                    onSelect = onSelect,
                )
            }
        }
    }
}

@Composable
private fun ModelRow(option: ModelOption, kind: GenerationKind, isSelected: Boolean, onSelect: (String) -> Unit) {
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
            .clip(MaterialTheme.shapes.small)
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
            ModelNotes(option, kind)
        }
    }
}

@Composable
private fun PlatformSection(state: StudioUiState, onSelect: (String?) -> Unit) {
    StudioSection(
        title = "Platform",
        subtitle = when (state.form.kind) {
            GenerationKind.IMAGE -> "Optional. Sets the picture size."
            GenerationKind.VIDEO -> "Optional. Sets the shape and the longest clip."
            GenerationKind.AUDIO -> "Optional. Guides a suggested text."
        },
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
            if (state.form.kind == GenerationKind.VIDEO) VideoTargetRows(platform)
            NoteList(state.issues.notes)
        }
        state.shownIssues.platform?.let { issue ->
            Text(
                text = issue,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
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
    val kind = state.form.kind
    val prompt = state.form.prompt
    val issue = state.shownIssues.prompt
    val counter = counterText(prompt.length, limit)
    // An over-limit message already gives both numbers.
    val support = issue ?: counter

    val name = if (kind == GenerationKind.AUDIO) "Text" else "Prompt"
    val scheme = MaterialTheme.colorScheme

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = scheme.surfaceContainer,
        border = if (issue != null) BorderStroke(1.dp, scheme.error) else null,
    ) {
        Column {
            TextField(
                value = prompt,
                onValueChange = viewModel::setPrompt,
                placeholder = { Text(promptHint(kind, state.model)) },
                trailingIcon = { VoiceButton(prompt, viewModel::setPrompt) },
                minLines = 3,
                isError = issue != null,
                textStyle = MaterialTheme.typography.bodyLarge,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    errorContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    errorIndicatorColor = Color.Transparent,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = name },
            )
            if (support != null) {
                Text(
                    text = support,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (issue != null) scheme.error else scheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = OpdSpacing.lg),
                )
            }
            if (prompt.isBlank()) {
                PromptIdeas(
                    ideas = PromptHelp.ideas(kind, state.model?.let(StudioModels::audioKind)),
                    onPick = viewModel::setPrompt,
                    modifier = Modifier.padding(horizontal = OpdSpacing.lg),
                )
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth().padding(horizontal = OpdSpacing.sm, vertical = OpdSpacing.xs),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                // Drafting text is the gateway's job; the key is only for media.
                if (!state.standalone) DraftButton(state, viewModel::improvePrompt)
                if (prompt.isNotBlank()) {
                    TextButton(
                        onClick = { viewModel.setPrompt("") },
                        modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                    ) { Text("Clear") }
                }
            }
            state.draftNote?.let { note ->
                Text(
                    text = note,
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = OpdSpacing.lg, end = OpdSpacing.lg, bottom = OpdSpacing.md),
                )
            }
        }
    }
}

@Composable
private fun DraftButton(state: StudioUiState, onDraft: () -> Unit) {
    TextButton(
        onClick = onDraft,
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
        } else {
            Icon(Icons.Outlined.AutoAwesome, contentDescription = null, modifier = Modifier.size(OpdSpacing.lg))
        }
        Spacer(Modifier.width(OpdSpacing.sm))
        Text(if (state.form.prompt.isBlank()) "Suggest a prompt" else "Improve prompt")
    }
}

private fun promptHint(kind: GenerationKind, model: AmrModel?): String = when (kind) {
    GenerationKind.IMAGE -> "Describe the picture"
    GenerationKind.VIDEO -> "Describe the clip"
    GenerationKind.AUDIO -> when (model?.let(StudioModels::audioKind)) {
        AudioKind.SPEECH -> "Write what the voice should say"
        AudioKind.MUSIC -> "Describe the music"
        AudioKind.SOUND_EFFECTS -> "Describe the sound"
        null -> "Write the text to generate from"
    }
}

/** The names of the settings that only some people need, in the order of the form. */
private fun moreOptions(model: AmrModel): List<String> {
    val fields = StudioModels.formSchema(model)?.let { SchemaFields.extract(it, StudioModels.formExcluded(model)) }.orEmpty()
    return fields.map { it.title } + listOfNotNull("Seed".takeIf { StudioModels.supportsSeed(model) })
}

/** A chosen platform sets the picture size, so the control would have no effect. */
private fun showsOutputSize(state: StudioUiState, model: AmrModel): Boolean =
    state.form.platformId == null &&
        StudioModels.outputPairs(model, state.form.referenceIds.isNotEmpty()).isNotEmpty()

/**
 * What the model can be told besides the prompt. It stays folded under one row that names what is in
 * it, and opens by itself when a value in it stops the request.
 */
@Composable
private fun MoreOptionsSection(state: StudioUiState, model: AmrModel, viewModel: StudioViewModel) {
    var opened by rememberSaveable(model.id) { mutableStateOf(false) }
    val refused = state.shownIssues.params.isNotEmpty() || state.shownIssues.seed != null
    val open = opened || refused
    val turn by animateFloatAsState(if (open) 180f else 0f, label = "more options")

    OpdCard {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button, enabled = !refused) { opened = !opened }
                    .semantics { stateDescription = if (open) "Open" else "Closed" }
                    .padding(OpdSpacing.lg),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("More options", style = MaterialTheme.typography.titleMedium)
                    if (!open) {
                        Text(
                            text = moreOptions(model).joinToString(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Icon(
                    imageVector = Icons.Outlined.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.rotate(turn),
                )
            }
            AnimatedVisibility(visible = open) {
                Column(
                    modifier = Modifier.padding(start = OpdSpacing.lg, end = OpdSpacing.lg, bottom = OpdSpacing.lg),
                    verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
                ) {
                    StudioModels.formSchema(model)?.let { schema ->
                        SchemaForm(
                            schema = schema,
                            values = state.form.params,
                            onChange = viewModel::setParams,
                            excludedKeys = StudioModels.formExcluded(model),
                            unsupported = if (state.form.kind == GenerationKind.AUDIO) {
                                emptyMap()
                            } else {
                                unsupportedFieldsOf(state.form, model)
                            },
                            showMissing = state.attempted,
                        )
                    }
                    if (StudioModels.supportsSeed(model)) {
                        SeedControl(
                            seedText = state.form.seedText,
                            issue = state.shownIssues.seed,
                            onChange = viewModel::setSeed,
                        )
                    }
                }
            }
        }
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
    val durations = StudioModels.supportedDurations(model, platform).sorted()
    if (durations.isEmpty()) {
        EmptyState(
            title = "No durations published",
            message = "This model publishes no clip length, so none can be set.",
        )
        return
    }

    Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
        if (durations.size > MAX_LENGTH_CHIPS) {
            LengthSlider(durations, selectedSeconds, onSelect)
        } else {
            LengthChips(durations, selectedSeconds, onSelect)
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

/** More lengths than fit in a glance are a scale; its stops are exactly the published lengths. */
private const val MAX_LENGTH_CHIPS = 8

@Composable
private fun LengthChips(durations: List<Int>, selectedSeconds: Int?, onSelect: (Int) -> Unit) {
    GroupTitle("Length")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
        durations.forEach { seconds ->
            FilterChip(
                selected = selectedSeconds == seconds,
                onClick = { onSelect(seconds) },
                label = {
                    Text(
                        text = "$seconds s",
                        modifier = Modifier.semantics { contentDescription = "$seconds seconds" },
                    )
                },
                shape = CircleShape,
            )
        }
    }
}

@Composable
private fun LengthSlider(durations: List<Int>, selectedSeconds: Int?, onSelect: (Int) -> Unit) {
    val index = durations.indexOf(selectedSeconds).coerceAtLeast(0)
    Row(verticalAlignment = Alignment.CenterVertically) {
        GroupTitle("Length", Modifier.weight(1f))
        Text(
            text = selectedSeconds?.let { "$it seconds" } ?: "Not chosen",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary,
        )
    }
    Slider(
        value = index.toFloat(),
        onValueChange = { value ->
            val seconds = durations[value.roundToInt().coerceIn(durations.indices)]
            if (seconds != selectedSeconds) onSelect(seconds)
        },
        valueRange = 0f..durations.lastIndex.toFloat(),
        steps = durations.size - 2,
        // Forty ticks are noise; the number above says where the thumb stands.
        colors = SliderDefaults.colors(
            activeTickColor = Color.Transparent,
            inactiveTickColor = Color.Transparent,
        ),
        modifier = Modifier.semantics {
            contentDescription = "Length"
            stateDescription = selectedSeconds?.let { "$it seconds" } ?: "Not chosen"
        },
    )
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
private fun ReferencesSection(state: StudioUiState, viewModel: StudioViewModel, api: GatewayApi?) {
    val model = state.model
    val ids = state.form.referenceIds
    val max = model?.let(StudioModels::referenceMax)
    val accepts = model == null || StudioModels.acceptsReferences(model)

    Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                GroupTitle("Pictures to follow")
                Text(
                    text = when {
                        !accepts -> "This model does not take reference images."
                        max == 1 -> "Optional. One image from Library."
                        max != null -> "Optional. Up to $max images from Library."
                        else -> "Optional. Images from Library."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (ids.size > 1) {
                TextButton(
                    onClick = viewModel::clearReferences,
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                ) { Text("Clear") }
            }
        }
        if (accepts || ids.isNotEmpty()) {
            ReferenceStrip(
                ids = ids,
                assets = state.assets,
                api = api,
                canAdd = accepts,
                onAdd = { viewModel.setReferencePicker(true) },
                onRemove = viewModel::toggleReference,
            )
        }
        state.shownIssues.references?.let { ModelProblem(it) }
    }
}

@Composable
private fun SubmitSection(
    state: StudioUiState,
    viewModel: StudioViewModel,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
    ) {
        val submitError = state.submitError
        val catalogueError = state.catalogueError.takeIf { state.models.isNotEmpty() }
        val issue = state.shownIssues.first
        if (submitError != null) {
            StudioMessageCard(message = submitError, onDismiss = viewModel::dismissSubmitError)
        } else if (catalogueError != null) {
            StudioMessageCard(message = catalogueError, onRetry = viewModel::refresh)
        }
        if (issue != null) {
            Text(
                text = issue,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        } else {
            BudgetLine(state.budget)
        }
        // The button answers even when something is missing: pressing it says what.
        Button(
            onClick = viewModel::submit,
            enabled = !state.submitting && state.modelOptions.any { it.available },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp),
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
    }
}

private fun submitLabel(kind: GenerationKind): String = when (kind) {
    GenerationKind.IMAGE -> "Generate image"
    GenerationKind.VIDEO -> "Generate video"
    GenerationKind.AUDIO -> "Generate audio"
}
