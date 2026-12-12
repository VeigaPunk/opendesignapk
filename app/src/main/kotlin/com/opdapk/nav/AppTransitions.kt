package com.opdapk.nav

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination.Companion.hasRoute
import com.opdapk.core.model.DesignRoute
import com.opdapk.core.model.LibraryRoute
import com.opdapk.core.model.PipelineRoute
import com.opdapk.core.model.ShellArea
import com.opdapk.core.model.StudioRoute

/**
 * Movement of the app's destinations. The shell frame (top bar, navigation suite) sits outside the
 * host, so only the content changes; the transitions are short, never move content vertically, and
 * keep the direction of travel so a back gesture reads as going back.
 *
 * A destination can override any of these on its own `composable` call; what is set here is the
 * default for everything the shell registers itself. Content is never resized while it is swapped:
 * a size transform would animate the incoming screen's width from the outgoing one's and smear text
 * for the duration.
 */
object AppTransitions {

    private const val AREA_MILLIS = 260
    private const val OVERLAY_MILLIS = 300

    /** Area switches fade: the four areas are peers, so none of them slides in over another. */
    fun areaEnter(): EnterTransition =
        fadeIn(animationSpec = tween(AREA_MILLIS, easing = LinearOutSlowInEasing))

    fun areaExit(): ExitTransition =
        fadeOut(animationSpec = tween(AREA_MILLIS, easing = FastOutLinearInEasing))

    /** Settings, licences, devices and pairing arrive from the right and leave to the right on Back. */
    fun overlayEnter(): EnterTransition =
        slideInHorizontally(animationSpec = tween(OVERLAY_MILLIS, easing = FastOutSlowInEasing)) { it / 4 } +
            fadeIn(animationSpec = tween(OVERLAY_MILLIS, easing = LinearOutSlowInEasing))

    fun overlayExit(): ExitTransition =
        slideOutHorizontally(animationSpec = tween(OVERLAY_MILLIS, easing = FastOutLinearInEasing)) { -it / 6 } +
            fadeOut(animationSpec = tween(OVERLAY_MILLIS, easing = FastOutLinearInEasing))

    fun overlayPopEnter(): EnterTransition =
        slideInHorizontally(animationSpec = tween(OVERLAY_MILLIS, easing = FastOutSlowInEasing)) { -it / 6 } +
            fadeIn(animationSpec = tween(OVERLAY_MILLIS, easing = LinearOutSlowInEasing))

    fun overlayPopExit(): ExitTransition =
        slideOutHorizontally(animationSpec = tween(OVERLAY_MILLIS, easing = FastOutLinearInEasing)) { it / 4 } +
            fadeOut(animationSpec = tween(OVERLAY_MILLIS, easing = FastOutLinearInEasing))

    /** True when the move is between two of the four areas, which fade instead of sliding. */
    fun isAreaSwitch(initial: NavBackStackEntry?, target: NavBackStackEntry?): Boolean {
        val from = initial?.area() ?: return false
        val to = target?.area() ?: return false
        return from != to
    }

    private fun NavBackStackEntry.area(): ShellArea? {
        val destination = destination
        return when {
            destination.hasRoute<StudioRoute>() -> ShellArea.STUDIO
            destination.hasRoute<DesignRoute>() -> ShellArea.DESIGN
            destination.hasRoute<PipelineRoute>() -> ShellArea.PIPELINE
            destination.hasRoute<LibraryRoute>() -> ShellArea.LIBRARY
            else -> null
        }
    }
}
