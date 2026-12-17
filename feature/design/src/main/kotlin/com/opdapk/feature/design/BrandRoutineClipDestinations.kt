package com.opdapk.feature.design

import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import androidx.navigation.toRoute

/**
 * Registers every brand, live-artifact, routine and clipping destination. The app graph calls
 * this once so each screen owns its own graph extension while sharing one navigation controller.
 */
fun NavGraphBuilder.brandRoutineClipDestinations(nav: NavHostController) {
    composable<BrandsRoute> {
        BrandsScreen(nav)
    }
    composable<BrandDetailRoute> { entry ->
        BrandDetailScreen(id = entry.toRoute<BrandDetailRoute>().id, nav = nav)
    }
    composable<BrandExtractRoute> {
        BrandExtractScreen(nav)
    }
    composable<LiveArtifactsRoute> { entry ->
        LiveArtifactsScreen(projectId = entry.toRoute<LiveArtifactsRoute>().projectId, nav = nav)
    }
    composable<RoutinesRoute> {
        RoutinesScreen(nav)
    }
    composable<RoutineDetailRoute> { entry ->
        RoutineDetailScreen(id = entry.toRoute<RoutineDetailRoute>().id, nav = nav)
    }
    composable<AutomationTemplateDetailRoute> { entry ->
        AutomationTemplateDetailScreen(
            id = entry.toRoute<AutomationTemplateDetailRoute>().id,
            nav = nav,
        )
    }
    composable<ClipRoute> { entry ->
        val route = entry.toRoute<ClipRoute>()
        ClipScreen(
            url = route.url,
            title = route.title,
            projectId = route.projectId,
            nav = nav,
        )
    }
}
