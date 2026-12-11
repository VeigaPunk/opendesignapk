package com.opdapk.core.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
data class ComposeTemplate(
    val id: String,
    val name: String,
    val description: String? = null,
)

@Serializable
data class CoverRequest(
    val backgroundAssetId: String,
    val title: String,
    val subtitle: String? = null,
    val template: String? = null,
    val platform: String,
)

/**
 * `GET /v1/platforms` entry. `profile` is `platforms/<id>.json` verbatim, so it stays raw and is
 * read through [limits] and the helpers below.
 */
@Serializable
data class Platform(
    val id: String,
    val name: String,
    val profile: JsonObject? = null,
    val disclosure: Disclosure? = null,
    val transports: List<String> = emptyList(),
) {
    val limits: PlatformLimits?
        get() = profile?.obj("metadata")?.let {
            PlatformLimits(
                titleMaxChars = it.int("title_max_chars"),
                descriptionMaxChars = it.int("description_max_chars"),
                tagsMaxChars = it.int("tags_max_chars"),
            )
        }

    /** Present when this platform has a machine-checkable synthetic-media disclosure. */
    val hasDisclosureStep: Boolean
        get() = !disclosure?.field.isNullOrBlank() || !disclosure?.operatorStep.isNullOrBlank()

    val maxDurationSec: Double? get() = profile?.double("max_duration_seconds")

    val maxBytes: Long? get() = profile?.long("max_bytes")

    val profiles: List<String>
        get() = profile?.obj("profiles")?.keys?.toList() ?: emptyList()
}

@Serializable
data class Disclosure(
    /** JSON path into the publish request that carries the flag, e.g. `status.containsSyntheticMedia`. */
    val field: String? = null,
    /** What the user has to do by hand when no API field exists (e.g. TikTok app toggle). */
    val operatorStep: String? = null,
)

data class PlatformLimits(
    val titleMaxChars: Int? = null,
    val descriptionMaxChars: Int? = null,
    val tagsMaxChars: Int? = null,
)

/** Transports accepted by `POST /v1/media/upload`. */
@Serializable
enum class UploadSurface(val wire: String) {
    API("api"),
    WEB_BRIDGE("webbridge"),
    AGENT_BROWSER("agent-browser"),
}
