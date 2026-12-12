package com.opdapk.feature.studio.state

import com.opdapk.core.model.AmrModel
import com.opdapk.core.model.Platform
import com.opdapk.core.model.array
import com.opdapk.core.model.bool
import com.opdapk.core.model.int
import com.opdapk.core.model.long
import com.opdapk.core.model.obj
import com.opdapk.core.model.string
import com.opdapk.core.model.strings
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** What Studio can generate. Text models draft prompts; they are never offered here. */
enum class GenerationKind(val wire: String, val label: String) {
    IMAGE("image", "Image"),
    VIDEO("video", "Video"),
    AUDIO("audio", "Audio"),
    ;

    companion object {
        fun of(wire: String?): GenerationKind? = entries.firstOrNull { it.wire == wire }
    }
}

/** Limits the gateway itself enforces, for fields no model publishes a limit for. */
object StudioLimits {
    /** `POST /v1/amr/images|videos` rejects a longer prompt with `invalid_request`. */
    const val GATEWAY_PROMPT_CHARS = 20_000

    /** `POST /v1/compose/cover` rejects a longer title / subtitle. */
    const val GATEWAY_COVER_TITLE_CHARS = 4_000
    const val GATEWAY_COVER_SUBTITLE_CHARS = 1_000

    /** The gateway refuses more reference ids than this, whatever a model publishes. */
    const val GATEWAY_MAX_REFERENCES = 16

    /** The gateway refuses a seed outside the 32-bit range. */
    const val SEED_MIN = -2_147_483_648L
    const val SEED_MAX = 2_147_483_647L
}

/** The native audio family of an audio model, read from its published schema. */
enum class AudioKind(val promptField: String, val label: String) {
    SPEECH("text", "Speech"),
    MUSIC("prompt", "Music"),
    SOUND_EFFECTS("text", "Sound effects"),
}

/** One published `{aspect_ratio, resolution}` pair of an image model. */
data class OutputPair(val aspectRatio: String, val resolution: String) {
    val label: String get() = "$aspectRatio · $resolution"
}

/** A model row of the picker: usable, or kept visible with the reason it cannot be used. */
data class ModelOption(val model: AmrModel, val reason: String?) {
    val available: Boolean get() = reason == null
}

/** The generation target a platform publishes for one role. */
data class PlatformTarget(
    val width: Int?,
    val height: Int?,
    val aspect: String?,
    val maxSeconds: Int?,
    val formats: List<String>,
    val maxBytes: Long?,
) {
    val dimensionLabel: String? get() = if (width != null && height != null) "${width}×${height}" else null
    val aspectLabel: String? get() = aspect
}

/**
 * Everything the form needs to know about a model, read from what the gateway published.
 * Nothing here guesses: a value that the catalogue does not publish stays absent, and the form
 * then either omits the control or says that the value is unknown.
 */
object StudioModels {

    /**
     * Fields the request body owns: the app sends them through their own route field, so they are
     * never part of `params`. The gateway refuses them inside `params`.
     */
    val APP_OWNED = setOf(
        "model", "prompt", "images", "videos", "audios", "duration", "seed", "output", "size", "voice",
    )

    /** Fields the gateway will not forward inside `params`, whatever a schema publishes. */
    private val GATEWAY_CONTROLLED = setOf(
        "model", "prompt", "image", "images", "video", "videos", "audio", "audios", "duration", "seed",
        "mask_asset_id", "markup_asset_id", "asset_id",
    )

    private const val UNPUBLISHED_SCHEMA =
        "The catalogue publishes no request schema for this model, so the gateway cannot build a " +
            "request for it."

    fun options(models: List<AmrModel>, kind: GenerationKind): List<ModelOption> = models
        .asSequence()
        .filter { it.kind == kind.wire }
        .map { model -> ModelOption(model, unavailableReason(model)) }
        .sortedWith(compareBy({ it.reason != null }, { it.model.name.lowercase() }))
        .toList()

