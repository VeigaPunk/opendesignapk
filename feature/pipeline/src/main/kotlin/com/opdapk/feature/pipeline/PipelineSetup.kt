package com.opdapk.feature.pipeline

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.components.AssetThumbnail
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.components.FileNameText
import com.opdapk.core.designsystem.components.OpdCard
import com.opdapk.core.designsystem.components.SkeletonCardList
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.Asset
import com.opdapk.core.model.AssetKind
import com.opdapk.core.model.Platform
import java.net.URI

/**
 * Step 0: choose what to publish and where. The asset row is the gateway's own library, so nothing
 * is invented here. A platform is one short row until it is chosen; the chosen one shows its limits,
 * its AI disclosure step and the ways to upload that work on this gateway.
 */
@Composable
internal fun SetupStep(
    state: PipelineUiState,
    headers: Map<String, String>,
    thumbnailUrl: (String) -> String?,
    onSelectAsset: (String) -> Unit,
    onBrowseLibrary: () -> Unit,
    onSelectPlatform: (String) -> Unit,
    onContinue: () -> Unit,
    onRetryPlatforms: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.lg)) {
        SectionTitle("What to publish")
        val videos = state.assets.filter { it.kind == AssetKind.VIDEO }
        if (videos.isEmpty()) {
            EmptyState(
                title = "No video to publish yet",
                message = "Generate a clip in Studio or upload one in Library, then come back here.",
                icon = Icons.Outlined.PhotoLibrary,
                actionLabel = "Open Library",
                onAction = onBrowseLibrary,
            )
        } else {
            AssetRow(
                assets = videos,
                selectedId = state.selection.assetId,
                headers = headers,
                thumbnailUrl = thumbnailUrl,
                onSelect = onSelectAsset,
            )
        }
        state.asset?.let { SelectedAssetCard(it) }

        SectionTitle("Where it goes")
        when {
            state.loadingPlatforms -> SkeletonCardList(count = 3)
            state.platformsError != null -> Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
                Text(
                    text = state.platformsError,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
                OutlinedButton(
                    onClick = onRetryPlatforms,
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                ) {
                    Text("Try again")
                }
            }

            else -> Column(
                modifier = Modifier.selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
            ) {
                state.platforms.forEach { platform ->
                    PlatformCard(
                        platform = platform,
                        selected = platform.id == state.selection.platformId,
                        onSelect = { onSelectPlatform(platform.id) },
                    )
                }
            }
        }

        // The button names what is still missing, so a disabled one is never a riddle.
        val missing = missingChoice(state.selection.assetId, state.platform?.id)
        Button(
            onClick = onContinue,
            enabled = missing == null,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = OpdSpacing.touchTarget),
        ) {
            Text(missing ?: "Continue to probe")
        }
    }
}

