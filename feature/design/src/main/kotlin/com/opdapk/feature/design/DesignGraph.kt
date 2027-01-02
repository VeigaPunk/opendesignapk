package com.opdapk.feature.design

import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import com.opdapk.core.model.DesignRoute

/**
 * Open Design: the project list, project creation, imports and sandboxed previews, plus every
 * destination the project, run, catalogue and clip screens push onto the same graph.
 */
fun NavGraphBuilder.designGraph(nav: NavHostController) {
    composable<DesignRoute> { entry ->
        ProjectsScreen(nav = nav, projectId = entry.toRoute<DesignRoute>().projectId)
    }
    composable<NewProjectRoute> { entry ->
        NewProjectScreen(nav = nav, initialName = entry.toRoute<NewProjectRoute>().name)
    }
    composable<ImportFolderRoute> {
        ImportFolderScreen(nav = nav)
    }
    chatDestinations(nav)
    previewDestinations(nav)
    projectDestinations(nav)
    runDestinations(nav)
    catalogDestinations(nav)
    templatePluginDestinations(nav)
    brandRoutineClipDestinations(nav)
    composable<OpenDesignRoute> { OpenDesignScreen(nav) }
    composable<IntegrationsRoute> { IntegrationsScreen(nav) }
    composable<MemoryRoute> { MemoryScreen(nav) }
    composable<MemoryDetailRoute> { entry ->
        val route = entry.toRoute<MemoryDetailRoute>()
        MemoryDetailScreen(id = route.id, nav = nav)
    }
    composable<MarketplaceRoute> { MarketplaceScreen(nav) }
}
