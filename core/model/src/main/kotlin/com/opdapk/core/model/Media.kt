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
    val frame: JsonObject? = null,
    val fit: String? = null,
    val clip: JsonObject? = null,
    val posterAt: Double? = null,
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
    val tags: List<String> = emptyList(),
    val chapters: List<JsonObject> = emptyList(),
    val generatedAssetIds: List<String> = emptyList(),
)

@Serializable
data class UploadRequest(
    val surface: String = UploadSurface.API.wire,
    val action: String,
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