    /** Null when the model can be used for generation; otherwise the reason it cannot. */
    fun unavailableReason(model: AmrModel): String? = when {
        !model.enabled -> "The provider has this model switched off."
        model.kind == "text" -> "Text models draft prompts and metadata; they do not generate media."
        model.native == null || model.generationSchema == null -> UNPUBLISHED_SCHEMA
        else -> null
    }

    /** Characters the prompt may use: the model's published limit, else the gateway's own cap. */
    fun promptLimit(model: AmrModel?): Int =
        model?.native?.limits?.int("max_prompt_length")?.takeIf { it > 0 }
            ?: StudioLimits.GATEWAY_PROMPT_CHARS

    fun acceptsReferences(model: AmrModel): Boolean {
        val capabilities = model.native?.capabilities ?: return false
        if (model.kind == "image" && capabilities.bool("edits") == false) return false
        return (capabilities.int("max_input_images") ?: 0) > 0
    }

    /** Published maximum of reference images, or null when the catalogue publishes none. */
    fun referenceMax(model: AmrModel): Int? =
        model.native?.capabilities?.int("max_input_images")?.takeIf { it > 0 }

    /** Durations this model publishes, without the provider's `-1` "automatic" sentinel. */
    fun durations(model: AmrModel): List<Int> = model.native?.capabilities
        ?.obj("durations")
        ?.array("values")
        ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> !p.isString }?.content?.toIntOrNull() }
        ?.filter { it > 0 }
        ?.distinct()
        .orEmpty()

    fun defaultDuration(model: AmrModel): Int? = model.native?.capabilities
        ?.obj("durations")
        ?.int("default")
        ?.takeIf { it > 0 }
        ?: durations(model).firstOrNull()

    /** The largest duration a platform clip may have, or null when it publishes none. */
    fun supportedDurations(model: AmrModel, platform: Platform?): List<Int> {
        val published = durations(model)
        val max = StudioPlatforms.clipTarget(platform)?.maxSeconds ?: return published
        return published.filter { it <= max }
    }

    /**
     * Exact published `{aspect_ratio, resolution}` pairs. With references the gateway validates
     * against the model's edit profiles, so a pair that only exists for plain generation is left
     * out instead of being offered and then refused.
     */
    fun outputPairs(model: AmrModel, withReferences: Boolean): List<OutputPair> {
        val schema = model.generationSchema?.obj("properties")?.obj("output") ?: return emptyList()
        val published = schema.array("oneOf")?.mapNotNull { (it as? JsonObject)?.let(::pairOfConst) }.orEmpty()
        if (published.isEmpty() || !withReferences) return published
        val edits = model.native?.capabilities
            ?.obj("profiles")
            ?.obj("edits")
            ?.array("profiles")
            ?.mapNotNull { (it as? JsonObject)?.let(::pairOfRow) }
            ?.toSet()
            ?: return published
        return published.filter { it in edits }
    }

    fun sizeOptions(model: AmrModel): List<String> =
        model.generationSchema?.obj("properties")?.obj("size")?.strings("enum").orEmpty()

    /** True when this model publishes a `seed` and the gateway accepts one for its kind. */
    fun supportsSeed(model: AmrModel): Boolean =
        model.kind != "video" && model.generationSchema?.obj("properties")?.containsKey("seed") == true

    fun seedRange(model: AmrModel): LongRange {
        val spec = model.generationSchema?.obj("properties")?.obj("seed")
        val minimum = spec?.long("minimum") ?: StudioLimits.SEED_MIN
        val maximum = spec?.long("maximum") ?: StudioLimits.SEED_MAX
        val low = maxOf(minimum, StudioLimits.SEED_MIN)
        val high = minOf(maximum, StudioLimits.SEED_MAX)
        return if (low <= high) low..high else StudioLimits.SEED_MIN..StudioLimits.SEED_MAX
    }

    /** Speech models publish a required `voice`; music and sound effects do not. */
    fun audioKind(model: AmrModel): AudioKind? {
        val properties = model.generationSchema?.obj("properties") ?: return null
        if (properties.containsKey("voice")) return AudioKind.SPEECH
        val parameters = properties.obj("parameters") ?: return null
        val required = parameters.strings("required")
        return when {
            "prompt" in required -> AudioKind.MUSIC
            "text" in required -> AudioKind.SOUND_EFFECTS
            else -> null
        }
    }

    fun voices(model: AmrModel): List<String> =
        model.generationSchema?.obj("properties")?.obj("voice")?.strings("enum").orEmpty()

    /** The schema the parameter form renders: the whole schema, or `parameters` for audio. */
    fun formSchema(model: AmrModel): JsonObject? {
        val schema = model.generationSchema ?: return null
        return if (model.kind == "audio") schema.obj("properties")?.obj("parameters") else schema
    }

    /** Keys the form must not render because a dedicated control owns them. */
    fun formExcluded(model: AmrModel): Set<String> = when {
        model.kind == "audio" -> setOfNotNull(audioKind(model)?.promptField)
        else -> APP_OWNED
    }

    /**
     * Fields a published schema rule takes away, with the reason. Only rules the catalogue itself
     * states are applied here; a field the gateway refuses is learned from its answer.
     */
    fun schemaDisabled(model: AmrModel, hasReferences: Boolean): Map<String, String> {
        val properties = model.generationSchema?.obj("properties") ?: return emptyMap()
        if (!hasReferences || !properties.containsKey("ratio")) return emptyMap()
        if (!ratioFollowsFirstFrame(model)) return emptyMap()
        return mapOf("ratio" to "With a first-frame reference this model takes the aspect from the image.")
    }

    /** True when the schema's `allOf` rule pins `ratio` to `adaptive` for a first/last frame. */
    private fun ratioFollowsFirstFrame(model: AmrModel): Boolean = model.generationSchema
        ?.array("allOf")
        ?.any { rule ->
            val then = (rule as? JsonObject)?.obj("then") ?: return@any false
            then.obj("properties")?.obj("ratio")?.string("const") == "adaptive"
        }
        ?: false

    /** Params keys the gateway will accept for this model, given the chosen platform. */
    fun forwardableKeys(model: AmrModel, platformId: String?): Set<String> {
        val properties = model.generationSchema?.obj("properties")?.keys.orEmpty()
        val controlled = GATEWAY_CONTROLLED + if (platformId != null) setOf("output") else emptySet()
        return properties - controlled
    }

    private fun pairOfConst(branch: JsonObject): OutputPair? {
        val properties = branch.obj("properties") ?: return null
        val ratio = properties.obj("aspect_ratio")?.string("const") ?: return null
        val resolution = properties.obj("resolution")?.string("const") ?: return null
        return OutputPair(ratio, resolution)
    }

    private fun pairOfRow(row: JsonObject): OutputPair? {
        val ratio = row.string("aspect_ratio") ?: return null
        val resolution = row.string("resolution") ?: return null
        return OutputPair(ratio, resolution)
    }
}

/** Platform generation targets and text limits, read from the published profile. */
object StudioPlatforms {

    fun coverTarget(platform: Platform?): PlatformTarget? =
        platform?.profile?.obj("generation")?.obj("targets")?.obj("cover")?.let(::targetOf)

    fun clipTarget(platform: Platform?): PlatformTarget? =
        platform?.profile?.obj("generation")?.obj("targets")?.obj("clip")?.let(::targetOf)

    /** Title characters the platform allows, or null when it publishes no limit. */
    fun titleLimit(platform: Platform?): Int? = platform?.limits?.titleMaxChars?.takeIf { it > 0 }

    private fun targetOf(row: JsonObject) = PlatformTarget(
        width = row.int("width"),
        height = row.int("height"),
        aspect = row.string("aspect"),
        maxSeconds = row.int("max_seconds"),
        formats = row.strings("formats"),
        maxBytes = row.long("max_bytes"),
    )
}
