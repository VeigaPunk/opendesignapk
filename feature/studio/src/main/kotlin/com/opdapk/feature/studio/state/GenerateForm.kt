package com.opdapk.feature.studio.state

import com.opdapk.core.designsystem.schema.REQUIRED_MESSAGE
import com.opdapk.core.designsystem.schema.validate
import com.opdapk.core.model.AmrModel
import com.opdapk.core.model.Job
import com.opdapk.core.model.JobKinds
import com.opdapk.core.model.Platform
import com.opdapk.core.model.double
import com.opdapk.core.model.obj
import com.opdapk.core.model.string
import com.opdapk.core.model.strings
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * One generation request as the user has it filled in. Every field survives process death through
 * the ViewModel's `SavedStateHandle`; nothing here is derived state.
 */
data class GenerateForm(
    val kind: GenerationKind = GenerationKind.IMAGE,
    val modelId: String? = null,
    val platformId: String? = null,
    val prompt: String = "",
    /** Schema-driven parameter values, keyed by the schema's own field names. */
    val params: JsonObject = JsonObject(emptyMap()),
    val referenceIds: List<String> = emptyList(),
    val seedText: String = "",
    val durationSec: Int? = null,
    val voice: String? = null,
    /** Fields the gateway refused to forward, with the reason it gave. */
    val gatewayUnsupported: Map<String, String> = emptyMap(),
    /** A prompt limit the gateway reported, which outranks the catalogue's. */
    val promptLimitOverride: Int? = null,
) {
    fun withParams(values: JsonObject): GenerateForm = copy(params = values)
}

/** Per-field problems of a form. [notes] are honest hints that never block a submit. */
data class FormIssues(
    val model: String? = null,
    val platform: String? = null,
    val prompt: String? = null,
    val voice: String? = null,
    val duration: String? = null,
    val seed: String? = null,
    val references: String? = null,
    val params: Map<String, String> = emptyMap(),
    val notes: List<String> = emptyList(),
) {
    val isClean: Boolean
        get() = model == null && platform == null && prompt == null && voice == null &&
            duration == null && seed == null && references == null && params.isEmpty()

    /** The first problem in reading order, for one line under the submit button. */
    val first: String?
        get() = model ?: platform ?: prompt ?: voice ?: duration ?: seed ?: references
            ?: params.values.firstOrNull()

    /**
     * The problems worth showing before the person tries to send: something they entered or chose
     * is wrong. What they simply have not filled in yet is left out.
     */
    fun withoutMissing(form: GenerateForm): FormIssues = copy(
        model = model.takeIf { form.modelId != null },
        prompt = prompt.takeIf { form.prompt.isNotBlank() },
        voice = voice.takeIf { !form.voice.isNullOrBlank() },
        duration = duration.takeIf { form.durationSec != null },
        params = params.filterValues { it != REQUIRED_MESSAGE },
    )
}

/** The request the gateway route takes, already reduced to what it accepts. */
data class GenerateSubmission(
    val kind: GenerationKind,
    val model: String,
    val prompt: String?,
    val platform: String?,
    val refAssetIds: List<String>,
    val seed: Long?,
    val durationSec: Int?,
    val params: JsonObject,
    val voice: String?,
)

fun promptLimitOf(form: GenerateForm, model: AmrModel?): Int =
    form.promptLimitOverride ?: StudioModels.promptLimit(model)

/** The fields the parameter form shows as disabled, from the schema and from the gateway. */
fun unsupportedFieldsOf(form: GenerateForm, model: AmrModel?): Map<String, String> {
    if (model == null) return form.gatewayUnsupported
    return StudioModels.schemaDisabled(model, form.referenceIds.isNotEmpty()) + form.gatewayUnsupported
}

/**
 * Validates a form against what the gateway published. Nothing is checked against a value the
 * catalogue does not publish, so an unknown limit never turns into an invented one.
 */
fun issuesOf(form: GenerateForm, model: AmrModel?, platform: Platform?): FormIssues {
    val limit = promptLimitOf(form, model)
    val audioKind = model?.takeIf { form.kind == GenerationKind.AUDIO }?.let(StudioModels::audioKind)
    return FormIssues(
        model = modelIssue(form, model),
        platform = platformIssue(form, platform),
        prompt = promptIssue(form, limit),
        voice = voiceIssue(form, model, audioKind),
        duration = durationIssue(form, model, platform),
        seed = seedIssue(form, model),
        references = referenceIssue(form, model),
        params = paramsIssues(form, model),
        notes = notes(form, model, platform),
    )
}

