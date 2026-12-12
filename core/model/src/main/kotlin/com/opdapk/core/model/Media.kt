package com.opdapk.core.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
data class ProbeRequest(val assetId: String)

/**
 * `POST /v1/media/plan` body. `frame`, `fit`, `clip` and `posterAt` mirror `media plan` and are
 * kept permissive because the pipeline accepts profile-specific values.
 */
@Serializable
data class PlanRequest(
    val assetId: String,
    val platform: String,
    /** One of `landscape`, `portrait`, `square`; the gateway rejects anything else. */
    val frame: String? = null,
    val fit: String? = null,
    /** `clip:{start,duration}` — always an object, never a string. */
    val clip: ClipRange? = null,
    val posterAt: Double? = null,
)

/** Source window of a clip, in seconds. */
@Serializable
data class ClipRange(
    val start: Double = 0.0,
    val duration: Double,
)

/** `POST /v1/media/render` takes the plan body; the request is the same shape. */
typealias RenderRequest = PlanRequest

@Serializable
data class VerifyRequest(
    val assetId: String,
    val platform: String,
)

@Serializable
data class LoudnessRequest(val assetId: String)

@Serializable
data class MetadataRequest(
    val assetId: String,
    val platform: String,
    val title: String,
    val description: String? = null,
    /** Null means "not set"; an empty list is sent and refused by the gateway. */
    val tags: List<String>? = null,
    val chapters: List<JsonObject>? = null,
    val generatedAssetIds: List<String>? = null,
)

@Serializable
data class UploadRequest(
    val surface: String = UploadSurface.API.wire,
    /** `surface:"api"` accepts null (the library dispatches on platform); the browser surfaces need `upload`. */
    val action: String? = null,
    val platform: String,
    val assetId: String,
    val metadataAssetId: String? = null,
    val execute: Boolean = false,
    val ackDisclosure: Boolean = false,
    val privacy: String? = null,
    val title: String? = null,
    val description: String? = null,
)

/** Pipeline stage order shown by the publishing flow. */
enum class PipelineStage(val label: String, val jobKind: String) {
    PROBE("Probe", JobKinds.MEDIA_PROBE),
    PLAN("Plan", JobKinds.MEDIA_PLAN),
    RENDER("Render", JobKinds.MEDIA_RENDER),
    VERIFY("Verify", JobKinds.MEDIA_VERIFY),
    LOUDNESS("Loudness", JobKinds.MEDIA_LOUDNESS),
    METADATA("Metadata", JobKinds.MEDIA_METADATA),
    UPLOAD("Upload", JobKinds.MEDIA_UPLOAD),
}
