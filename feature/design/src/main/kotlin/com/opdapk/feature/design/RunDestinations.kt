package com.opdapk.feature.design

import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import androidx.navigation.toRoute

/** Destinations for the runs area: the run list, the composer and the live run screen. */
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
            pluginId = route.pluginId,
            nav = nav,
        )
    }
    composable<RunDetailRoute> { entry ->
        val route = entry.toRoute<RunDetailRoute>()
        RunDetailScreen(
            runId = route.runId,
            projectId = route.projectId,
            critique = route.critique,
            nav = nav,
        )
    }
}
