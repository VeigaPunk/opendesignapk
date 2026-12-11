package com.opdapk.core.designsystem.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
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
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
        brush = shimmerBrush(),
    )
}

/**
 * A stack of card-shaped placeholders for a list that is still loading. The whole stack is one
 * merged accessibility node with a single "Loading" description, so TalkBack does not repeat it
 * per row.
 */
@Composable
fun SkeletonCardList(count: Int, modifier: Modifier = Modifier) {
    val brush = shimmerBrush()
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
                        brush = brush,
                    )
                    ShimmerBlock(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(12.dp)
                            .clip(RoundedCornerShape(6.dp)),
                        brush = brush,
                    )
                    ShimmerBlock(
                        modifier = Modifier
                            .fillMaxWidth(0.8f)
                            .height(12.dp)
                            .clip(RoundedCornerShape(6.dp)),
                        brush = brush,
                    )
                }
            }
        }
    }
}

@Composable
private fun shimmerBrush(): Brush {
    val base = MaterialTheme.colorScheme.surfaceContainerHighest
    val highlight = base.copy(alpha = 0.45f)
    val transition = rememberInfiniteTransition(label = "skeleton")
    val position by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "shimmer-position",
    )
    return Brush.linearGradient(
        colors = listOf(base, highlight, base),
        start = Offset(x = position * 1200f - 400f, y = 0f),
        end = Offset(x = position * 1200f + 400f, y = 0f),
    )
}

@Composable
private fun ShimmerBlock(modifier: Modifier, brush: Brush) {
    Box(modifier = modifier.background(brush))
}
