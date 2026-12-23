package com.opdapk.core.network.cloud

import com.opdapk.core.model.AmrAudioRequest
import com.opdapk.core.model.AmrImageRequest
import com.opdapk.core.model.AmrVideoRequest
import com.opdapk.core.model.Asset
import com.opdapk.core.model.ErrorCodes
import com.opdapk.core.model.Job
import com.opdapk.core.model.JobKinds
import com.opdapk.core.model.JobStatus
import com.opdapk.core.model.int
import com.opdapk.core.model.obj
import com.opdapk.core.model.string
import com.opdapk.core.model.strings
import com.opdapk.core.network.GatewayException
import java.util.UUID
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Builds the job for a confirmed request, checked against what the model publishes. */
internal object CloudRequests {

    private const val MAX_PROMPT = 20_000
    private const val MAX_REFERENCES = 16
    private const val MAX_REFERENCE_BYTES = 30L * 1024 * 1024
    private val REFERENCE_MIMES = setOf("image/png", "image/jpeg", "image/webp")

    /** Fields with a place of their own in the request, which a parameter must not replace. */
    private val OWNED = setOf(
        "model", "prompt", "image", "images", "video", "videos", "audio", "audios", "duration", "seed",
        "mask_asset_id", "markup_asset_id", "asset_id",
    )

    fun image(model: CloudModel, request: AmrImageRequest, asset: (String) -> Asset?, id: String, at: String): CloudJobRecord {
        noPlatform(request.platform)
        val prompt = prompt(request.prompt, model)
        val references = references(model, request.refAssetIds, asset)
        val path = if (references.isEmpty()) model.submitPath else model.editPath ?: throw noReferences()
        val published = if (references.isEmpty()) model.model.native?.inputSchema else model.editSchema
        val params = params(request.params, published)
        val body = LinkedHashMap<String, JsonElement>()
        body["model"] = JsonPrimitive(model.model.id)
        body["prompt"] = JsonPrimitive(prompt)
        request.seed?.let { body["seed"] = JsonPrimitive(it) }
        body.putAll(params)
        // The service takes the pair or a plain size, never both.
        if ("output" in body) body.remove("size")
        return record(
            id = id, at = at, kind = JobKinds.AMR_IMAGE, path = path, body = JsonObject(body),
            references = references.map { CloudReference(it.id) },
            input = objectOf(
                "model" to JsonPrimitive(model.model.id),
                "prompt" to JsonPrimitive(prompt),
                "refAssetIds" to ids(references),
                "seed" to request.seed?.let(::JsonPrimitive),
                "params" to params.takeIf { it.isNotEmpty() },
            ),
        )
    }

    fun video(model: CloudModel, request: AmrVideoRequest, asset: (String) -> Asset?, id: String, at: String): CloudJobRecord {
        noPlatform(request.platform)
        val prompt = prompt(request.prompt, model)
        val references = references(model, request.refAssetIds, asset)
        val roles = roles(references.size, model.imageRoles)
        val params = params(request.params, model.model.native?.inputSchema)
        if (model.model.id == "magi-2" && params["generate_audio"]?.let { it != JsonPrimitive(true) } == true) {
            throw invalid("This model always makes sound, so it cannot be switched off.", "generate_audio")
        }
        val body = LinkedHashMap<String, JsonElement>()
        body["model"] = JsonPrimitive(model.model.id)
        body["prompt"] = JsonPrimitive(prompt)
        request.durationSec?.let { body["duration"] = JsonPrimitive(it.toInt()) }
        body.putAll(params)
        // The picture sets the shape; a ratio beside a first frame is refused by several models.
        if ("first_frame" in roles) body.remove("ratio")
        return record(
            id = id, at = at, kind = JobKinds.AMR_VIDEO, path = model.submitPath, body = JsonObject(body),
            references = references.zip(roles) { row, role -> CloudReference(row.id, role) },
            input = objectOf(
                "model" to JsonPrimitive(model.model.id),
                "prompt" to JsonPrimitive(prompt),
                "refAssetIds" to ids(references),
                "durationSec" to request.durationSec?.let { JsonPrimitive(it.toInt()) },
                "params" to params.takeIf { it.isNotEmpty() },
            ),
        )
    }

    fun audio(model: CloudModel, request: AmrAudioRequest, id: String, at: String): CloudJobRecord {
        val schema = model.model.native?.inputSchema?.obj("properties")
        val params = request.params ?: JsonObject(emptyMap())
        val field = schema?.obj("parameters")?.strings("required").orEmpty().firstOrNull { it == "prompt" || it == "text" } ?: "text"
        prompt(params.string(field).orEmpty(), model)
        val published = schema?.obj("parameters")?.obj("properties")?.keys
        (params.keys - published.orEmpty()).firstOrNull()?.takeIf { published != null }?.let { throw unsupported(it) }
        val voices = schema?.obj("voice")
        if (voices != null && request.voice.isNullOrBlank()) throw invalid("Choose a voice.")
        if (voices == null && request.voice != null) throw unsupported("voice")
        val offered = voices?.strings("enum").orEmpty()
        if (offered.isNotEmpty() && request.voice !in offered) throw invalid("This model does not publish that voice.")
        return record(
            id = id, at = at, kind = JobKinds.AMR_AUDIO, path = model.submitPath,
            body = objectOf(
                "model" to JsonPrimitive(model.model.id),
                "voice" to request.voice?.let(::JsonPrimitive),
                "parameters" to params,
            ),
            input = objectOf(
                "model" to JsonPrimitive(model.model.id),
                "params" to params,
                "voice" to request.voice?.let(::JsonPrimitive),
            ),
            suffix = audioSuffix(params),
        )
    }

