package com.opdapk.feature.design

import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import androidx.navigation.toRoute

/**
 * Registers the project detail destination. The live artifacts destination is registered with the
 * rest of the live-artifact screens so it exists exactly once in the app graph; the detail screen
 * still navigates to it.
 */
internal fun NavGraphBuilder.projectDestinations(nav: NavHostController) {
    composable<ProjectDetailRoute> { entry ->
        ProjectDetailScreen(projectId = entry.toRoute<ProjectDetailRoute>().projectId, nav = nav)
    }
    composable<ProjectMediaRoute> { entry ->
        ProjectMediaScreen(projectId = entry.toRoute<ProjectMediaRoute>().projectId, nav = nav)
    }
    composable<ProjectFilesRoute> { entry ->
        ProjectFilesScreen(projectId = entry.toRoute<ProjectFilesRoute>().projectId, nav = nav)
    }
    composable<ConversationDetailRoute> { entry ->
        val route = entry.toRoute<ConversationDetailRoute>()
        ConversationDetailScreen(
            projectId = route.projectId,
            conversationId = route.conversationId,
            nav = nav,
        )
    }
}
