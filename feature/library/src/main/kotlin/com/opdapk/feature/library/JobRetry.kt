package com.opdapk.feature.library

import com.opdapk.core.model.CoverRequest
import com.opdapk.core.model.Job
import com.opdapk.core.model.JobKinds
import com.opdapk.core.model.JobStatus
import com.opdapk.core.model.MetadataRequest
import com.opdapk.core.model.PlanRequest
import com.opdapk.core.model.ClipRange
import com.opdapk.core.model.bool
import com.opdapk.core.model.double
import com.opdapk.core.model.obj
import com.opdapk.core.model.objects
import com.opdapk.core.model.string
import com.opdapk.core.model.strings
import kotlinx.serialization.json.JsonObject

/** The same request, ready to be sent again as a new job. */
internal sealed interface RetryRequest {
    data class Probe(val assetId: String) : RetryRequest
    data class Plan(val body: PlanRequest) : RetryRequest
    data class Render(val body: PlanRequest) : RetryRequest
    data class Verify(val assetId: String, val platform: String) : RetryRequest
    data class Loudness(val assetId: String) : RetryRequest
    data class Metadata(val body: MetadataRequest) : RetryRequest
    data class Cover(val body: CoverRequest) : RetryRequest
    data class DesignExport(val projectId: String, val format: String) : RetryRequest
    data class DesignPush(val projectId: String, val assetId: String, val name: String?) : RetryRequest
}

/**
 * What the job screen may offer for a finished job.
 *
 * [Unavailable] always carries the reason in the user's words, so the screen never shows a dead
 * button and never leaves the user guessing why there is none.
 */
internal sealed interface RetryPlan {
    data class Unavailable(val reason: String) : RetryPlan

    data class Available(
        val request: RetryRequest,
        /** True when a successful retry stores a new asset. */
        val createsAsset: Boolean,
        /** True when a successful retry writes a file into a Design project. */
        val writesToProject: Boolean,
    ) : RetryPlan
}

/** Kinds whose submission costs a paid provider run; never sent again from the job screen. */
private val PAID_KINDS = setOf(JobKinds.AMR_IMAGE, JobKinds.AMR_VIDEO, JobKinds.AMR_AUDIO)

private const val PAID_REASON =
    "This job used a paid generation. Sending it again would start another paid run, so it is not " +
        "offered here — start a new generation from Studio."

private const val PUBLISH_REASON =
    "This job published, or prepared to publish, to a platform. It is never sent again from here, " +
        "so nothing can be published twice — run it again from Pipeline."

private const val NOT_FINISHED_REASON = "This job has not finished yet."

private const val SUCCEEDED_REASON = "This job finished successfully; there is nothing to send again."

private const val NOT_RETRYABLE_REASON =
    "The gateway says this request would fail the same way again, so it is not offered."

private const val INCOMPLETE_REASON =
    "The request stored with this job is incomplete, so it cannot be sent again."

/**
 * Decides whether a job may be sent again, and with what.
 *
 * A retry is offered only when all of these hold: the job failed or was cancelled, the kind has no
 * paid or external side effect, the gateway marked the failure retryable (a cancelled job has no
 * error to judge), and the stored request still has every field the route needs.
 */
