package com.opdapk.feature.design

import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import androidx.navigation.toRoute

/**
 * Registers the catalogue destinations: the menu, the design-system and skill lists (both usable as
 * pickers) and their detail screens.
 */
fun NavGraphBuilder.catalogDestinations(nav: NavHostController) {
    composable<CatalogsRoute> {
        CatalogHomeScreen(nav)
    }
    composable<DesignSystemsRoute> { entry ->
        val route = entry.toRoute<DesignSystemsRoute>()
        DesignSystemsScreen(pick = route.pick, nav = nav)
    }
    composable<DesignSystemDetailRoute> { entry ->
        val route = entry.toRoute<DesignSystemDetailRoute>()
        DesignSystemDetailScreen(id = route.id, pick = route.pick, nav = nav)
    }
    composable<SkillsRoute> { entry ->
        val route = entry.toRoute<SkillsRoute>()
        SkillsScreen(pick = route.pick, nav = nav)
    }
    composable<SkillDetailRoute> { entry ->
        val route = entry.toRoute<SkillDetailRoute>()
        SkillDetailScreen(id = route.id, pick = route.pick, nav = nav)
    }
}
