package com.opdapk.core.designsystem.components

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.theme.OpdSpacing

/**
 * A single-choice segmented row that keeps every choice inside the screen.
 *
 * Material's row lays its children out at their intrinsic width. Three labels at font scale 2.0 can
 * be wider than the card that holds them, so the last option is cut where the row meets the screen
 * edge and cannot be read; forcing equal shares instead cuts a word such as "System" in half when
 * the selected check mark takes part of a narrow segment.
 *
 * This row measures its labels and picks the first layout that fits: equal shares when every label
 * fits its share, otherwise intrinsic widths when the whole row fits, and only then equal shares
 * with the selected check mark and extra padding dropped. A longer list keeps its intrinsic widths
 * and scrolls, because that is a list of values rather than a small choice.
 */
@Composable
fun OpdSegmentedChoice(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    if (options.isEmpty()) return
    if (options.size > EQUAL_SHARE_LIMIT) {
        ScrollingChoiceRow(
            options = options,
            selectedIndex = selectedIndex,
            onSelect = onSelect,
            modifier = modifier,
            enabled = enabled,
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
        val required = labelWidths.mapIndexed { index, width ->
            maxOf(SEGMENT_MIN_WIDTH, width + SEGMENT_SIDE_PADDING * 2 + if (index == selectedIndex) ICON_SPACE else 0.dp)
        }
        val layout = chooseSegmentedChoiceLayout(
            requiredWidthsDp = required.map { it.value },
            slotWidthDp = (maxWidth / options.size).value,
            rowWidthDp = maxWidth.value,
            spacingDp = SEGMENT_SPACING.value,
        )
        // A label that cannot fit a third of the row even at equal shares gets the compact style
        // (12 sp, still doubled by the font scale) instead of a mid-word break.
        val renderedStyle = if (layout == SegmentedChoiceLayout.Compact) {
            MaterialTheme.typography.labelMedium
        } else {
            labelStyle
        }
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            options.forEachIndexed { index, label ->
                val selected = index == selectedIndex
                SegmentedButton(
                    selected = selected,
                    onClick = { onSelect(index) },
                    shape = SegmentedButtonDefaults.itemShape(index = index, count = options.size),
                    enabled = enabled,
                    modifier = (
                        if (layout == SegmentedChoiceLayout.Equal || layout == SegmentedChoiceLayout.Compact) {
                            Modifier.weight(1f)
                        } else {
                            Modifier
                        }
                    ).heightIn(min = OpdSpacing.touchTarget),
                    contentPadding = if (layout == SegmentedChoiceLayout.Compact) {
                        PaddingValues(horizontal = 4.dp, vertical = 8.dp)
                    } else {
                        SegmentedButtonDefaults.ContentPadding
                    },
                    icon = if (layout == SegmentedChoiceLayout.Compact) {
                        {}
                    } else {
                        { SegmentedButtonDefaults.Icon(active = selected) }
                    },
                    label = {
                        Text(
                            text = label,
                            style = renderedStyle,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                )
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
) {
    SingleChoiceSegmentedButtonRow(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
    ) {
        options.forEachIndexed { index, label ->
            SegmentedButton(
                selected = index == selectedIndex,
                onClick = { onSelect(index) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = options.size),
                enabled = enabled,
                modifier = Modifier.heightIn(min = OpdSpacing.touchTarget),
                label = {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelLarge,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                    )
                },
            )
        }
    }
}

/** How [OpdSegmentedChoice] lays out a short list of choices. */
enum class SegmentedChoiceLayout {
    /** Every label fits an equal share; buttons divide the row equally. */
    Equal,

    /** Equal shares would cut a label; each button takes only the width its label needs. */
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
private val ICON_SPACE = 18.dp + 8.dp
