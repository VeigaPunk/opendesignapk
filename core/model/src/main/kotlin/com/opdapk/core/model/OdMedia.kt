package com.opdapk.core.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * Project media of the Open Design daemon, proxied by the gateway.
 *
 * The daemon's media payloads are versioned separately from the gateway (models, task rows and the
 * wait snapshot all grew fields between releases), so every response wrapper here keeps the raw
 * JSON and reads only what a screen shows. Nothing throws when a field moves, is dropped or
 * arrives with an unknown type; an unknown surface or status simply renders as it came.
 */

/** The references a single request may name: `image` plus `images`, at most 16 combined. */
object OdMediaLimits {
    const val MAX_IMAGE_REFERENCES = 16
}

/** The three generation surfaces the daemon accepts as `surface`. */
object OdMediaSurfaces {
    const val IMAGE = "image"
    const val VIDEO = "video"
    const val AUDIO = "audio"

    val all: List<String> = listOf(IMAGE, VIDEO, AUDIO)

    fun label(surface: String?): String = when (surface) {
        IMAGE -> "Image"
        VIDEO -> "Video"
        AUDIO -> "Audio"
        null, "" -> "Media"
        else -> surface.replaceFirstChar { it.uppercase() }
    }
}

/** The audio kinds the daemon separates its audio catalogue into. */
object OdAudioKinds {
    const val MUSIC = "music"
    const val SPEECH = "speech"
    const val SFX = "sfx"

    val all: List<String> = listOf(MUSIC, SPEECH, SFX)
}

/** One provider row of `GET /v1/od/media/models`. */
class OdMediaProvider(val raw: JsonObject) {
    val id: String get() = raw.string("id").orEmpty()
    val label: String get() = raw.string("label")?.takeIf { it.isNotBlank() } ?: id
    val hint: String? get() = raw.string("hint")
    val integrated: Boolean get() = raw.bool("integrated") ?: false

    /** True when the daemon needs a key for this provider before it can place a request. */
    val requiresCredentials: Boolean get() = raw.bool("credentialsRequired") ?: false

    override fun equals(other: Any?): Boolean = other is OdMediaProvider && other.raw == raw
    override fun hashCode(): Int = raw.hashCode()
    override fun toString(): String = "OdMediaProvider($id)"
}

/** One model a surface can be asked for. Ids are the daemon's, never invented here. */
class OdMediaModel(val raw: JsonObject) {
    val id: String get() = raw.string("id").orEmpty()
    val label: String get() = raw.string("label")?.takeIf { it.isNotBlank() } ?: id
    val hint: String? get() = raw.string("hint") ?: raw.string("description")
    val provider: String? get() = raw.string("provider")
    val caps: List<String> get() = raw.strings("caps")
    val isDefault: Boolean get() = raw.bool("default") ?: false

    /** A model served by OpenDesign Cloud (Vela), which needs no local provider key. */
    val isCloud: Boolean get() = provider == "vela"

    /**
     * True when the daemon's own capabilities say this model can take an input image. The Cloud
     * catalogue reports `i2i` per model; the static registry does the same.
     */
    val acceptsImageReference: Boolean
        get() = caps.any { it in IMAGE_REFERENCE_CAPS }

    private companion object {
        val IMAGE_REFERENCE_CAPS = setOf("i2i", "edit", "edits", "inpaint", "image-to-image")
    }

    override fun equals(other: Any?): Boolean = other is OdMediaModel && other.raw == raw
    override fun hashCode(): Int = raw.hashCode()
    override fun toString(): String = "OdMediaModel($id)"
}

/**
 * `GET /v1/od/media/models` — either the daemon's static registry
 * (`{providers, image, video, audio:{music,speech,sfx}, aspects, videoLengthsSec, audioDurationsSec}`)
 * or its account catalogue (`{source:"account_workspace_catalogue", image, video}`).
 */
class OdMediaModelList(val raw: JsonObject) {
    val source: String? get() = raw.string("source")

    /** True for the account catalogue, which only carries the models the account can actually use. */
    val isCloudCatalogue: Boolean get() = !source.isNullOrBlank()

    val providers: List<OdMediaProvider> get() = raw.objects("providers").map(::OdMediaProvider)
    val image: List<OdMediaModel> get() = raw.objects("image").map(::OdMediaModel)
    val video: List<OdMediaModel> get() = raw.objects("video").map(::OdMediaModel)

    val audioByKind: Map<String, List<OdMediaModel>>
        get() {
            val audio = raw.obj("audio") ?: return emptyMap()
            return audio.keys.associateWith { kind -> audio.objects(kind).map(::OdMediaModel) }
        }

    /** The audio catalogue flattened in the daemon's own kind order. */
    val audio: List<OdMediaModel>
        get() {
            val byKind = audioByKind
            if (byKind.isEmpty()) return emptyList()
            val ordered = OdAudioKinds.all.flatMap { byKind[it].orEmpty() }
            return if (ordered.isEmpty()) byKind.values.flatten() else ordered
        }