    /** Raw PCM carries no signature, so the format that was asked for is the only thing to go by. */
    private fun audioSuffix(params: JsonObject): String {
        val format = params.obj("audio_params")?.string("format") ?: params.string("output_format")
        return when {
            format == null -> ".mp3"
            format.startsWith("wav") -> ".wav"
            format.startsWith("pcm") -> ".pcm"
            format.startsWith("ogg") || format.startsWith("opus") -> ".ogg"
            else -> ".mp3"
        }
    }

    /** One image opens the video; two are its first and last frame only where that is all a model takes. */
    private fun roles(count: Int, published: List<String>): List<String> = when {
        count == 0 -> emptyList()
        count == 1 && "first_frame" in published -> listOf("first_frame")
        "reference" in published || published.isEmpty() -> List(count) { "reference" }
        count == 2 && "first_frame" in published && "last_frame" in published -> listOf("first_frame", "last_frame")
        else -> throw invalid("This model takes one opening image only.")
    }

    private fun record(
        id: String,
        at: String,
        kind: String,
        path: String,
        body: JsonObject,
        input: JsonObject,
        references: List<CloudReference> = emptyList(),
        suffix: String? = null,
    ) = CloudJobRecord(
        job = Job(id = id, kind = kind, status = JobStatus.QUEUED, createdAt = at, updatedAt = at, input = input),
        path = path,
        body = body,
        references = references,
        idempotencyKey = UUID.randomUUID().toString(),
        fallbackSuffix = suffix,
    )

    private fun ids(references: List<Asset>): JsonArray? =
        references.takeIf { it.isNotEmpty() }?.let { rows -> JsonArray(rows.map { JsonPrimitive(it.id) }) }

    private fun prompt(text: String, model: CloudModel): String {
        val prompt = text.trim()
        if (prompt.isEmpty()) throw invalid("Describe what to generate.")
        val limit = model.model.native?.limits?.int("max_prompt_length")?.takeIf { it > 0 } ?: MAX_PROMPT
        if (prompt.length <= limit) return prompt
        throw GatewayException(
            code = ErrorCodes.INVALID_REQUEST,
            message = "The prompt is too long.",
            httpStatus = 400,
            detail = objectOf("limit" to JsonPrimitive(limit)),
        )
    }

    private fun params(params: JsonObject?, schema: JsonObject?): JsonObject {
        if (params == null) return JsonObject(emptyMap())
        val published = schema?.obj("properties")?.keys
        params.keys.firstOrNull { it in OWNED || (published != null && it !in published) }?.let { throw unsupported(it) }
        return params
    }

    private fun references(model: CloudModel, ids: List<String>, asset: (String) -> Asset?): List<Asset> {
        if (ids.isEmpty()) return emptyList()
        val published = model.model.native?.capabilities?.int("max_input_images") ?: 0
        if (published <= 0) throw noReferences()
        val max = minOf(published, MAX_REFERENCES)
        if (ids.size > max) throw invalid("This model takes at most $max reference images.")
        val limits = model.model.native?.limits
        val accepted = limits?.strings("allowed_mime_types").orEmpty().toSet()
            .let { if (it.isEmpty()) REFERENCE_MIMES else REFERENCE_MIMES intersect it }
        val maxBytes = minOf(limits?.int("max_file_bytes")?.toLong()?.takeIf { it > 0 } ?: MAX_REFERENCE_BYTES, MAX_REFERENCE_BYTES)
        return ids.map { id ->
            val row = asset(id) ?: throw invalid("A reference image is no longer on this phone.")
            if (row.mime !in accepted) {
                val names = accepted.map { it.substringAfter('/').uppercase() }.sorted().joinToString(", ")
                throw invalid("${row.name} cannot be used here. This model takes $names images.")
            }
            if (row.bytes > maxBytes) throw invalid("${row.name} is too large. The limit is ${maxBytes / (1024 * 1024)} MB.")
            row
        }
    }

    private fun noPlatform(platform: String?) {
        // Platform sizes and cropping are done with the gateway's own tools.
        if (platform != null) throw GatewayException.needsGateway()
    }

    private fun noReferences() = invalid("This model does not accept reference images.")

    private fun unsupported(field: String) = invalid("$field cannot be sent to this model.", field)

    private fun invalid(message: String, field: String? = null) = GatewayException(
        code = ErrorCodes.INVALID_REQUEST,
        message = message,
        httpStatus = 400,
        detail = field?.let { objectOf("unsupported" to JsonArray(listOf(JsonPrimitive(it)))) },
    )
}
