package com.opdapk.feature.design

/**
 * Which export formats a project can deliver, and why the others cannot.
 *
 * `/v1/status.openDesign.renderer` decides it: a headless daemon delivers HTML, ZIP and an
 * already-rendered MP4 file, while PDF, PPTX and image need the desktop screenshot renderer and
 * answer `not_configured` without it. An MP4 export never renders video; with no MP4 file in the
 * project there is nothing to deliver.
 */
internal enum class ExportAvailability {
    AVAILABLE,
    NEEDS_DESKTOP_RENDERER,
    NO_RENDERER,
    NO_MP4_FILE,
}

internal data class ExportOption(
    val format: String,
    val label: String,
    val availability: ExportAvailability,
    val reason: String?,
) {
    val isAvailable: Boolean get() = availability == ExportAvailability.AVAILABLE
}

private val LABELS = mapOf(
    "html" to "HTML page",
    "zip" to "ZIP archive",
    "mp4" to "MP4 video",
    "pdf" to "PDF document",
    "pptx" to "PowerPoint deck",
    "image" to "Image",
)

/**
 * The export sheet's rows, in a fixed order, for a renderer and a project's MP4 files.
 *
 * [renderer] is `desktop`, `headless` or `none` (or null when the status has not loaded); an
 * unknown value is treated as no renderer, never as a permission.
 */
internal fun exportOptions(renderer: String?, mp4Files: List<String>): List<ExportOption> {
    val hasVideo = mp4Files.any { it.endsWith(".mp4", ignoreCase = true) }
    return com.opdapk.core.model.OdExportFormats.all.map { format ->
        val label = LABELS[format] ?: format.uppercase()
        val availability = when {
            // An unknown renderer string is not a permission: only the two known values enable anything.
            renderer != "desktop" && renderer != "headless" -> ExportAvailability.NO_RENDERER
            com.opdapk.core.model.OdExportFormats.requiresDesktop(format) && renderer != "desktop" ->
                ExportAvailability.NEEDS_DESKTOP_RENDERER

            format == "mp4" && !hasVideo -> ExportAvailability.NO_MP4_FILE
            else -> ExportAvailability.AVAILABLE
        }
        val reason = when (availability) {
            ExportAvailability.AVAILABLE -> null
            ExportAvailability.NEEDS_DESKTOP_RENDERER ->
                "This format needs the desktop renderer, which this design service does not have."

            ExportAvailability.NO_RENDERER ->
                "The design service is not reachable, so nothing can be exported right now."

            ExportAvailability.NO_MP4_FILE ->
                "An MP4 export delivers a video already in the project; this project has none."
        }
        ExportOption(format = format, label = label, availability = availability, reason = reason)
    }
}

/** One line for a completed export job. */
internal fun exportSummary(fileName: String?, bytes: Long?): String =
    listOfNotNull(fileName?.takeIf { it.isNotBlank() }, formatBytes(bytes)).joinToString(" · ")
    .ifBlank { "Export finished" }