    val aspects: List<String> get() = raw.strings("aspects")

    val videoLengthsSec: List<Int> get() = raw.seconds("videoLengthsSec")

    val audioDurationsSec: List<Int> get() = raw.seconds("audioDurationsSec")

    fun models(surface: String?): List<OdMediaModel> = when (surface) {
        OdMediaSurfaces.IMAGE -> image
        OdMediaSurfaces.VIDEO -> video
        OdMediaSurfaces.AUDIO -> audio
        else -> emptyList()
    }

    fun audioModels(kind: String?): List<OdMediaModel> =
        if (kind.isNullOrBlank()) audio else audioByKind[kind].orEmpty()

    fun isEmpty(): Boolean = image.isEmpty() && video.isEmpty() && audio.isEmpty()

    private fun JsonObject.seconds(key: String): List<Int> =
        (array(key) ?: JsonArray(emptyList()))
            .mapNotNull { (it as? JsonPrimitive)?.longOrNull?.toInt() }
}

/** The file metadata a media task records when its generation wrote output. */
class OdMediaTaskFile(val raw: JsonObject) {
    /** Project-relative path the daemon registered the output under. */
    val name: String get() = raw.string("name").orEmpty()
    val size: Long? get() = raw.long("size") ?: raw.double("size")?.toLong()
    val mtime: Long? get() = raw.long("mtime") ?: raw.double("mtime")?.toLong()
    val kind: String? get() = raw.string("kind")
    val mime: String? get() = raw.string("mime")

    override fun equals(other: Any?): Boolean = other is OdMediaTaskFile && other.raw == raw
    override fun hashCode(): Int = raw.hashCode()
    override fun toString(): String = "OdMediaTaskFile($name)"
}

/**
 * A recorded media failure. [nextStep] is the only field a caller should branch on; the daemon
 * guarantees it on every failure it recorded.
 */
class OdMediaTaskError(val raw: JsonObject) {
    val message: String get() = raw.string("message").orEmpty()
    val code: String? get() = raw.string("code")
    val retryable: Boolean? get() = raw.bool("retryable")

    /** `revise-request`, `switch-model`, `open-settings`, `sign-in`, `add-credit`, … */
    val nextStep: String? get() = raw.string("nextStep")

    override fun equals(other: Any?): Boolean = other is OdMediaTaskError && other.raw == raw
    override fun hashCode(): Int = raw.hashCode()
    override fun toString(): String = "OdMediaTaskError($code, $nextStep)"
}

/** One row of `GET /v1/od/projects/{id}/media/tasks`. */
class OdMediaTask(val raw: JsonObject) {
    val taskId: String get() = raw.string("taskId") ?: raw.string("id").orEmpty()
    val status: String get() = raw.string("status").orEmpty()
    val surface: String? get() = raw.string("surface")
    val model: String? get() = raw.string("model")
    val runId: String? get() = raw.string("runId")
    val startedAt: Long? get() = raw.long("startedAt")
    val endedAt: Long? get() = raw.long("endedAt")

    /** Milliseconds the daemon measured, when it reports one. */
    val elapsedMs: Long? get() = raw.long("elapsed")
    val progress: List<String> get() = raw.strings("progress")

    /** A task row counts progress lines; a wait snapshot carries the lines themselves. */
    val progressCount: Int get() = raw.int("progressCount") ?: progress.size
    val file: OdMediaTaskFile? get() = raw.obj("file")?.let(::OdMediaTaskFile)
    val error: OdMediaTaskError? get() = raw.obj("error")?.let(::OdMediaTaskError)

    val isDone: Boolean get() = status == "done"
    val isActive: Boolean get() = status == "queued" || status == "running"
    val isTerminal: Boolean get() = status in TERMINAL

    private companion object {
        val TERMINAL = setOf("done", "failed", "interrupted")
    }

    override fun equals(other: Any?): Boolean = other is OdMediaTask && other.raw == raw
    override fun hashCode(): Int = raw.hashCode()
    override fun toString(): String = "OdMediaTask($taskId, $status)"
}

/** `GET /v1/od/projects/{id}/media/tasks` → `{tasks:[…]}`, or a bare array. */
class OdMediaTasks(private val element: JsonElement) {
    val tasks: List<OdMediaTask>
        get() = when (element) {
            is JsonArray -> element.mapNotNull { it.asObject() }.map(::OdMediaTask)
            is JsonObject -> element.objects("tasks").map(::OdMediaTask)
            else -> emptyList()
        }
}

/**
 * `POST /v1/od/media/tasks/{id}/wait`, a passthrough of the daemon's snapshot. `file` is present
 * only once the task is done; `error` only when it failed or was interrupted.
 */
class OdMediaTaskSnapshot(val raw: JsonObject) {
    val taskId: String get() = raw.string("taskId").orEmpty()
    val status: String get() = raw.string("status").orEmpty()
    val startedAt: Long? get() = raw.long("startedAt")
    val endedAt: Long? get() = raw.long("endedAt")

