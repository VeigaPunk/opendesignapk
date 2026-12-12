package com.opdapk.feature.design

import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import androidx.navigation.toRoute

/**
 * Destinations for the runs area: the run list and the composer. The run detail destination is
 * registered together with its own screen, so this file stays buildable while that screen is added.
 */
internal fun NavGraphBuilder.runDestinations(nav: NavHostController) {
    composable<RunsRoute> { entry ->
        val route = entry.toRoute<RunsRoute>()
        RunsScreen(projectId = route.projectId, initialStatus = route.status, nav = nav)
    }
    composable<RunComposerRoute> { entry ->
        val route = entry.toRoute<RunComposerRoute>()
        RunComposerScreen(
            projectId = route.projectId,
            conversationId = route.conversationId,
            nav = nav,
        )
    }
}
