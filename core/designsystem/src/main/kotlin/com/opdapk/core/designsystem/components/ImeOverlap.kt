package com.opdapk.core.designsystem.components

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.offset
import kotlin.math.roundToInt

/** How much of a region the keyboard covers when [spaceBelow] pixels already sit under it. */
fun imeOverlapPx(imeBottom: Int, spaceBelow: Int): Int = (imeBottom - spaceBelow).coerceAtLeast(0)

/**
 * Lifts content above the keyboard by exactly the part the keyboard covers.
 *
 * `imePadding()` measures from the window's bottom edge. Content that ends above a navigation bar
 * would be lifted by the bar's height too, leaving an empty band over the keyboard. The keyboard's
 * inset is consumed here, so a child that asks for it is not lifted twice, and it is read while
 * measuring, so its animation never recomposes the content.
 */
@Composable
fun Modifier.imeOverlapPadding(): Modifier {
    val ime = WindowInsets.ime
    var spaceBelow by remember { mutableIntStateOf(0) }
    return this
        .onGloballyPositioned { coordinates ->
            val rootHeight = coordinates.findRootCoordinates().size.height
            spaceBelow = (rootHeight - coordinates.boundsInRoot().bottom).roundToInt().coerceAtLeast(0)
        }
        .layout { measurable, constraints ->
            val lift = imeOverlapPx(ime.getBottom(this), spaceBelow)
            val placeable = measurable.measure(constraints.offset(vertical = -lift))
            layout(placeable.width, constraints.constrainHeight(placeable.height + lift)) {
                placeable.place(0, 0)
            }
        }
        .consumeWindowInsets(ime)
}
