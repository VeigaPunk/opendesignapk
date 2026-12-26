package com.opdapk.core.designsystem.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.theme.OpdSpacing

/**
 * A single choice in a recessed track that keeps every option inside the screen.
 *
 * Labels are measured first, because three of them at font scale 2.0 can be wider than the card
 * that holds them. The first layout that fits wins: equal shares, then shares in proportion to the
 * labels, and only then equal shares in a smaller style. A longer list keeps its natural widths and
 * scrolls, because that is a list of values rather than a small choice.
 */
@Composable
fun OpdSegmentedChoice(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    track: Color = MaterialTheme.colorScheme.surfaceContainer,
) {
    if (options.isEmpty()) return
    if (options.size > EQUAL_SHARE_LIMIT) {
        ScrollingChoiceRow(
            options = options,
            selectedIndex = selectedIndex,
            onSelect = onSelect,
            modifier = modifier,
            enabled = enabled,
            track = track,
        )
        return
    }
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val density = LocalDensity.current
        val textMeasurer = rememberTextMeasurer()
        val labelStyle = MaterialTheme.typography.labelLarge
        val labelWidths = options.map { label ->
            with(density) {
                textMeasurer.measure(
                    text = label,
                    style = labelStyle,
                    maxLines = 1,
                    softWrap = false,
                ).size.width.toDp()
            }
        }
        val required = labelWidths.map { width ->
            maxOf(SEGMENT_MIN_WIDTH, width + SEGMENT_SIDE_PADDING * 2)
        }
        val layout = chooseSegmentedChoiceLayout(
            requiredWidthsDp = required.map { it.value },
            slotWidthDp = ((maxWidth - TRACK_PADDING * 2) / options.size).value,
            rowWidthDp = (maxWidth - TRACK_PADDING * 2).value,
            spacingDp = SEGMENT_SPACING.value,
        )
        // A label that cannot fit a third of the row even at equal shares gets the compact style
        // (12 sp, still doubled by the font scale) instead of a mid-word break.
        val renderedStyle = if (layout == SegmentedChoiceLayout.Compact) {
            MaterialTheme.typography.labelMedium
        } else {
            labelStyle
        }
        Track(track, Modifier.fillMaxWidth()) {
            options.forEachIndexed { index, label ->
                Segment(
                    label = label,
                    selected = index == selectedIndex,
                    enabled = enabled,
                    style = renderedStyle,
                    sidePadding = if (layout == SegmentedChoiceLayout.Compact) 2.dp else SEGMENT_SIDE_PADDING,
                    maxLines = 2,
                    modifier = Modifier.weight(if (layout == SegmentedChoiceLayout.Intrinsic) required[index].value else 1f),
                ) { onSelect(index) }
            }
        }
    }
}

@Composable
private fun ScrollingChoiceRow(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier,
    enabled: Boolean,
    track: Color,
) {
    Row(modifier = modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
        Track(track, Modifier) {
            options.forEachIndexed { index, label ->
                Segment(
                    label = label,
                    selected = index == selectedIndex,
                    enabled = enabled,
                    style = MaterialTheme.typography.labelLarge,
                    sidePadding = OpdSpacing.lg,
                    maxLines = 1,
                ) { onSelect(index) }
            }
        }
    }
}

/** The recessed track the choices sit in; the chosen one is the raised piece. */
@Composable
private fun Track(color: Color, modifier: Modifier, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier = modifier
            .clip(MaterialTheme.shapes.medium)
            .background(color)
            .padding(TRACK_PADDING)
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(SEGMENT_SPACING),
        content = content,
    )
}

@Composable
private fun Segment(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    style: TextStyle,
    sidePadding: Dp,
    maxLines: Int,
    modifier: Modifier = Modifier,
    onSelect: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val container by animateColorAsState(if (selected) scheme.surfaceBright else scheme.surfaceBright.copy(alpha = 0f), label = "segment")
    val content by animateColorAsState(if (selected) scheme.onSurface else scheme.onSurfaceVariant, label = "segment-label")
    Box(
        modifier = modifier
            .clip(SEGMENT_SHAPE)
            .background(container)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
            .heightIn(min = OpdSpacing.touchTarget)
            .padding(horizontal = sidePadding, vertical = OpdSpacing.xs),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = if (selected) style.copy(fontWeight = FontWeight.SemiBold) else style,
            color = if (enabled) content else content.copy(alpha = 0.5f),
            textAlign = TextAlign.Center,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** How [OpdSegmentedChoice] lays out a short list of choices. */
enum class SegmentedChoiceLayout {
    /** Every label fits an equal share; options divide the row equally. */
    Equal,

    /** Equal shares would cut a label; each option gets a share in proportion to its label. */
    Intrinsic,

    /** Even the intrinsic widths overflow; equal shares without decoration are the last resort. */
    Compact,
}

/**
 * Picks the first layout that keeps every label readable. Kept pure so the rule can be tested
 * without a Compose runtime.
 */
fun chooseSegmentedChoiceLayout(
    requiredWidthsDp: List<Float>,
    slotWidthDp: Float,
    rowWidthDp: Float,
    spacingDp: Float = 2f,
): SegmentedChoiceLayout {
    if (requiredWidthsDp.isEmpty()) return SegmentedChoiceLayout.Equal
    if (requiredWidthsDp.all { it <= slotWidthDp }) return SegmentedChoiceLayout.Equal
    val intrinsic = requiredWidthsDp.sum() + spacingDp * (requiredWidthsDp.size - 1)
    return if (intrinsic <= rowWidthDp) {
        SegmentedChoiceLayout.Intrinsic
    } else {
        SegmentedChoiceLayout.Compact
    }
}

/** More options than this read as a list and scroll instead of sharing the width. */
private const val EQUAL_SHARE_LIMIT = 3

private val SEGMENT_MIN_WIDTH = 48.dp
private val SEGMENT_SIDE_PADDING = 12.dp
private val SEGMENT_SPACING = 2.dp
private val TRACK_PADDING = 4.dp
private val SEGMENT_SHAPE = RoundedCornerShape(12.dp)
