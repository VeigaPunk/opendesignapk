package com.opdapk.core.designsystem.components

import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Fades the edge of a scrolling row that has more content beyond it, so a chip cut off at the
 * screen edge reads as "more to the right" instead of as a clipped layout.
 *
 * The fade is drawn over the content with the row's own surface colour, so it follows the theme in
 * light and dark without a second colour token, and it is a fixed width rather than a fixed height,
 * so a doubled font scale only makes the row taller.
 *
 * Put it before `horizontalScroll`/`verticalScroll` in the modifier chain, so it draws over the
 * visible viewport. Placed after the scroll modifier it draws in the scrolled content's coordinates
 * and lands at the far end of the content, out of sight.
 *
 * @param state the scroll state of the row; the fades follow it.
 * @param horizontal true for rows that scroll sideways, false for lists that scroll down.
 * @param color the surface the row sits on, normally `MaterialTheme.colorScheme.surface`.
 * @param width how much of the edge is softened.
 */
fun Modifier.edgeFade(
    state: ScrollableState,
    horizontal: Boolean,
    color: Color,
    width: Dp = 24.dp,
): Modifier = drawWithContent {
    drawContent()
    val extent = if (horizontal) size.width else size.height
    val fade = width.toPx().coerceAtMost(extent / 2f)
    if (fade <= 0f) return@drawWithContent
    val edge = if (horizontal) Size(fade, size.height) else Size(size.width, fade)
    if (state.canScrollBackward) {
        fadeEdge(color, fade, Offset.Zero, edge, leading = true, horizontal = horizontal)
    }
    if (state.canScrollForward) {
        val at = if (horizontal) Offset(size.width - fade, 0f) else Offset(0f, size.height - fade)
        fadeEdge(color, fade, at, edge, leading = false, horizontal = horizontal)
    }
}

private fun ContentDrawScope.fadeEdge(
    color: Color,
    length: Float,
    at: Offset,
    rect: Size,
    leading: Boolean,
    horizontal: Boolean,
) {
    val clear = color.copy(alpha = 0f)
    val colors = if (leading) listOf(color, clear) else listOf(clear, color)
    val brush = if (horizontal) {
        Brush.horizontalGradient(colors, startX = 0f, endX = length)
    } else {
        Brush.verticalGradient(colors, startY = 0f, endY = length)
    }
    withTransform({ translate(at.x, at.y) }) {
        drawRect(brush = brush, size = rect)
    }
}
