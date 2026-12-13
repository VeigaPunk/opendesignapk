package com.opdapk.feature.pipeline

import com.opdapk.core.model.Asset
import com.opdapk.core.model.Job
import com.opdapk.core.model.JobStatus
import com.opdapk.core.model.Platform
import com.opdapk.core.model.UploadSurface

/**
 * What the publishing flow needs to remember. Every selection is plain data so the screen can keep
 * it in a `SavedStateHandle` and survive rotation and process death.
 */
data class PipelineSelection(
    val assetId: String? = null,
    val platformId: String? = null,
    val frame: String? = null,
    val fit: String = "contain",
    val clipEnabled: Boolean = false,
    val clipStart: String = "0",
    val clipDuration: String = "",
    val posterEnabled: Boolean = false,
    val posterAt: String = "1",
    val title: String = "",
    val description: String = "",
    val tags: String = "",
    val chapters: String = "",
    val draftNotes: String = "",
    val surface: String = UploadSurface.API.wire,
    val privacy: String = "nobody",
) {
    /** The clip as the gateway expects it: an object with numbers, or null for the whole asset. */
    fun clip(): Pair<Double, Double>? {
        if (!clipEnabled) return null
        val start = clipStart.trim().toDoubleOrNull() ?: return null
        val duration = clipDuration.trim().toDoubleOrNull() ?: return null
        if (start < 0 || duration <= 0) return null
        return start to duration
    }

    fun posterAtSeconds(): Double? =
        if (posterEnabled) posterAt.trim().toDoubleOrNull()?.takeIf { it >= 0 } else null

    fun tagList(): List<String> =
        tags.split(',').map { it.trim() }.filter { it.isNotEmpty() }

    /** Chapter lines as `MM:SS Title`, one per line. */
    fun chapterLines(): List<String> =
        chapters.lines().map { it.trim() }.filter { it.isNotEmpty() }
}

/** A chapter as the gateway accepts it: `{time, title}` with no other keys. */
data class ChapterInput(val time: String, val title: String)

/** The state of one step of the flow. */
data class StepState(
    val jobId: String? = null,
    val job: Job? = null,
    val message: String? = null,
    /** True while the gateway call that starts the step is still in flight. */
    val submitting: Boolean = false,
    /** The asset the step's request named; a result says nothing about any other file. */
    val assetId: String? = null,
) {
    val isActive: Boolean get() = submitting || (job?.status?.isActive == true)
    val isSettled: Boolean get() = job?.status?.isTerminal == true
    val succeeded: Boolean get() = job?.status == JobStatus.SUCCEEDED
    val failed: Boolean get() = job?.status == JobStatus.FAILED || (message != null && job == null)
}

/** Which step the screen is showing. */
enum class PipelineStep(val title: String, val short: String) {
    SETUP("Set up", "Set up"),
    PROBE("Probe", "Probe"),
    PLAN("Plan", "Plan"),
    RENDER("Render", "Render"),
    VERIFY("Verify", "Verify"),
    LOUDNESS("Loudness", "Loudness"),
    METADATA("Metadata", "Metadata"),
    PUBLISH("Upload and share", "Publish"),
}

/** The platform limits the metadata editor enforces and shows. */
data class MetadataLimits(
    val titleMaxChars: Int?,
    val descriptionMaxChars: Int?,
    val tagsMaxChars: Int?,
) {
    companion object {
        fun of(platform: Platform?): MetadataLimits {
            val limits = platform?.limits
            return MetadataLimits(
                titleMaxChars = limits?.titleMaxChars,
                descriptionMaxChars = limits?.descriptionMaxChars,
                tagsMaxChars = limits?.tagsMaxChars,
            )
        }
    }
}

/** One field's length against its limit, for the counters and the "over limit" hints. */
data class LimitState(
    val used: Int,
    val limit: Int?,
) {
    val over: Boolean get() = limit != null && used > limit
    val label: String
        get() = when {
            limit == null -> "$used characters"
            over -> {
                val excess = used - limit
                val noun = if (excess == 1) "character" else "characters"
                "$used of $limit characters — $excess $noun over the limit"
            }
            else -> "$used of $limit characters"
        }
}

fun limitState(value: String, limit: Int?): LimitState = LimitState(value.length, limit)

/** The comma-joined length the gateway counts for tags. */
fun tagsLimitState(tags: List<String>, limit: Int?): LimitState =
    LimitState(tags.joinToString(",").length, limit)

/** Whether a platform can take an upload through any transport at all. */
fun Platform.hasAnyTransport(): Boolean = transports.any { it.available }

/**
 * The transport to keep when this platform is chosen. A surface the new platform does not offer
 * would send the upload down a path the gateway rejects (only Vimeo has a native API client), so
 * the first usable transport wins instead; with none usable the current choice is left alone and
 * the publish step explains why the action is unavailable.
 */
fun Platform.surfaceFor(current: String): String =
    if (transports.any { it.available && it.id == current }) {
        current
    } else {
        transports.firstOrNull { it.available }?.id ?: current
    }

/** The transport rows a picker shows, with a readable label for each id. */
fun Platform.transportRows(): List<TransportRow> = transports.map { transport ->
    TransportRow(
        id = transport.id,
        label = transportLabel(transport.id),
        available = transport.available,
        detail = listOfNotNull(
            transport.entryUrl?.takeIf { it.isNotBlank() },
            transport.note?.takeIf { it.isNotBlank() },
        ).joinToString(" · "),
        docs = transport.docs?.takeIf { it.isNotBlank() },
    )
}

data class TransportRow(
    val id: String,
    val label: String,
    val available: Boolean,
    val detail: String,
    val docs: String?,
)

fun transportLabel(id: String): String = when (id) {
    UploadSurface.API.wire -> "Platform API"
    UploadSurface.WEB_BRIDGE.wire -> "Your browser"
    UploadSurface.AGENT_BROWSER.wire -> "Isolated browser"
    else -> id
}

/** A readable sentence about what the chosen transport does with the file. */
fun transportExplanation(id: String): String = when (id) {
    UploadSurface.API.wire -> "The gateway sends the file to the platform's own upload API."
    UploadSurface.WEB_BRIDGE.wire -> "The gateway attaches the file to a file input in your own browser session. You publish in the page."
    UploadSurface.AGENT_BROWSER.wire -> "The gateway attaches the file in a separate browser that starts signed out. You sign in and publish in that window."
    else -> ""
}

/** The asset a step works on: the rendered output when there is one, else the source. */
fun effectiveAssetId(selection: PipelineSelection, rendered: Asset?): String? = rendered?.id ?: selection.assetId
