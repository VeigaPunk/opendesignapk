package com.opdapk.feature.studio.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.components.ArtStyle
import com.opdapk.core.designsystem.components.ArtStyleScene
import com.opdapk.core.designsystem.components.AssetThumbnail
import com.opdapk.core.designsystem.components.edgeFade
import com.opdapk.core.designsystem.schema.SchemaValues
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.designsystem.theme.kindHue
import com.opdapk.core.model.AmrModel
import com.opdapk.core.model.Asset
import com.opdapk.core.model.AssetKind
import com.opdapk.core.model.obj
import com.opdapk.core.model.string
import com.opdapk.core.model.strings
import com.opdapk.core.network.GatewayApi
import com.opdapk.feature.studio.state.GenerationKind
import com.opdapk.feature.studio.state.OutputPair
import com.opdapk.feature.studio.state.PromptHelp
import com.opdapk.feature.studio.state.PromptIdea
import com.opdapk.feature.studio.state.StudioModels
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private val tileShape = RoundedCornerShape(16.dp)

internal val GenerationKind.assetKind: AssetKind
    get() = when (this) {
        GenerationKind.IMAGE -> AssetKind.IMAGE
        GenerationKind.VIDEO -> AssetKind.VIDEO
        GenerationKind.AUDIO -> AssetKind.AUDIO
    }

private val GenerationKind.icon: ImageVector
    get() = when (this) {
        GenerationKind.IMAGE -> Icons.Outlined.Image
        GenerationKind.VIDEO -> Icons.Outlined.Movie
        GenerationKind.AUDIO -> Icons.Outlined.GraphicEq
    }

/** What to make. The chosen kind takes its own colour, the one its files have in Library. */
@Composable
internal fun KindTiles(selected: GenerationKind, onSelect: (GenerationKind) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
    ) {
        GenerationKind.entries.forEach { kind ->
            val chosen = kind == selected
            val hue = kindHue(kind.assetKind)
            val scheme = MaterialTheme.colorScheme
            val container by animateColorAsState(if (chosen) hue.container else scheme.surfaceContainer, label = "kind")
            val content by animateColorAsState(if (chosen) hue.content else scheme.onSurfaceVariant, label = "kind")
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(tileShape)
                    .background(container)
                    .then(if (chosen) Modifier.border(1.5.dp, hue.content, tileShape) else Modifier)
                    .selectable(selected = chosen, role = Role.RadioButton, onClick = { onSelect(kind) })
                    .padding(vertical = OpdSpacing.md),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
            ) {
                Icon(kind.icon, contentDescription = null, tint = content, modifier = Modifier.size(24.dp))
                Text(kind.label, style = MaterialTheme.typography.labelLarge, color = content, maxLines = 1)
            }
        }
    }
}

/** The name of a group of choices that stand on the page without a card around them. */
@Composable
internal fun GroupTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        modifier = modifier.semantics { heading() },
    )
}

/** Prompts to begin with, for the moment when the field is still empty. */
@Composable
internal fun PromptIdeas(ideas: List<PromptIdea>, onPick: (String) -> Unit, modifier: Modifier = Modifier) {
    val scroll = rememberScrollState()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .edgeFade(scroll, horizontal = true, color = MaterialTheme.colorScheme.surfaceContainer)
            .horizontalScroll(scroll),
        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
    ) {
        ideas.forEach { idea ->
            SuggestionChip(
                onClick = { onPick(idea.prompt) },
                label = { Text(idea.label) },
                shape = CircleShape,
                modifier = Modifier.semantics { contentDescription = "Example prompt: ${idea.label}" },
            )
        }
    }
}

/** Styles for a picture or a clip, each shown on the same small scene. Tapping one writes it into the prompt. */
@Composable
internal fun StylePicker(prompt: String, onPrompt: (String) -> Unit) {
    val all = ArtStyle.entries.map { it.words }
    Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
        GroupTitle("Style")
        LazyRow(horizontalArrangement = Arrangement.spacedBy(OpdSpacing.md)) {
            items(ArtStyle.entries, key = { it.name }) { style ->
                val chosen = PromptHelp.has(prompt, style.words)
                Column(
                    modifier = Modifier
                        .width(104.dp)
                        .clip(tileShape)
                        .toggleable(
                            value = chosen,
                            role = Role.Checkbox,
                            onValueChange = { onPrompt(PromptHelp.toggle(prompt, style.words, all - style.words)) },
                        ),
                    verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
                ) {
                    ArtStyleScene(
                        style = style,
                        modifier = Modifier
                            .size(width = 104.dp, height = 78.dp)
                            .clip(tileShape)
                            .then(
                                if (chosen) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, tileShape) else Modifier,
                            ),
                    )
                    Text(
                        text = style.label,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = OpdSpacing.xs, vertical = 2.dp),
                    )
                }
            }
        }
    }
}