private fun modelIssue(form: GenerateForm, model: AmrModel?): String? = when {
    model == null -> "Choose a model."
    model.kind != form.kind.wire -> "This model does not generate ${form.kind.label.lowercase()} media."
    else -> StudioModels.unavailableReason(model)
}

private fun platformIssue(form: GenerateForm, platform: Platform?): String? {
    if (platform == null) return null
    if (form.kind != GenerationKind.IMAGE) return null
    return if (StudioPlatforms.coverTarget(platform) == null) {
        "${platform.name} publishes no image target, so the gateway cannot fit a picture to it."
    } else {
        null
    }
}

private fun promptIssue(form: GenerateForm, limit: Int): String? {
    val prompt = form.prompt.trim()
    return when {
        prompt.isEmpty() ->
            if (form.kind == GenerationKind.AUDIO) "Enter the text to generate from." else "Describe what to generate."

        form.prompt.length > limit ->
            "${form.prompt.length} characters; the limit is $limit. Shorten it by " +
                "${form.prompt.length - limit}."

        else -> null
    }
}

private fun voiceIssue(form: GenerateForm, model: AmrModel?, audioKind: AudioKind?): String? = when {
    form.kind != GenerationKind.AUDIO || model == null -> null
    audioKind != AudioKind.SPEECH -> null
    form.voice.isNullOrBlank() -> "Choose a voice."
    form.voice !in StudioModels.voices(model) -> "This model does not publish that voice."
    else -> null
}

private fun durationIssue(form: GenerateForm, model: AmrModel?, platform: Platform?): String? {
    if (form.kind != GenerationKind.VIDEO) return null
    val chosen = form.durationSec ?: return if (model == null) null else "Choose a duration."
    if (chosen <= 0) return "Enter a positive whole number of seconds."
    if (model == null) return null
    val published = StudioModels.durations(model)
    if (published.isNotEmpty() && chosen !in published) {
        return "This model does not publish a $chosen second clip."
    }
    val maxSeconds = StudioPlatforms.clipTarget(platform)?.maxSeconds
    if (maxSeconds != null && chosen > maxSeconds) {
        return "${platform?.name ?: "This platform"} clips are at most $maxSeconds seconds."
    }
    return null
}

private fun seedIssue(form: GenerateForm, model: AmrModel?): String? {
    val text = form.seedText.trim()
    if (text.isEmpty()) return null
    if (form.kind == GenerationKind.VIDEO) return "Video generation does not take a seed."
    if (model != null && !StudioModels.supportsSeed(model)) return "This model does not publish a seed."
    val value = text.toLongOrNull() ?: return "Enter a whole number."
    if (model == null) return null
    val range = StudioModels.seedRange(model)
    return if (value in range) null else "Enter a seed between ${range.first} and ${range.last}."
}

private fun referenceIssue(form: GenerateForm, model: AmrModel?): String? {
    val count = form.referenceIds.size
    if (count == 0) return null
    if (count > StudioLimits.GATEWAY_MAX_REFERENCES) {
        return "The gateway takes at most ${StudioLimits.GATEWAY_MAX_REFERENCES} references."
    }
    if (model == null) return null
    if (!StudioModels.acceptsReferences(model)) return "This model does not accept reference images."
    val max = StudioModels.referenceMax(model) ?: return null
    return if (count > max) "This model takes at most ${if (max == 1) "one reference image" else "$max reference images"}." else null
}

private fun paramsIssues(form: GenerateForm, model: AmrModel?): Map<String, String> {
    val schema = model?.let(StudioModels::formSchema) ?: return emptyMap()
    return validate(
        schema = schema,
        values = form.params,
        excludedKeys = StudioModels.formExcluded(model),
        unsupported = unsupportedFieldsOf(form, model),
    )
}

