package com.opdapk.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/** `Job.status`. Unknown values coerce to [UNKNOWN] so one new state cannot break a live stream. */
@Serializable
enum class JobStatus {
    @SerialName("queued") QUEUED,
    @SerialName("running") RUNNING,
    @SerialName("succeeded") SUCCEEDED,
    @SerialName("failed") FAILED,
    @SerialName("canceled") CANCELED,
    @SerialName("unknown") UNKNOWN,
    ;

    val isTerminal: Boolean get() = this == SUCCEEDED || this == FAILED || this == CANCELED
    val isActive: Boolean get() = this == QUEUED || this == RUNNING
}

@Serializable
data class JobProgress(
    val phase: String = "",
    val fraction: Double? = null,
) {
    /** 0..1 for a determinate bar, or null when the gateway only knows the phase. */
    val clamped: Double? get() = fraction?.coerceIn(0.0, 1.0)
}

@Serializable
data class Job(
    val id: String,
    val kind: String,
    val status: JobStatus = JobStatus.UNKNOWN,
    val createdAt: String? = null,
    val updatedAt: String? = null,
    val progress: JobProgress? = null,
    val input: JsonObject? = null,
    val result: JsonObject? = null,
    val error: ErrorBody? = null,
    val assetIds: List<String> = emptyList(),
    val providerTaskId: String? = null,
    /**
     * Which saved Open Design key made this: the short fingerprint of the key, never the key. Only set
     * for work this phone did itself; a gateway does not send it.
     */
    val account: String? = null,
) {
    val isTerminal: Boolean get() = status.isTerminal
}

/** Job kinds the gateway emits (contract, `Job.kind`). */
object JobKinds {
    const val AMR_IMAGE = "amr.image"
    const val AMR_VIDEO = "amr.video"
    const val COMPOSE_COVER = "compose.cover"
    const val MEDIA_PROBE = "media.probe"
    const val MEDIA_PLAN = "media.plan"
    const val MEDIA_RENDER = "media.render"
    const val MEDIA_VERIFY = "media.verify"
    const val MEDIA_LOUDNESS = "media.loudness"
    const val MEDIA_METADATA = "media.metadata"
    const val MEDIA_UPLOAD = "media.upload"
    const val AMR_AUDIO = "amr.audio"
    const val OD_EXPORT = "od.export"
    const val OD_PUSH = "od.push"
    const val OD_MEDIA = "od.media"

    /** Human label for a kind, with a readable fallback for kinds added later. */
    fun label(kind: String): String = when (kind) {
        AMR_IMAGE -> "Image generation"
        AMR_VIDEO -> "Video generation"
        AMR_AUDIO -> "Audio generation"
        COMPOSE_COVER -> "Cover"
        MEDIA_PROBE -> "Probe"
        MEDIA_PLAN -> "Plan"
        MEDIA_RENDER -> "Render"
        MEDIA_VERIFY -> "Verify"
        MEDIA_LOUDNESS -> "Loudness"
        MEDIA_METADATA -> "Metadata"
        MEDIA_UPLOAD -> "Upload"
        OD_EXPORT -> "Design export"
        OD_PUSH -> "Send to project"
        OD_MEDIA -> "Design media"
        else -> kind.substringAfterLast('.').replaceFirstChar { it.uppercase() }.ifEmpty { "Job" }
    }
}