/** The same for music, in words. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MusicStylePicker(prompt: String, onPrompt: (String) -> Unit) {
    val all = PromptHelp.musicLooks.map { it.words }
    Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs)) {
        GroupTitle("Style")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
            PromptHelp.musicLooks.forEach { look ->
                FilterChip(
                    selected = PromptHelp.has(prompt, look.words),
                    onClick = { onPrompt(PromptHelp.toggle(prompt, look.words, all - look.words)) },
                    label = { Text(look.label) },
                    shape = CircleShape,
                )
            }
        }
    }
}

/**
 * The published sizes of a model, as the shapes they are. A shape keeps the chosen resolution where
 * the model has it; the resolutions of the chosen shape follow under it when there are several.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ShapePicker(
    model: AmrModel,
    params: JsonObject,
    withReferences: Boolean,
    notes: List<String>,
    onChange: (JsonObject) -> Unit,
) {
    val pairs = StudioModels.outputPairs(model, withReferences)
    if (pairs.isEmpty()) return
    val current = params.obj("output")
    val aspect = current?.string("aspect_ratio")
    val resolution = current?.string("resolution")
    val optional = "output" !in model.generationSchema?.strings("required").orEmpty()

    fun choose(pair: OutputPair) = onChange(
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

    Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
        GroupTitle("Shape")
        LazyRow(
            modifier = Modifier.selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        ) {
            if (optional) {
                item(key = "auto") {
                    ShapeTile("Auto", ratio = null, selected = current == null, description = "Let the model choose the shape") {
                        onChange(SchemaValues.remove(params, "output"))
                    }
                }
            }
            items(pairs.distinctBy { it.aspectRatio }, key = { it.aspectRatio }) { pair ->
                ShapeTile(
                    label = pair.aspectRatio,
                    ratio = pair.ratio,
                    selected = pair.aspectRatio == aspect,
                    description = pair.aspectRatio.replace(":", " by "),
                ) {
                    StudioModels.pairFor(pairs, pair.aspectRatio, resolution)?.let(::choose)
                }
            }
        }
        val resolutions = pairs.filter { it.aspectRatio == aspect }
        if (resolutions.size > 1) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
                resolutions.forEach { pair ->
                    FilterChip(
                        selected = pair.resolution == resolution,
                        onClick = { choose(pair) },
                        label = { Text(pair.resolution) },
                        shape = CircleShape,
                    )
                }
            }
        }
        NoteList(notes)
    }
}

@Composable
private fun ShapeTile(label: String, ratio: Float?, selected: Boolean, description: String, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val content = if (selected) scheme.onSecondaryContainer else scheme.onSurfaceVariant
    Column(
        modifier = Modifier
            .clip(tileShape)
            .background(if (selected) scheme.secondaryContainer else scheme.surfaceContainer)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = description }
            .padding(horizontal = OpdSpacing.md, vertical = OpdSpacing.md),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
    ) {
        Box(modifier = Modifier.size(width = 44.dp, height = 32.dp), contentAlignment = Alignment.Center) {
            val shape = RoundedCornerShape(4.dp)
            // Drawn to fit the box, so that a wide and a tall shape are told apart before the numbers are read.
            val width = if (ratio == null) 30f else minOf(44f, 32f * ratio)
            val height = if (ratio == null) 24f else minOf(32f, 44f / ratio)
            Box(
                Modifier
                    .size(width.dp, height.dp)
                    .border(BorderStroke(2.dp, if (ratio == null) content.copy(alpha = 0.5f) else content), shape),
            )
        }
        Text(label, style = MaterialTheme.typography.labelMedium, color = content, maxLines = 1)
    }
}

/** The pictures the model should follow, as pictures, with a tile to choose more. */
@Composable
internal fun ReferenceStrip(
    ids: List<String>,
    assets: List<Asset>,
    api: GatewayApi?,
    canAdd: Boolean,
    onAdd: () -> Unit,
    onRemove: (String) -> Unit,
) {
    val headers = api?.authHeaders().orEmpty()
    LazyRow(horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
        if (canAdd) {
            item(key = "add") {
                val scheme = MaterialTheme.colorScheme
                Column(
                    modifier = Modifier
                        .size(96.dp)
                        .clip(tileShape)
                        .background(scheme.surfaceContainerHighest)
                        .clickable(role = Role.Button, onClickLabel = "choose images", onClick = onAdd),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs, Alignment.CenterVertically),
                ) {
                    Icon(Icons.Outlined.AddPhotoAlternate, contentDescription = null, tint = scheme.primary, modifier = Modifier.size(26.dp))
                    Text("Choose", style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        items(ids, key = { it }) { id ->
            val name = when (val asset = assets.firstOrNull { it.id == id }) {
                null -> "Missing image"
                else -> asset.name.ifBlank { "Untitled image" }
            }
            Box(modifier = Modifier.size(96.dp)) {
                AssetThumbnail(
                    model = api?.thumbnailUrl(id),
                    kind = AssetKind.IMAGE,
                    headers = headers,
                    contentDescription = name,
                    modifier = Modifier.size(96.dp),
                    cornerRadius = 16.dp,
                )
                IconButton(
                    onClick = { onRemove(id) },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .size(OpdSpacing.touchTarget),
                ) {
                    // The mark needs its own ground: under it can be any picture.
                    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.onSurface) {
                        Icon(Icons.Outlined.Close, contentDescription = "Remove $name", modifier = Modifier.padding(4.dp).size(16.dp))
                    }
                }
            }
        }
    }
}

/** The latest results, newest first, one tap from being opened again. */
@Composable
internal fun RecentStrip(results: List<Pair<String, Asset>>, api: GatewayApi?, onOpen: (jobId: String) -> Unit) {
    val headers = api?.authHeaders().orEmpty()
    Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
        GroupTitle("Made recently")
        LazyRow(horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
            items(results, key = { (_, asset) -> asset.id }) { (jobId, asset) ->
                val pictured = asset.kind == AssetKind.IMAGE || asset.kind == AssetKind.VIDEO
                AssetThumbnail(
                    model = if (pictured) api?.thumbnailUrl(asset.id) else null,
                    kind = asset.kind,
                    headers = headers,
                    contentDescription = asset.name.ifBlank { "Untitled result" },
                    modifier = Modifier
                        .size(112.dp)
                        .clip(tileShape)
                        .clickable(role = Role.Button, onClickLabel = "open", onClick = { onOpen(jobId) }),
                    cornerRadius = 16.dp,
                )
            }
        }
    }
}
