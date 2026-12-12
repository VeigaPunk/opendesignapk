package com.opdapk.feature.design

import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import androidx.navigation.toRoute

/**
 * The template catalogues, one template at a time, every plugin, one plugin's detail and plugin
 * management. A template picker reaches these screens with `pick = true` and hands its choice back
 * through [PickerKeys.TEMPLATE_ID].
 */
internal fun NavGraphBuilder.templatePluginDestinations(nav: NavHostController) {
    composable<TemplatesRoute> { entry ->
        val route = entry.toRoute<TemplatesRoute>()
        TemplatesScreen(pick = route.pick, nav = nav)
    }
    composable<TemplateDetailRoute> { entry ->
        val route = entry.toRoute<TemplateDetailRoute>()
        TemplateDetailScreen(kind = route.kind, id = route.id, pick = route.pick, nav = nav)
    }
    composable<PluginsRoute> {
        PluginsScreen(nav = nav)
    }
    composable<PluginDetailRoute> { entry ->
        val route = entry.toRoute<PluginDetailRoute>()
        PluginDetailScreen(id = route.id, nav = nav)
    }
    composable<PluginManageRoute> {
        PluginManageScreen(nav = nav)
    }
}
