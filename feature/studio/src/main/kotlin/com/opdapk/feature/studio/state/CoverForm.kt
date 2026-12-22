package com.opdapk.feature.studio.state

import com.opdapk.core.model.Asset
import com.opdapk.core.model.AssetKind
import com.opdapk.core.model.Job
import com.opdapk.core.model.JobKinds
import com.opdapk.core.model.Platform
import com.opdapk.core.model.array
import com.opdapk.core.model.double
import com.opdapk.core.model.int
import com.opdapk.core.model.obj
import com.opdapk.core.model.string
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** One cover composition request as the user has it filled in. */
data class CoverForm(
    val templateId: String? = null,
    val platformId: String? = null,
    val backgroundAssetId: String? = null,
    val title: String = "",
    val subtitle: String = "",
)

/** Per-field problems of a cover form. */
data class CoverIssues(
    val template: String? = null,
    val platform: String? = null,
    val background: String? = null,
    val title: String? = null,
    val subtitle: String? = null,
    val notes: List<String> = emptyList(),
) {
    val isClean: Boolean
        get() = template == null && platform == null && background == null && title == null &&
            subtitle == null

    val first: String?
        get() = template ?: platform ?: title ?: subtitle ?: background

    /** The same split as [FormIssues.withoutMissing]: wrong values now, empty fields on send. */
    fun withoutMissing(form: CoverForm): CoverIssues = copy(
        platform = platform.takeIf { form.platformId != null },
        background = background.takeIf { form.backgroundAssetId != null },
        title = title.takeIf { form.title.isNotBlank() },
    )
}

/** The body `POST /v1/compose/cover` takes. */
data class CoverSubmission(
    val backgroundAssetId: String,
    val title: String,
    val subtitle: String?,
    val template: String?,
    val platform: String,
)

/**
 * Character limits of the cover form: the platform's own title limit when it publishes one, else
 * the gateway's hard cap. The template's line budget is a note, because only the renderer knows
 * the exact fit.
 */
fun coverTitleLimit(platform: Platform?): Int =
    StudioPlatforms.titleLimit(platform) ?: StudioLimits.GATEWAY_COVER_TITLE_CHARS

fun coverSubtitleLimit(): Int = StudioLimits.GATEWAY_COVER_SUBTITLE_CHARS

fun coverIssues(
    form: CoverForm,
    templateIds: List<String>,
    platform: Platform?,
    background: Asset?,
): CoverIssues {
    val titleLimit = coverTitleLimit(platform)
    val subtitleLimit = coverSubtitleLimit()
    val target = StudioPlatforms.coverTarget(platform)
    return CoverIssues(
        template = when {
            form.templateId == null -> null
            templateIds.isNotEmpty() && form.templateId !in templateIds ->
                "The gateway does not have that template."

            else -> null
        },
        platform = when {
            form.platformId == null -> "Choose a platform."
            platform == null -> "The gateway does not know that platform."
            target == null -> "${platform.name} publishes no cover size, so the gateway cannot compose one."
            else -> null
        },
        background = when {
            form.backgroundAssetId == null -> "Choose a background image."
            background == null -> "That background is no longer in the library."
            background.kind != AssetKind.IMAGE -> "The background must be an image."
            else -> null
        },
        title = when {
            form.title.isBlank() -> "Enter a title."
            form.title.length > titleLimit ->
                "${form.title.length} characters; the limit is $titleLimit. Shorten it by " +
                    "${form.title.length - titleLimit}."

            else -> null
        },
        subtitle = if (form.subtitle.length > subtitleLimit) {
            "${form.subtitle.length} characters; the limit is $subtitleLimit."
        } else {
            null
        },
        notes = buildList {
            if (target != null) {
                target.maxBytes?.let { add("The cover must stay under ${it / 1_000_000} MB.") }
            }
            if (background?.requiresDisclosure == true) {
                add("The background is AI-generated, so the cover is disclosed as synthetic too.")
            }
        },
    )
}

fun buildCoverSubmission(form: CoverForm): CoverSubmission = CoverSubmission(
    backgroundAssetId = form.backgroundAssetId.orEmpty(),
    title = form.title.trim(),
    subtitle = form.subtitle.trim().takeIf { it.isNotEmpty() },
    template = form.templateId,
    platform = form.platformId.orEmpty(),
)

