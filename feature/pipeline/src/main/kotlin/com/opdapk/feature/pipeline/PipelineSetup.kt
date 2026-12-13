package com.opdapk.feature.pipeline

import android.content.Intent
import android.net.Uri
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.components.AssetThumbnail
import com.opdapk.core.designsystem.components.EmptyState
import com.opdapk.core.designsystem.components.SkeletonCardList
import com.opdapk.core.designsystem.theme.OpdSpacing
import com.opdapk.core.model.Asset
import com.opdapk.core.model.AssetKind
import com.opdapk.core.model.Platform
import com.opdapk.core.model.string
import java.net.URI

/**
 * Step 0: choose what to publish and where. The asset row is the gateway's own library, so nothing
 * is invented here; the platform cards show the profile's limits, the disclosure step and every
 * transport with whether it actually works on this host.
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
        if (state.assets.isEmpty()) {
            EmptyState(
                title = "Nothing to publish yet",
                message = "Generate or upload a video in Studio or Library, then come back here.",
                icon = Icons.Outlined.PhotoLibrary,
                actionLabel = "Open Library",
                onAction = onBrowseLibrary,
            )
        } else {
            AssetRow(
                assets = state.assets.filter { it.kind == AssetKind.VIDEO },
                selectedId = state.selection.assetId,
                headers = headers,
                thumbnailUrl = thumbnailUrl,
                onSelect = onSelectAsset,
            )
            val selected = state.asset
            if (selected != null) {
                SelectedAssetCard(selected)
            }
        }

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

            else -> state.platforms.forEach { platform ->
                PlatformCard(
                    platform = platform,
                    selected = platform.id == state.selection.platformId,
                    onSelect = { onSelectPlatform(platform.id) },
                )
            }
        }

        Button(
            onClick = onContinue,
            enabled = state.selection.assetId != null && state.selection.platformId != null,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = OpdSpacing.touchTarget),
        ) {
            Text("Continue to probe")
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
    if (assets.isEmpty()) {
        Text(
            text = "The library holds no video yet. Generate a clip in Studio or upload one in Library.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    // A fixed 148 dp card is sized for one-line file names at 1.0; at font scale 2.0 "good720.mp4"
    // is wider than that and breaks mid-word ("good720.m"/"p4"). Let the card grow with the text,
    // up to the point where two cards still leave a hint of the next one.
    val cardWidth = 148.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.5f)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .semantics { },
        horizontalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
    ) {
        assets.forEach { asset ->
            val selected = asset.id == selectedId
            Column(
                modifier = Modifier
                    .width(cardWidth)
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
                Text(
                    text = asset.name.ifBlank { asset.kind.name.lowercase() },
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (selected) "Selected" else asset.sizeLabel,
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
            Text(asset.name.ifBlank { "Selected asset" }, style = MaterialTheme.typography.titleSmall)
            Text(
                text = listOfNotNull(
                    asset.origin.label,
                    asset.sizeLabel,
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
    val profile = platform.profile
    val limits = platform.limits
    Card(
        onClick = onSelect,
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(
            containerColor = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer,
        ),
        border = if (selected) androidx.compose.foundation.BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = OpdSpacing.touchTarget),
    ) {
        Column(
            modifier = Modifier.padding(OpdSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = platform.name,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                RadioButton(selected = selected, onClick = null)
            }

            val frameNames = platform.profiles
            val facts = buildList {
                limits?.titleMaxChars?.let { add("title ≤ $it chars") }
                limits?.descriptionMaxChars?.let { add("description ≤ $it chars") }
                limits?.tagsMaxChars?.let { add("tags ≤ $it chars") }
                platform.maxDurationSec?.let { add("max ${formatDuration(it)}") }
                platform.maxBytes?.let { add("max ${formatBytes(it)}") }
                if (frameNames.isNotEmpty()) add("frames: ${frameNames.joinToString(", ")}")
                profile?.string("default_frame")?.let { add("default $it") }
            }
            if (facts.isNotEmpty()) {
                Text(
                    text = facts.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            platform.disclosure?.operatorStep?.takeIf { it.isNotBlank() }?.let { step ->
                LabeledLine("Disclosure", step)
            }
            platform.disclosure?.field?.takeIf { it.isNotBlank() }?.let { field ->
                LabeledLine("Disclosure field", field)
            }

            Text("Transports", style = MaterialTheme.typography.labelLarge)
            if (platform.transports.isEmpty()) {
                Text(
                    text = "This gateway reports no upload path for ${platform.name}.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            } else {
                platform.transportRows().forEach { row ->
                    TransportLine(row)
                }
            }
        }
    }
}

@Composable
private fun TransportLine(row: TransportRow) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            imageVector = if (row.available) Icons.Outlined.Movie else Icons.Outlined.CloudOff,
            contentDescription = null,
            tint = if (row.available) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(top = 2.dp, end = OpdSpacing.sm),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = if (row.available) row.label else "${row.label} — not available here",
                style = MaterialTheme.typography.bodyMedium,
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
        modifier = Modifier.semantics { },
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