    /** Progress lines newer than the `since` cursor the caller sent. */
    val progress: List<String> get() = raw.strings("progress")

    /** Pass this back as `since` on the next wait. */
    val nextSince: Long get() = raw.long("nextSince") ?: 0L
    val file: OdMediaTaskFile? get() = raw.obj("file")?.let(::OdMediaTaskFile)
    val error: OdMediaTaskError? get() = raw.obj("error")?.let(::OdMediaTaskError)

    val isDone: Boolean get() = status == "done"
    val isActive: Boolean get() = status == "queued" || status == "running"
    val isTerminal: Boolean get() = status in setOf("done", "failed", "interrupted")

    override fun equals(other: Any?): Boolean = other is OdMediaTaskSnapshot && other.raw == raw
    override fun hashCode(): Int = raw.hashCode()
    override fun toString(): String = "OdMediaTaskSnapshot($taskId, $status)"
}

/** One output of a finished `od.media` job. */
class OdMediaOutputFile(val raw: JsonObject) {
    /** Base name of the output as the gateway imported it. */
    val name: String get() = raw.string("name").orEmpty()

    /** Project-relative path inside the design project. */
    val path: String get() = raw.string("path") ?: name
    val mime: String? get() = raw.string("mime")
    val bytes: Long? get() = raw.long("bytes")

    override fun equals(other: Any?): Boolean = other is OdMediaOutputFile && other.raw == raw
    override fun hashCode(): Int = raw.hashCode()
    override fun toString(): String = "OdMediaOutputFile($path)"
}

/**
 * `Job.result` of a job whose kind is [JobKinds.OD_MEDIA]:
 * `{taskId, projectId, files:[{name, path, mime, bytes}], assetIds:[…], placeholder}`.
 */
class OdMediaJobResult(val raw: JsonObject) {
    val taskId: String? get() = raw.string("taskId")
    val projectId: String? get() = raw.string("projectId")
    val files: List<OdMediaOutputFile> get() = raw.objects("files").map(::OdMediaOutputFile)
    val assetIds: List<String> get() = raw.strings("assetIds")

    /**
     * True when any output is the daemon's intentional stub or used its stub fallback: the file
     * exists, but no model generated it. A screen must say so instead of showing it as a result.
     */
    val placeholder: Boolean get() = raw.bool("placeholder") ?: false

    /** True when the job produced at least one file or asset worth showing. */
    val hasOutput: Boolean get() = files.isNotEmpty() || assetIds.isNotEmpty()
}

/** The typed `result` of an `od.media` job, or null for every other job kind. */
fun Job.mediaResult(): OdMediaJobResult? =
    if (kind == JobKinds.OD_MEDIA) result?.let(::OdMediaJobResult) else null

/**
 * `POST /v1/od/projects/{id}/media/generate`. Field names are the daemon's; the gateway forwards
 * them verbatim except [confirm], and omits every field that is null. A request without
 * `confirm:true` is answered `409 confirmation_required` and reaches no provider.
 */
@Serializable
data class OdMediaGenerateRequest(
    /** `image`, `video` or `audio`. */
    val surface: String,
    val model: String,
    val prompt: String? = null,
    /** Output file name the daemon should write; it picks one when absent. */
    val output: String? = null,
    val aspect: String? = null,
    val quality: String? = null,
    val resolution: String? = null,
    /** Video length in seconds, from the daemon's published list. */
    val length: Int? = null,
    /** Audio duration in seconds; sound effects use their own provider range. */
    val duration: Int? = null,
    val voice: String? = null,
    /** `music`, `speech` or `sfx`. */
    val audioKind: String? = null,
    val language: String? = null,
    val loop: Boolean? = null,
    val promptInfluence: Double? = null,
    /** One project-relative image; [images] can name the rest. At most 16 combined. */
    val image: String? = null,
    val images: List<String>? = null,
    val confirm: Boolean? = null,
)

/** The names a request would send, `image` included, so the limit can be checked once. */
val OdMediaGenerateRequest.imageReferenceNames: List<String>
    get() = listOfNotNull(image?.takeIf { it.isNotBlank() }) +
        images.orEmpty().filter { it.isNotBlank() }

/** `POST /v1/od/media/tasks/{id}/wait` body. Both fields are optional; the daemon clamps the timeout. */
@Serializable
data class OdMediaWaitRequest(
    val since: Long? = null,
    val timeoutMs: Int? = null,
)

/**
 * The gateway's 202 answer to a media generation: `{job: Job, taskId: string}`. Wrapped raw so a
 * gateway that adds fields (or moves the receipt) never makes the app reject an accepted job.
 */
class OdMediaGenerateResponse(val raw: JsonObject) {
    val taskId: String?
        get() = raw.string("taskId") ?: raw.obj("job")?.string("providerTaskId")

    val job: Job?
        get() = raw.obj("job")?.let { job ->
            runCatching { OpdJson.decodeFromJsonElement(Job.serializer(), job) }.getOrNull()
        }
}
