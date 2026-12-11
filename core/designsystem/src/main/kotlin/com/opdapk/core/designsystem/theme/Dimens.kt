package com.opdapk.core.designsystem.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

/**
 * Spacing scale shared by every surface. Screens compose from multiples of `xs`; nothing hard-codes
 * a margin that is not in this list.
 */
object OpdSpacing {
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 24.dp
    val xxl = 32.dp

    /** Minimum interactive edge, so a row honours the accessibility guidance without forcing a height. */
    val touchTarget = 48.dp
}

/**
 * Corner scale. Paper-like cards use [Shapes.medium]; sheets and large containers use
 * [Shapes.large] and [Shapes.extraLarge]. Every shape is generous enough that a clipped thumbnail
 * or sheet does not read as a stock rectangle.
 */
val OpdShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp),
)