@Composable
private fun AssetRow(
    assets: List<Asset>,
    selectedId: String?,
    headers: Map<String, String>,
    thumbnailUrl: (String) -> String?,
    onSelect: (String) -> Unit,
) {
    // The card grows with the font, up to the point where two cards still leave a hint of the next
    // one; a name that is still too long is shortened in the middle, never inside its extension.
    val cardWidth = 148.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.5f)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
    ) {
        assets.forEach { asset ->
            val selected = asset.id == selectedId
            Column(
                modifier = Modifier
                    .width(cardWidth)
                    .clip(MaterialTheme.shapes.small)
                    .selectable(
                        selected = selected,
                        role = Role.RadioButton,
                        onClick = { onSelect(asset.id) },
                    )
                    .padding(OpdSpacing.xs),
                verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
            ) {
                AssetThumbnail(
                    model = thumbnailUrl(asset.id),
                    kind = asset.kind,
                    headers = headers,
                    contentDescription = asset.name,
                    durationLabel = asset.durationLabel,
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f),
                )
                FileNameText(
                    name = asset.name.ifBlank { "Untitled video" },
                    style = MaterialTheme.typography.labelMedium,
                )
                Text(
                    text = if (selected) "Selected" else formatBytes(asset.bytes),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun SelectedAssetCard(asset: Asset) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(OpdSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.xs),
        ) {
            FileNameText(asset.name.ifBlank { "Selected asset" }, style = MaterialTheme.typography.titleSmall)
            Text(
                text = listOfNotNull(
                    asset.origin.label,
                    formatBytes(asset.bytes),
                    asset.durationLabel,
                    asset.width?.let { w -> asset.height?.let { h -> "$w × $h" } },
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (asset.kind != AssetKind.VIDEO) {
                Text(
                    text = "Only a video can be planned, rendered and published. Generate a video clip or upload one, then pick it here.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (asset.requiresDisclosure) {
                Text(
                    text = "AI-generated: the platform's disclosure step must be acknowledged before upload or share.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary,
                )
            }
        }
    }
}

@Composable
private fun PlatformCard(platform: Platform, selected: Boolean, onSelect: () -> Unit) {
    OpdCard(
        onClick = onSelect,
        selected = selected,
        border = if (selected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
        modifier = Modifier.semantics {
            this.selected = selected
            role = Role.RadioButton
        },
    ) {
        Column(
            modifier = Modifier.padding(horizontal = OpdSpacing.lg, vertical = OpdSpacing.md),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(text = platform.name, style = MaterialTheme.typography.titleMedium)
                    if (!selected) {
                        Text(
                            text = platform.uploadSummary(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                RadioButton(selected = selected, onClick = null)
            }
            if (selected) PlatformDetails(platform)
        }
    }
}

/** What the chosen platform asks for: the disclosure step first in weight, never collapsed. */
@Composable
private fun PlatformDetails(platform: Platform) {
    val facts = platform.limitSentences()
    if (facts.isNotEmpty()) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            facts.forEach { fact -> Text(text = fact, style = MaterialTheme.typography.bodySmall) }
        }
    }

    platform.disclosureText()?.let { LabeledLine("AI disclosure", it) }

    val (available, unavailable) = platform.transportRows().partition { it.available }
    Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
        Text("Ways to upload", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (available.isEmpty()) {
            Text(
                text = "This gateway cannot upload to ${platform.name}. The Publish step shows how to hand the file over yourself.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        available.forEach { row -> TransportLine(row) }
        UnavailableTransports(platformId = platform.id, rows = unavailable)
    }
}

@Composable
private fun TransportLine(row: TransportRow) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            imageVector = if (row.available) Icons.Outlined.CloudUpload else Icons.Outlined.CloudOff,
            contentDescription = null,
            tint = if (row.available) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(end = OpdSpacing.sm),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = row.label,
                style = MaterialTheme.typography.bodyMedium,
                color = if (row.available) LocalContentColor.current else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (row.detail.isNotBlank()) {
                Text(
                    text = row.detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            row.docs?.let { docs ->
                ExternalLink(text = "Upload documentation", url = docs)
            }
        }
    }
}

/**
 * The transports that do not work on this gateway: one quiet line that opens into the reasons, so
 * they stay reachable without competing with the ones that work.
 */
@Composable
internal fun UnavailableTransports(platformId: String, rows: List<TransportRow>) {
    if (rows.isEmpty()) return
    var expanded by rememberSaveable(platformId) { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.small)
                .clickable(role = Role.Button) { expanded = !expanded }
                .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }
                .heightIn(min = OpdSpacing.touchTarget),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "${rows.size} not available here",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (expanded) rows.forEach { row -> TransportLine(row) }
    }
}

@Composable
internal fun LabeledLine(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.semantics { heading() },
    )
}

/**
 * The [raw] link when it is an uncredentialed http(s) URL, else null.
 *
 * User info (`https://user:pw@host/`, even the empty `https://@host/`) is refused because the system
 * browser accepts it and the address bar can hide it, so a gateway- or profile-supplied link could
 * pass a login page off as another host. A documentation or uploader link never needs credentials.
 */
internal fun safeExternalUrl(raw: String): String? {
    if (!raw.startsWith("https://") && !raw.startsWith("http://")) return null
    val uri = runCatching { URI(raw) }.getOrNull() ?: return null
    if (uri.host.isNullOrBlank()) return null
    if (uri.userInfo != null) return null
    return raw
}

/** An http(s) link that opens in a browser, never a WebView and never a custom scheme. */
@Composable
internal fun ExternalLink(text: String, url: String) {
    val context = LocalContext.current
    val safe = safeExternalUrl(url) ?: return
    TextButton(
        onClick = {
            runCatching {
                context.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse(safe)).addCategory(Intent.CATEGORY_BROWSABLE),
                )
            }
        },
        modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
    ) {
        Text(text)
    }
}

