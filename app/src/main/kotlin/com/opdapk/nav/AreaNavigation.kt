package com.opdapk.nav

import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import com.opdapk.core.model.DesignRoute
import com.opdapk.core.model.LibraryRoute
import com.opdapk.core.model.PipelineRoute
import com.opdapk.core.model.ShellArea
import com.opdapk.core.model.StudioRoute

/**
 * Moves between the four areas, each with its own back stack that is kept while another is shown.
 *
 * The start gate leaves the back stack for good once the pairing is known, so popping up to the
 * graph's start destination would match nothing: every tap would open a blank copy of the area on
 * top of the last one. These pop up to the graph itself, which is always there.
 */
internal fun NavDestination.area(): ShellArea? = when {
    hasRoute<StudioRoute>() -> ShellArea.STUDIO
    hasRoute<DesignRoute>() -> ShellArea.DESIGN
    hasRoute<PipelineRoute>() -> ShellArea.PIPELINE
    hasRoute<LibraryRoute>() -> ShellArea.LIBRARY
    else -> null
}

/** Shows [area] as the person left it, keeping the one they leave. */
internal fun NavHostController.navigateToArea(area: ShellArea) {
    if (currentDestination?.area() == area) return
    val route: Any = when (area) {
        ShellArea.STUDIO -> StudioRoute()
        ShellArea.DESIGN -> DesignRoute()
        ShellArea.PIPELINE -> PipelineRoute()
        ShellArea.LIBRARY -> LibraryRoute()
    }
    navigate(route) {
        popUpTo(graph.id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
    // An area can be left through a link into another one ("Send to Pipeline"), which then sits on
    // top of what was kept. The person asked for this area, so drop what does not belong to it.
    while (currentDestination?.area().let { it != null && it != area }) {
        if (!popBackStack()) break
    }
}

/** Replaces everything, including what the areas kept: it belonged to another pairing. */
internal fun NavHostController.startOver(route: Any) {
    clearBackStack<StudioRoute>()
    clearBackStack<DesignRoute>()
    clearBackStack<PipelineRoute>()
    clearBackStack<LibraryRoute>()
    navigate(route) {
        popUpTo(graph.id)
        launchSingleTop = true
    }
}