internal fun retryPlan(job: Job): RetryPlan {
    if (job.status == JobStatus.SUCCEEDED) return RetryPlan.Unavailable(SUCCEEDED_REASON)
    if (!job.status.isTerminal) return RetryPlan.Unavailable(NOT_FINISHED_REASON)
    if (job.kind in PAID_KINDS) return RetryPlan.Unavailable(PAID_REASON)
    if (job.kind == JobKinds.MEDIA_UPLOAD) return RetryPlan.Unavailable(PUBLISH_REASON)
    if (job.status == JobStatus.FAILED && job.error?.retryable != true) {
        return RetryPlan.Unavailable(NOT_RETRYABLE_REASON)
    }

    val input = job.input ?: return RetryPlan.Unavailable(INCOMPLETE_REASON)
    val assetId = input.string("assetId")
    val platform = input.string("platform")

    return when (job.kind) {
        JobKinds.MEDIA_PROBE -> assetId?.let {
            RetryPlan.Available(RetryRequest.Probe(it), createsAsset = false, writesToProject = false)
        } ?: incomplete()

        JobKinds.MEDIA_PLAN -> planRequest(input, assetId, platform)?.let {
            RetryPlan.Available(RetryRequest.Plan(it), createsAsset = false, writesToProject = false)
        } ?: incomplete()

        JobKinds.MEDIA_RENDER -> planRequest(input, assetId, platform)?.let {
            RetryPlan.Available(RetryRequest.Render(it), createsAsset = true, writesToProject = false)
        } ?: incomplete()

        JobKinds.MEDIA_VERIFY -> if (assetId != null && platform != null) {
            RetryPlan.Available(RetryRequest.Verify(assetId, platform), createsAsset = false, writesToProject = false)
        } else {
            incomplete()
        }

        JobKinds.MEDIA_LOUDNESS -> assetId?.let {
            RetryPlan.Available(RetryRequest.Loudness(it), createsAsset = false, writesToProject = false)
        } ?: incomplete()

        JobKinds.MEDIA_METADATA -> metadataRequest(input, assetId, platform)?.let {
            RetryPlan.Available(RetryRequest.Metadata(it), createsAsset = true, writesToProject = false)
        } ?: incomplete()

        JobKinds.COMPOSE_COVER -> coverRequest(input, assetId, platform)?.let {
            RetryPlan.Available(RetryRequest.Cover(it), createsAsset = true, writesToProject = false)
        } ?: incomplete()

        JobKinds.OD_EXPORT -> {
            val projectId = input.string("projectId")
            val format = input.string("format")
            if (projectId != null && format != null) {
                RetryPlan.Available(
                    RetryRequest.DesignExport(projectId, format),
                    createsAsset = true,
                    writesToProject = false,
                )
            } else {
                incomplete()
            }
        }

        JobKinds.OD_PUSH -> {
            val projectId = input.string("projectId")
            if (projectId != null && assetId != null) {
                RetryPlan.Available(
                    RetryRequest.DesignPush(projectId, assetId, input.string("name")),
                    createsAsset = false,
                    writesToProject = true,
                )
            } else {
                incomplete()
            }
        }

        // A kind this app does not know may have a side effect it cannot reason about.
        else -> RetryPlan.Unavailable(
            "This kind of job is not sent again from here, because this app cannot tell what it " +
                "would repeat.",
        )
    }
}

private fun incomplete() = RetryPlan.Unavailable(INCOMPLETE_REASON)

private fun planRequest(input: JsonObject, assetId: String?, platform: String?): PlanRequest? {
    if (assetId == null || platform == null) return null
    val clip = input.obj("clip")?.let { raw ->
        val duration = raw.double("duration") ?: return@let null
        ClipRange(start = raw.double("start") ?: 0.0, duration = duration)
    }
    return PlanRequest(
        assetId = assetId,
        platform = platform,
        frame = input.string("frame"),
        fit = input.string("fit"),
        clip = clip,
        posterAt = input.double("posterAt"),
    )
}

private fun metadataRequest(input: JsonObject, assetId: String?, platform: String?): MetadataRequest? {
    val title = input.string("title") ?: return null
    if (assetId == null || platform == null) return null
    return MetadataRequest(
        assetId = assetId,
        platform = platform,
        title = title,
        description = input.string("description"),
        tags = input.strings("tags"),
        chapters = input.objects("chapters"),
        generatedAssetIds = input.strings("generatedAssetIds"),
    )
}

private fun coverRequest(input: JsonObject, assetId: String?, platform: String?): CoverRequest? {
    val title = input.string("title") ?: return null
    if (assetId == null || platform == null) return null
    return CoverRequest(
        backgroundAssetId = assetId,
        title = title,
        subtitle = input.string("subtitle"),
        template = input.string("template"),
        platform = platform,
    )
}

/** What cancelling does without a gateway, where Open Design itself takes the request. */
internal const val STANDALONE_CANCEL =
    "An image or a video can be cancelled only while it is still waiting. Once Open Design has " +
        "started it, it runs to the end and is charged. Audio cannot be cancelled."

/**
 * What cancelling does, in words that are true for this job: a job the gateway runs for a provider
 * is only stopped being waited for, while a local job is stopped outright.
 */
internal fun cancelExplanation(job: Job): String {
    val hasProviderTask = !job.providerTaskId.isNullOrBlank() || job.kind in PAID_KINDS
    return if (hasProviderTask) {
        "This stops waiting for the job. The provider task is not cancelled: it may still finish " +
            "and may still be charged."
    } else {
        "This stops the gateway's work on the job. The provider task is not cancelled, because " +
            "this job has none. Anything already stored stays."
    }
}
