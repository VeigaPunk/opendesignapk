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
    previewDestinations(nav)
    projectDestinations(nav)
    runDestinations(nav)
    catalogDestinations(nav)
    templatePluginDestinations(nav)
    brandRoutineClipDestinations(nav)
}
