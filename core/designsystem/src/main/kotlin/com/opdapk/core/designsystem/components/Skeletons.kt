package com.opdapk.core.designsystem.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.opdapk.core.designsystem.theme.OpdSpacing

/**
 * One shimmering placeholder line. The node carries a loading state description and merges its
 * children, so a screen reader announces it once instead of reading decorative boxes.
 */
@Composable
fun SkeletonLine(
    modifier: Modifier = Modifier,
    widthFraction: Float = 1f,
    height: Dp = 14.dp,
    shape: Shape = RoundedCornerShape(6.dp),
) {
    ShimmerBlock(
        modifier = modifier
            .fillMaxWidth(widthFraction)
            .height(height)
            .clip(shape)
            .semantics(mergeDescendants = true) { contentDescription = "Loading" },
        position = rememberShimmer(),
    )
}

/**
 * A stack of card-shaped placeholders for a list that is still loading. The whole stack is one
 * merged accessibility node with a single "Loading" description, so TalkBack does not repeat it
 * per row.
 */
@Composable
fun SkeletonCardList(count: Int, modifier: Modifier = Modifier) {
    val shimmer = rememberShimmer()
    Column(
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { contentDescription = "Loading" },
        verticalArrangement = Arrangement.spacedBy(OpdSpacing.md),
    ) {
        repeat(count.coerceAtLeast(0)) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(OpdSpacing.lg),
                    verticalArrangement = Arrangement.spacedBy(OpdSpacing.sm),
                ) {
                    ShimmerBlock(
                        modifier = Modifier
                            .fillMaxWidth(0.55f)
                            .height(18.dp)
                            .clip(RoundedCornerShape(6.dp)),
                        position = shimmer,
                    )
                    ShimmerBlock(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(12.dp)
                            .clip(RoundedCornerShape(6.dp)),
                        position = shimmer,
                    )
                    ShimmerBlock(
                        modifier = Modifier
                            .fillMaxWidth(0.8f)
                            .height(12.dp)
                            .clip(RoundedCornerShape(6.dp)),
                        position = shimmer,
                    )
                }
            }
        }
    }
}

/** Where the highlight is on its way across, 0 to 1. Read it while drawing, never in composition. */
@Composable
private fun rememberShimmer(): State<Float> = rememberInfiniteTransition(label = "skeleton").animateFloat(
    initialValue = 0f,
    targetValue = 1f,
    animationSpec = infiniteRepeatable(
        animation = tween(durationMillis = 1400, easing = LinearEasing),
        repeatMode = RepeatMode.Restart,
    ),
    label = "shimmer-position",
)

/**
 * One placeholder bar. The position is read in the draw phase, so a moving highlight redraws the bar
 * and never recomposes the list it stands in for.
 */
@Composable
private fun ShimmerBlock(modifier: Modifier, position: State<Float>) {
    val base = MaterialTheme.colorScheme.surfaceContainerHighest
    val colors = remember(base) { listOf(base, base.copy(alpha = 0.45f), base) }
    Box(
        modifier = modifier.drawBehind {
            val start = position.value * SHIMMER_TRAVEL - SHIMMER_REACH
            drawRect(
                Brush.linearGradient(
                    colors = colors,
                    start = Offset(x = start, y = 0f),
                    end = Offset(x = start + SHIMMER_REACH * 2, y = 0f),
                ),
            )
        },
    )
}

private const val SHIMMER_TRAVEL = 1200f
private const val SHIMMER_REACH = 400f