/** Frame and fit choices for the plan and the render. */
@Composable
internal fun PlanOptions(
    state: PipelineUiState,
    onFrame: (String) -> Unit,
    onFit: (String) -> Unit,
    onClip: (Boolean, String, String) -> Unit,
    onPoster: (Boolean, String) -> Unit,
) {
    val platform = state.platform
    val frames = platform?.profiles.orEmpty()
    Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.md)) {
        if (frames.isNotEmpty()) {
            Text("Frame", style = MaterialTheme.typography.labelLarge)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
            ) {
                frames.forEach { frame ->
                    FilterChip(
                        selected = state.selection.frame == frame,
                        onClick = { onFrame(frame) },
                        label = { Text(frame.replaceFirstChar { it.uppercase() }) },
                        modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                    )
                }
            }
        }
        Text("Fit", style = MaterialTheme.typography.labelLarge)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        ) {
            listOf("contain" to "Letterbox", "cover" to "Fill and crop", "stretch" to "Stretch").forEach { (value, label) ->
                FilterChip(
                    selected = state.selection.fit == value,
                    onClick = { onFit(value) },
                    label = { Text(label) },
                    modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                )
            }
        }
        ClipEditor(state, onClip, onPoster)
    }
}

@Composable
private fun ClipEditor(
    state: PipelineUiState,
    onClip: (Boolean, String, String) -> Unit,
    onPoster: (Boolean, String) -> Unit,
) {
    val selection = state.selection
    Column(verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Clip", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
            FilterChip(
                selected = selection.clipEnabled,
                onClick = { onClip(!selection.clipEnabled, selection.clipStart, selection.clipDuration) },
                label = { Text(if (selection.clipEnabled) "Clipped" else "Whole asset") },
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            )
        }
        if (selection.clipEnabled) {
            Row(horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm)) {
                NumberField(
                    label = "Start (s)",
                    value = selection.clipStart,
                    onChange = { onClip(true, it, selection.clipDuration) },
                    modifier = Modifier.weight(1f),
                )
                NumberField(
                    label = "Duration (s)",
                    value = selection.clipDuration,
                    onChange = { onClip(true, selection.clipStart, it) },
                    modifier = Modifier.weight(1f),
                )
            }
            val clip = selection.clip()
            if (clip == null) {
                Text(
                    text = "A clip needs a start of 0 or more and a duration above 0.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Poster frame", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
            FilterChip(
                selected = selection.posterEnabled,
                onClick = { onPoster(!selection.posterEnabled, selection.posterAt) },
                label = { Text(if (selection.posterEnabled) "Saved" else "None") },
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
            )
        }
        if (selection.posterEnabled) {
            NumberField(
                label = "At (s)",
                value = selection.posterAt,
                onChange = { onPoster(true, it) },
                modifier = Modifier.fillMaxWidth(),
            )
            if (selection.posterAtSeconds() == null) {
                Text(
                    text = "A poster frame needs a time of 0 or more seconds.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
internal fun NumberField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    androidx.compose.material3.OutlinedTextField(
        value = value,
        onValueChange = { text -> onChange(text.filter { it.isDigit() || it == '.' }) },
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
            keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal,
        ),
        modifier = modifier.heightIn(min = OpdSpacing.touchTarget),
    )
}

@Composable
internal fun Spacer8() = Spacer(Modifier.width(OpdSpacing.sm))
