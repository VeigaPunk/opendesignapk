package com.opdapk.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/** One native AMR endpoint as published by `GET /api/v1/media/models?expand=schema`. */
@Serializable
data class AmrEndpoint(
    val method: String? = null,
    val path: String? = null,
    val inputSchema: JsonObject? = null,
)

/**
 * The upstream catalogue entry for a model. Field names follow both the native catalogue
 * (`model`, `display_name`, `endpoints`, …) and the gateway's normalised view (`id`, `native`).
 */
@Serializable
data class AmrModel(
    val id: String = "",
    val kind: String = "",
    val enabled: Boolean = true,
    val inputModalities: List<String> = emptyList(),
    val outputModalities: List<String> = emptyList(),
    /** Pipeline roles from `catalog/generation.json`; a model can serve several. */
    val roles: List<String> = emptyList(),
    val notes: String? = null,
    val native: AmrNative? = null,
    /** Published price estimate, when the gateway can read one out of the model's prose. */
    val estimate: CostEstimate? = null,
    @SerialName("display_name") val displayName: String? = null,
    val description: String? = null,
    @SerialName("llm_description") val llmDescription: String? = null,
    @SerialName("recommended_capabilities") val recommendedCapabilities: List<String> = emptyList(),
) {
    val name: String get() = displayName ?: id

    /** First role, for lists that have room for one label only. */
    val primaryRole: String? get() = roles.firstOrNull()

    val summary: String? get() = description ?: llmDescription

    /**
     * The schema to render for a generation call: the gateway's normalised `native.inputSchema`,
     * else the first endpoint schema that is an object with properties. The native catalogue nests
     * one schema per endpoint, and the generation endpoints are the only ones with params.
     */
    val generationSchema: JsonObject?
        get() = native?.inputSchema?.takeIf { it.hasProperties() }
            ?: native?.endpoints?.mapNotNull { it.inputSchema }?.firstOrNull { it.hasProperties() }

    fun generationEndpoint(): AmrEndpoint? =
        native?.endpoints?.firstOrNull { it.inputSchema?.hasProperties() == true }

    val isFreeformOnly: Boolean get() = generationSchema == null
}

@Serializable
data class AmrNative(
    val endpoints: List<AmrEndpoint> = emptyList(),
    val inputSchema: JsonObject? = null,
    val capabilities: JsonObject? = null,
    val limits: JsonObject? = null,
)

@Serializable
data class AmrModelList(val items: List<AmrModel> = emptyList())

/** `GET /v1/amr/models?kind=` */
@Serializable
enum class AmrModelKind {
    @SerialName("image") IMAGE,
    @SerialName("video") VIDEO,
    @SerialName("audio") AUDIO,
    @SerialName("text") TEXT,
    ;

    val wire: String
        get() = when (this) {
            IMAGE -> "image"
            VIDEO -> "video"
            AUDIO -> "audio"
            TEXT -> "text"
        }
}

/**
 * `POST /v1/amr/audio` body: speech takes [voice] plus `parameters.text`, music and sound effects
 * take `parameters.{prompt|text}`. [params] holds schema field names, forwarded only where the
 * gateway has a real request path.
 */
@Serializable
data class AmrAudioRequest(
    val model: String,
    val params: JsonObject? = null,
    val voice: String? = null,
    val confirm: Boolean = false,
)

private fun JsonObject.hasProperties(): Boolean = (obj("properties")?.isNotEmpty() == true)

@Serializable
data class AmrImageRequest(
    val model: String,
    val prompt: String,
    val platform: String? = null,
    val refAssetIds: List<String> = emptyList(),
    val seed: Long? = null,
    val params: JsonObject? = null,
    val confirm: Boolean = false,
)

@Serializable
data class AmrVideoRequest(
    val model: String,
    val prompt: String,
    val platform: String? = null,
    val durationSec: Double? = null,
    val refAssetIds: List<String> = emptyList(),
    val params: JsonObject? = null,
    val confirm: Boolean = false,
)

/** `POST /v1/amr/draft` — text model drafting, synchronous. */
@Serializable
enum class DraftTask {
    @SerialName("metadata") METADATA,
    @SerialName("prompt") PROMPT,
    ;

    val wire: String get() = if (this == METADATA) "metadata" else "prompt"
}

@Serializable
data class DraftContext(
    val title: String? = null,
    val notes: String? = null,
    val assetId: String? = null,
)

@Serializable
data class DraftRequest(
    val task: DraftTask,
    val platform: String? = null,
    val model: String? = null,
    val context: DraftContext? = null,
)

@Serializable
data class DraftFields(
    val title: String? = null,
    val description: String? = null,
    val tags: List<String> = emptyList(),
    /** Fields the gateway trimmed to the platform limit: `{field, limit, originalChars}`. */
    val trimmed: List<JsonObject> = emptyList(),
    val warnings: List<String> = emptyList(),
)

@Serializable
data class DraftResponse(
    val model: String = "",
    val text: String = "",
    val fields: DraftFields? = null,
)
