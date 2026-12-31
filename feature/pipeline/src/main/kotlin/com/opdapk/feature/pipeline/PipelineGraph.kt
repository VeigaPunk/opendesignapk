package com.opdapk.feature.pipeline

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import com.opdapk.core.data.LocalAppGraph
import com.opdapk.core.designsystem.components.LocalStandaloneMode
import com.opdapk.core.designsystem.components.NeedsGatewayState
import com.opdapk.core.designsystem.components.OpdCard
import com.opdapk.core.designsystem.components.edgeFade
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.LibraryRoute
import com.opdapk.core.model.PipelineRoute
import com.opdapk.core.model.string
import kotlinx.coroutines.launch

/** Platform picker and the publish steps; the disclosure gate is enforced by [PipelineViewModel]. */
fun NavGraphBuilder.pipelineGraph(nav: NavHostController) {
    composable<PipelineRoute> { entry ->
        PipelineScreen(
            assetId = entry.toRoute<PipelineRoute>().assetId,
            onBrowseLibrary = { nav.navigate(LibraryRoute()) { launchSingleTop = true } },
        )
    }
}

@Composable
internal fun PipelineScreen(assetId: String?, onBrowseLibrary: () -> Unit) {
    LocalStandaloneMode.current?.let { mode ->
        NeedsGatewayState(
            title = "Pipeline needs a gateway",
            message = "Checking and rendering for a platform run on a computer. Pair its gateway to use them. " +
                "To publish or share a finished file from this phone, open it in Library.",
            mode = mode,
        )
        return
    }
    val graph = LocalAppGraph.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val model: PipelineViewModel = viewModel(factory = PipelineViewModel.factory(graph))
    val state by model.state.collectAsStateWithLifecycle()
    val api = graph.gateway.api

    LaunchedEffect(assetId) {
        if (assetId != null && state.selection.assetId != assetId) model.selectAsset(assetId)
    }

    // The shell's navigation bar draws over the content, so the list reserves its own bottom inset;
    // without it the last control of a long step sits under the bar and cannot be reached.
    val navigationBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    // A long step leaves the list far down; the next one starts at its own title.
    val listState = rememberLazyListState()
    var shownStep by rememberSaveable { mutableStateOf(state.step) }
    LaunchedEffect(state.step) {
        if (shownStep != state.step) {
            shownStep = state.step
            listState.scrollToItem(0)
        }
    }
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = OpdSpacing.lg,
            end = OpdSpacing.lg,
            top = OpdSpacing.sm,
            bottom = navigationBottom + OpdSpacing.xl,
        ),
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.lg),
    ) {
        item {
            StepTabs(current = state.step, onSelect = model::goTo)
        }
        state.banner?.let { banner ->
            item { MessageRow(banner, Tone.INFO) }
        }
        val missing = missingChoice(
            assetId = state.selection.assetId,
            platformId = state.selection.platformId,
            needsPlatform = state.step.needsPlatform,
        ).takeIf { state.step != PipelineStep.SETUP }
        missing?.let { text ->
            item { MissingChoiceCard(text = "$text first.", onGoToSetup = { model.goTo(PipelineStep.SETUP) }) }
        }
        when (state.step) {
            PipelineStep.SETUP -> item {
                SetupStep(
                    state = state,
                    headers = api?.authHeaders().orEmpty(),
                    thumbnailUrl = { id -> api?.thumbnailUrl(id) },
                    onSelectAsset = model::selectAsset,
                    onBrowseLibrary = onBrowseLibrary,
                    onSelectPlatform = model::selectPlatform,
                    onContinue = { model.goTo(PipelineStep.PROBE) },
                    onRetryPlatforms = model::retryPlatforms,
                )
            }

            PipelineStep.PROBE -> item {
                StepCard(
                    title = "Probe",
                    state = state.probe,
                    outcome = state.probe.job?.takeIf { it.isTerminal }?.let { PipelineResults.probe(it) },
                    actionLabel = if (state.probe.job == null) "Probe the asset" else "Probe again",
                    actionEnabled = state.selection.assetId != null,
                    onAction = model::runProbe,
                    secondaryLabel = "Next: plan",
                    onSecondary = { model.goTo(PipelineStep.PLAN) },
                    extra = {
                        Text(
                            text = "Reads the file's streams and container. Nothing is changed.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                )
            }

            PipelineStep.PLAN -> item {
                StepCard(
                    title = "Plan",
                    state = state.plan,
                    outcome = state.plan.job?.takeIf { it.isTerminal }?.let { PipelineResults.plan(it) },
                    actionLabel = if (state.plan.job == null) "Plan the render" else "Plan again",
                    actionEnabled = state.selection.assetId != null && state.selection.platformId != null,
                    onAction = model::runPlan,
                    secondaryLabel = "Next: render",
                    onSecondary = { model.goTo(PipelineStep.RENDER) },
                    extra = { PlanOptions(state, model::selectFrame, model::selectFit, model::setClip, model::setPoster) },
                )
            }

            PipelineStep.RENDER -> item {
                StepCard(
                    title = "Render",
                    state = state.render,
                    outcome = state.render.job?.takeIf { it.isTerminal }?.let { PipelineResults.render(it) },
                    actionLabel = if (state.render.job == null) "Render" else "Render again",
                    actionEnabled = state.selection.assetId != null && state.selection.platformId != null,
                    onAction = model::runRender,
                    secondaryLabel = "Next: verify",
                    onSecondary = { model.goTo(PipelineStep.VERIFY) },
                    extra = {
                        Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
                            Text(
                                text = "Writes a new asset in the platform's frame. The original is untouched.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            state.renderedAsset?.let { asset ->
                                Text(
                                    text = "Rendered: ${asset.name.ifBlank { asset.id }}",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    },
                )
            }

            PipelineStep.VERIFY -> item {
                StepCard(
                    title = "Verify",
                    state = state.verify,
                    outcome = state.verify.job?.takeIf { it.isTerminal }?.let { PipelineResults.verify(it) },
                    actionLabel = if (state.verify.job == null) "Verify" else "Verify again",
                    actionEnabled = state.selection.assetId != null && state.selection.platformId != null,
                    onAction = model::runVerify,
                    secondaryLabel = "Next: loudness",
                    onSecondary = { model.goTo(PipelineStep.LOUDNESS) },
                    extra = {
                        Text(
                            text = "Checks the asset against the platform's documented limits. A check that is not documented is reported, not guessed.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                )
            }

            PipelineStep.LOUDNESS -> item {
                StepCard(
                    title = "Loudness",
                    state = state.loudness,
                    outcome = state.loudness.job?.takeIf { it.isTerminal }?.let { PipelineResults.loudness(it) },
                    actionLabel = if (state.loudness.job == null) "Measure loudness" else "Measure again",
                    actionEnabled = state.selection.assetId != null,
                    onAction = model::runLoudness,
                    secondaryLabel = "Next: metadata",
                    onSecondary = { model.goTo(PipelineStep.METADATA) },
                    extra = {
                        Text(
                            text = "Measurement only. No platform loudness target is asserted and nothing is normalised.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                )
            }

            PipelineStep.METADATA -> item {
                MetadataStep(state = state, model = model)
            }

            // Without a file and a platform there is nothing here but the card above.
            PipelineStep.PUBLISH -> if (missing == null) item {
                PublishStep(
                    state = state,
                    onSurface = model::selectSurface,
                    onPrivacy = model::selectPrivacy,
                    onDryRun = { model.runUpload(execute = false) },
                    onExecute = { model.runUpload(execute = true) },
                    onShare = {
                        scope.launch { model.share { gateway -> AndroidShareGateway(context, gateway) } }
                    },
                    onAcknowledge = model::acknowledgeDisclosure,
                    onDismissDisclosure = model::dismissDisclosure,
                )
            }
        }
    }
}

/** A step opened before its choices were made: it says what is missing and leads there. */
@Composable
private fun MissingChoiceCard(text: String, onGoToSetup: () -> Unit) {
    OpdCard {
        Column(
            modifier = Modifier.padding(OpdSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
        ) {
            MessageRow(text, Tone.INFO)
            Button(
                onClick = onGoToSetup,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = OpdSpacing.touchTarget),
            ) {
                Text("Go to Set up")
            }
        }
    }
}

@Composable
private fun StepTabs(current: PipelineStep, onSelect: (PipelineStep) -> Unit) {
    val tabsScroll = rememberScrollState()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .edgeFade(state = tabsScroll, horizontal = true, color = MaterialTheme.colorScheme.surface)
            .horizontalScroll(tabsScroll),
        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
    ) {
        PipelineStep.entries.forEach { step ->
            // "Next" moves the selection past the edge of a narrow phone; bring the chip along.
            val intoView = remember { BringIntoViewRequester() }
            if (step == current) {
                LaunchedEffect(Unit) { intoView.bringIntoView() }
            }
            FilterChip(
                selected = step == current,
                onClick = { onSelect(step) },
                label = { Text(step.short) },
                modifier = Modifier
                    .bringIntoViewRequester(intoView)
                    .heightIn(min = OpdSpacing.touchTarget),
            )
        }
    }
}

@Composable
private fun MetadataStep(state: PipelineUiState, model: PipelineViewModel) {
    val selection = state.selection
    val limits = state.limits
    Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.lg)) {
        StepCard(
            title = "Metadata",
            state = state.metadata,
            outcome = state.metadata.job?.takeIf { it.isTerminal }?.let { PipelineResults.metadata(it) },
            actionLabel = if (state.metadata.job == null) "Write metadata" else "Write again",
            actionEnabled = selection.title.isNotBlank() && state.selection.platformId != null,
            onAction = model::runMetadata,
            secondaryLabel = "Next: upload and share",
            onSecondary = { model.goTo(PipelineStep.PUBLISH) },
            extra = {
                MetadataEditor(state = state, limits = limits, model = model)
            },
        )
    }
}

@Composable
private fun MetadataEditor(state: PipelineUiState, limits: MetadataLimits, model: PipelineViewModel) {
    val selection = state.selection
    val titleLimit = limitState(selection.title, limits.titleMaxChars)
    val descriptionLimit = limitState(selection.description, limits.descriptionMaxChars)
    val tagsLimit = tagsLimitState(selection.tagList(), limits.tagsMaxChars)
    Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.md)) {
        MetadataField(
            label = "Title",
            value = selection.title,
            onChange = model::setTitle,
            limit = titleLimit,
            singleLine = true,
        )
        MetadataField(
            label = "Description",
            value = selection.description,
            onChange = model::setDescription,
            limit = descriptionLimit,
            singleLine = false,
        )
        MetadataField(
            label = "Tags (comma separated)",
            value = selection.tags,
            onChange = model::setTags,
            limit = tagsLimit,
            singleLine = true,
        )
        MetadataField(
            label = "Chapters (one per line: 00:00 Intro)",
            value = selection.chapters,
            onChange = model::setChapters,
            limit = null,
            singleLine = false,
        )
        Text(
            text = "Chapters are optional. The first must start at 00:00 and each one must be later than the one before.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
            shape = MaterialTheme.shapes.small,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(OpdSpacing.md),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
            ) {
                Text("Draft with AI", style = MaterialTheme.typography.titleSmall)
                androidx.compose.material3.OutlinedTextField(
                    value = selection.draftNotes,
                    onValueChange = model::setDraftNotes,
                    label = { Text("Notes for the draft (optional)") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = OpdSpacing.touchTarget),
                )
                if (state.draft.running) {
                    MessageRow("Drafting with the text model…", Tone.INFO)
                }
                Button(
                    onClick = model::draftMetadata,
                    enabled = !state.draft.running,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = OpdSpacing.touchTarget)
                        .semantics {
                            contentDescription = if (state.draft.running) {
                                "Drafting with the text model"
                            } else {
                                "Draft the title, description and tags with the text model"
                            }
                        },
                ) {
                    Text(if (state.draft.running) "Drafting…" else "Draft with AI")
                }
                state.draft.error?.let { MessageRow(it, Tone.ERROR) }
                state.draft.response?.let { response ->
                    MessageRow("Drafted with ${response.model}. Edit anything before writing.", Tone.OK)
                    response.fields?.trimmed?.takeIf { it.isNotEmpty() }?.let { trimmed ->
                        val names = trimmed.mapNotNull { it.string("field") }
                            .map(PipelineResults::nameInWords)
                        MessageRow(
                            text = "The gateway trimmed ${plural(trimmed.size, "field")} to the platform limit" +
                                if (names.isEmpty()) "." else ": ${names.joinToString(", ")}.",
                            tone = Tone.INFO,
                        )
                    }
                }
                Text(
                    text = "Lineage declared with this document: " +
                        listOfNotNull(state.renderedAsset?.id, state.selection.assetId).distinct()
                            .joinToString(", ").ifBlank { "none" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun MetadataField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    limit: LimitState?,
    singleLine: Boolean,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        androidx.compose.material3.OutlinedTextField(
            value = value,
            onValueChange = onChange,
            label = { Text(label) },
            singleLine = singleLine,
            minLines = if (singleLine) 1 else 3,
            isError = limit?.over == true,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = OpdSpacing.touchTarget),
        )
        limit?.let {
            Text(
                text = it.label,
                style = MaterialTheme.typography.bodySmall,
                color = if (it.over) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
