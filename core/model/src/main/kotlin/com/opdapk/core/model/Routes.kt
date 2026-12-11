package com.opdapk.core.model

import kotlinx.serialization.Serializable

/**
 * Cross-feature destinations. Every feature module navigates with these instead of depending on a
 * sibling module: the destination ids are stable strings so a `NavHost` in `:app` can register them.
 */
object Destinations {
    const val STUDIO = "studio"
    const val DESIGN = "design"
    const val PIPELINE = "pipeline"
    const val LIBRARY = "library"
    const val SETTINGS = "settings"
    const val ONBOARDING = "onboarding"
    const val PAIRING = "pairing"
}

@Serializable
data class StudioRoute(val refAssetId: String? = null)

@Serializable
data class DesignRoute(val projectId: String? = null)

@Serializable
data class PipelineRoute(val assetId: String? = null)

@Serializable
data class LibraryRoute(val assetId: String? = null)

@Serializable
data object SettingsRoute

/**
 * The four top-level areas of the shell, in navigation order. Used by the navigation suite and by
 * deep links so the bar and the graph cannot drift apart.
 */
enum class ShellArea(val destination: String, val label: String) {
    STUDIO(Destinations.STUDIO, "Studio"),
    DESIGN(Destinations.DESIGN, "Design"),
    PIPELINE(Destinations.PIPELINE, "Pipeline"),
    LIBRARY(Destinations.LIBRARY, "Library"),
}
