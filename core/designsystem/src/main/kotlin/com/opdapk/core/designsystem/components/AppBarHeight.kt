package com.opdapk.core.designsystem.components

import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * A single-row app bar's height for the user's font scale. Material's default is 64 dp, which holds
 * two lines of the 22 sp title at 1.0 but not at 2.0: two lines are 112 dp there, so the title is
 * drawn over the content below. Scaling the bar with the font keeps the title on its own surface
 * instead of truncating a project or screen name. The scale is held between 1.0 and 2.0, Android's
 * supported range, so the bar's height matches the largest text the system can ask for.
 */
@Composable
fun opdTopBarExpandedHeight(): Dp =
    opdTopBarExpandedHeightDp(LocalDensity.current.fontScale)

/** The rule behind [opdTopBarExpandedHeight], kept separate so it can be tested without Compose. */
fun opdTopBarExpandedHeightDp(fontScale: Float): Dp {
    val scale = fontScale.coerceIn(1f, 2f)
    return TopAppBarDefaults.TopAppBarExpandedHeight * scale
}

/** A title's height allowance still starts from the platform's own bar height, not a copy of it. */
internal val opdDefaultTopBarHeight: Dp = TopAppBarDefaults.TopAppBarExpandedHeight