private fun notes(form: GenerateForm, model: AmrModel?, platform: Platform?): List<String> {
    if (model == null) return emptyList()
    val result = mutableListOf<String>()
    if (form.kind == GenerationKind.IMAGE) {
        val cover = StudioPlatforms.coverTarget(platform)
        if (platform != null && cover != null) {
            val label = cover.dimensionLabel
            val formats = cover.formats.joinToString(", ").takeIf { it.isNotBlank() }
            result += buildString {
                append("${platform.name} sets the picture size")
                if (label != null) append(" to $label")
                if (formats != null) append(" ($formats)")
                append(". The gateway picks the closest published shape and crops the rest.")
            }
        } else if (form.params.containsKey("output") && form.params.containsKey("size")) {
            result += "Size and the aspect/resolution pair cannot both be sent; the pair wins."
        }
    }
    if (form.kind == GenerationKind.VIDEO) {
        val clip = StudioPlatforms.clipTarget(platform)
        if (platform != null && clip?.aspect != null && form.params.containsKey("ratio")) {
            result += "The chosen ratio overrides the ${clip.aspect} shape ${platform.name} publishes."
        }
    }
    return result
}

/**
 * Reduces a form to the body the gateway route takes. Keys the gateway would refuse are dropped
 * here rather than sent and rejected, and the prompt of an audio model goes into the parameter
 * field its schema requires.
 */
fun buildSubmission(form: GenerateForm, model: AmrModel): GenerateSubmission {
    val forwardable = StudioModels.forwardableKeys(model, form.platformId)
    // A row the form shows as disabled is never sent: the gateway would refuse it, or the
    // provider would, and the person would see a failure they cannot fix from the form.
    val disabled = unsupportedFieldsOf(form, model).keys
    val params = LinkedHashMap<String, JsonElement>()
    for ((key, value) in form.params) {
        if (key in forwardable && key !in disabled) params[key] = value
    }
    if (form.platformId != null || params.containsKey("output")) params.remove("size")
    if (form.platformId != null) params.remove("output")

    val audioKind = if (form.kind == GenerationKind.AUDIO) StudioModels.audioKind(model) else null
    if (audioKind != null) {
        val published = model.generationSchema?.obj("properties")?.obj("parameters")?.obj("properties")
        val keys = published?.keys.orEmpty()
        params.keys.retainAll { it in keys }
        params[audioKind.promptField] = JsonPrimitive(form.prompt.trim())
    }

    val seed = if (form.kind == GenerationKind.IMAGE && StudioModels.supportsSeed(model)) {
        form.seedText.trim().toLongOrNull()
    } else {
        null
    }

    return GenerateSubmission(
        kind = form.kind,
        model = model.id,
        prompt = if (audioKind == null) form.prompt.trim() else null,
        platform = form.platformId,
        refAssetIds = form.referenceIds,
        seed = seed,
        durationSec = if (form.kind == GenerationKind.VIDEO) form.durationSec else null,
        params = JsonObject(params),
        voice = if (audioKind == AudioKind.SPEECH) form.voice else null,
    )
}

/**
 * The form a finished generation was sent from, so it can be changed and sent again as a new one.
 *
 * Only what the job recorded is filled in; the gateway keeps an audio prompt inside `params`. Null
 * for a job this form cannot describe, such as a cover.
 */
fun formOf(job: Job): GenerateForm? {
    val kind = when (job.kind) {
        JobKinds.AMR_IMAGE -> GenerationKind.IMAGE
        JobKinds.AMR_VIDEO -> GenerationKind.VIDEO
        JobKinds.AMR_AUDIO -> GenerationKind.AUDIO
        else -> return null
    }
    val input = job.input ?: return null
    val model = input.string("model") ?: return null
    val params = input.obj("params") ?: JsonObject(emptyMap())
    val promptField = AudioKind.entries.map { it.promptField }.distinct()
        .firstOrNull { kind == GenerationKind.AUDIO && it in params }
    return GenerateForm(
        kind = kind,
        modelId = model,
        platformId = input.string("platform"),
        prompt = if (promptField != null) params.string(promptField).orEmpty() else input.string("prompt").orEmpty(),
        params = JsonObject(params.filterKeys { it != promptField }),
        referenceIds = input.strings("refAssetIds"),
        seedText = input.primitiveText("seed").orEmpty(),
        durationSec = input.double("durationSec")?.toInt(),
        voice = input.string("voice"),
    )
}