/** What the Studio area shows. */
enum class StudioTab(val label: String) {
    GENERATE("Generate"),
    JOBS("Jobs"),
    COVER("Cover"),
    HISTORY("History"),
}

/** Jobs Studio owns: everything generated or composed here. */
object StudioJobs {
    val KINDS = setOf("amr.image", "amr.video", "amr.audio", "compose.cover")

    fun isStudio(kind: String): Boolean = kind in KINDS

    /** One word for a kind, for the filter menu; the full label is for a job's own card. */
    fun shortLabel(kind: String): String = when (kind) {
        JobKinds.AMR_IMAGE -> "Images"
        JobKinds.AMR_VIDEO -> "Videos"
        JobKinds.AMR_AUDIO -> "Audio"
        JobKinds.COMPOSE_COVER -> "Covers"
        else -> JobKinds.label(kind)
    }

    /** The platform of the newest cover on this gateway, if it is still one the gateway offers. */
    fun lastCoverPlatform(jobs: List<Job>, platforms: List<Platform>): String? {
        val offered = platforms.map { it.id }.toSet()
        return jobs.filter { it.kind == JobKinds.COMPOSE_COVER }
            .sortedByDescending { it.createdAt.orEmpty() }
            .firstNotNullOfOrNull { job -> jobInputOf(job.input).platform?.takeIf { it in offered } }
    }
}

/** Provenance of one asset, reduced to the rows the result screen shows. */
data class ProvenanceSummary(
    val model: String?,
    val providerTaskId: String?,
    val sha256: String?,
    val dimensions: String?,
    val duration: String?,
    val synthetic: Boolean,
    val provider: String?,
    val prompt: String?,
    val finishedAt: String?,
    val backgroundName: String?,
    val template: String?,
) {
    val hasAnything: Boolean
        get() = model != null || providerTaskId != null || sha256 != null || dimensions != null ||
            duration != null || prompt != null || backgroundName != null
}

/** Reads a `<asset>.generation.json` manifest into display rows; unknown shapes leave rows null. */
fun provenanceOf(asset: Asset?): ProvenanceSummary? {
    val manifest: JsonObject = asset?.provenance ?: return null
    val output = manifest.obj("output")
    val request = manifest.obj("request")
    val background = request?.array("references")
        ?.let { array -> array.mapNotNull { (it as? JsonObject)?.takeIf { row -> row.string("role") == "background" } } }
        ?.firstOrNull()
    val width = output?.int("width")
    val height = output?.int("height")
    val duration = output?.double("duration_seconds")
    return ProvenanceSummary(
        model = manifest.string("model"),
        providerTaskId = manifest.string("provider_task_id"),
        sha256 = output?.string("sha256") ?: asset.sha256.takeIf { it.isNotBlank() },
        dimensions = if (width != null && height != null) "$width×$height" else null,
        duration = duration?.let { "%.1f s".format(it) },
        synthetic = asset.synthetic,
        provider = manifest.string("provider"),
        prompt = request?.string("prompt"),
        finishedAt = manifest.string("finished_at"),
        backgroundName = background?.string("name"),
        template = (request?.array("references")
            ?.mapNotNull { it as? JsonObject }
            ?.firstOrNull { it.string("role") == "template" })
            ?.string("name"),
    )
}

/** A job's request as the history row and the result header show it. */
data class JobInputSummary(val model: String?, val prompt: String?, val platform: String?) {
    val hasAnything: Boolean get() = model != null || prompt != null || platform != null
}

fun jobInputOf(input: JsonObject?): JobInputSummary = JobInputSummary(
    model = input?.string("model"),
    prompt = input?.string("prompt"),
    platform = input?.string("platform"),
)

/** The first asset a job produced, or null while the job has produced none. */
fun firstAssetOf(jobAssetIds: List<String>, assets: List<Asset>): Asset? =
    jobAssetIds.firstNotNullOfOrNull { id -> assets.firstOrNull { it.id == id } }

/** Raw string of a `JsonPrimitive` that the gateway sent as a number or a string. */
internal fun JsonObject.primitiveText(key: String): String? =
    (this[key] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
