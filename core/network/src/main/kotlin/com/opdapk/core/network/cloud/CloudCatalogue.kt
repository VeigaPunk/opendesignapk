package com.opdapk.core.network.cloud

import com.opdapk.core.model.AmrEndpoint
import com.opdapk.core.model.AmrModel
import com.opdapk.core.model.AmrNative
import com.opdapk.core.model.array
import com.opdapk.core.model.bool
import com.opdapk.core.model.int
import com.opdapk.core.model.obj
import com.opdapk.core.model.objects
import com.opdapk.core.model.string
import com.opdapk.core.model.strings
import com.opdapk.core.model.without
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** One model as the cloud mode uses it: what Studio renders, and what a request needs. */
internal class CloudModel(
    val model: AmrModel,
    /** `POST` path under `/api/v1/media/` for a plain generation, e.g. `images/generations`. */
    val submitPath: String,
    /** The same with reference images, or null when the model has no separate route for it. */
    val editPath: String?,
    val editSchema: JsonObject?,
    val pricing: JsonObject?,
) {
    /** Roles a reference image may take on a video model, in the order the schema lists them. */
    val imageRoles: List<String>
        get() = model.native?.inputSchema?.obj("properties")?.obj("images")?.obj("items")
            ?.obj("properties")?.obj("role")?.strings("enum").orEmpty()
}

/**
 * Merges the two lists the service publishes: the models this workspace may use (authenticated) and
 * the public catalogue (schemas, limits and prices).
 *
 * The workspace's list decides what is offered. The catalogue only adds detail to it, so a model the
 * key cannot use is never shown, and a catalogue that did not load costs the prices, not the models.
 */
internal object CloudCatalogue {

    private const val MEDIA_PREFIX = "/api/v1/media/"
    private const val MAX_REFERENCES = 16

    /** Audio routes the app has a form for. `audio/generations` takes a different request altogether. */
    private val AUDIO_PATHS = setOf("audio/speech", "audio/music", "audio/sound-effects")

    fun merge(entitled: JsonElement, catalogue: JsonElement?): List<CloudModel> {
        val published = rows(catalogue).associateBy(::idOf)
        return rows(entitled).mapNotNull { row ->
            val id = idOf(row) ?: return@mapNotNull null
            merge(id, row, published[id])
        }.distinctBy { it.model.id }
    }

    private fun merge(id: String, entitled: JsonObject, published: JsonObject?): CloudModel? {
        val kind = kindOf(published?.string("kind") ?: entitled.string("kind")) ?: return null
        val endpoints = (endpointsOf(entitled) + endpointsOf(published))
            // The workspace's own entry comes first; a schema it leaves out comes from the catalogue.
            .groupBy { it.method to it.path }
            .map { (_, same) -> same.firstOrNull { it.inputSchema != null } ?: same.first() }
        val posts = endpoints.filter { it.method == "POST" }
        val submit = when (kind) {
            "image" -> posts.firstOrNull { it.path == "images/generations" }
            "video" -> posts.firstOrNull { it.path == "videos/tasks" }
            else -> posts.firstOrNull { it.path in AUDIO_PATHS }
        } ?: return null
        val edit = posts.firstOrNull { kind == "image" && it.path == "images/edits" }
        val schema = (submit.inputSchema ?: entitled.obj("input_schema") ?: published?.obj("input_schema"))
            ?.let { formSchema(kind, it) }
        val native = AmrNative(
            endpoints = listOfNotNull(submit, edit).map { AmrEndpoint(it.method, MEDIA_PREFIX + it.path, it.inputSchema) },
            inputSchema = schema,
            capabilities = capabilities(kind, schema, edit?.inputSchema),
            limits = entitled.obj("limits") ?: published?.obj("limits"),
        )
        val pricing = published?.obj("pricing") ?: entitled.obj("pricing")
        return CloudModel(
            model = AmrModel(
                id = id,
                kind = kind,
                enabled = entitled.bool("enabled") ?: true,
                outputModalities = listOf(kind),
                native = native,
                estimate = CloudPricing.estimate(pricing),
                displayName = published?.string("name") ?: entitled.string("name") ?: entitled.string("display_name"),
                description = published?.string("description") ?: entitled.string("description"),
                llmDescription = published?.string("llm_description") ?: entitled.string("llm_description"),
                recommendedCapabilities = published?.strings("recommended_capabilities").orEmpty(),
            ),
            submitPath = submit.path,
            editPath = edit?.path,
            editSchema = edit?.inputSchema,
            pricing = pricing,
        )
    }

    /** The app's three kinds, or null for one it has no form for (3D, worlds). */
    private fun kindOf(kind: String?): String? = when {
        kind == null -> null
        kind.startsWith("image") -> "image"
        kind.startsWith("video") -> "video"
        kind.startsWith("audio") -> "audio"
        else -> null
    }

    private fun idOf(row: JsonObject): String? =
        (row.string("model") ?: row.string("id"))?.takeIf { it.isNotBlank() }

    /** The docs do not show the list's envelope, so the usual ones are all read. */
    private fun rows(element: JsonElement?): List<JsonObject> {
        val list = when (element) {
            is JsonArray -> element
            is JsonObject -> element.array("models") ?: element.array("data") ?: element.array("items")
            else -> null
        }
        return list.orEmpty().filterIsInstance<JsonObject>()
    }

    private class Endpoint(val method: String, val path: String, val inputSchema: JsonObject?)

    private fun endpointsOf(row: JsonObject?): List<Endpoint> = row?.objects("endpoints").orEmpty().mapNotNull { entry ->
        val path = entry.string("path")?.substringAfter(MEDIA_PREFIX, "")?.trim('/')?.takeIf { it.isNotEmpty() }
            ?: return@mapNotNull null
        Endpoint(
            method = entry.string("method")?.uppercase() ?: "POST",
            path = path,
            inputSchema = (entry.obj("input_schema") ?: entry.obj("inputSchema"))?.takeIf { it.obj("properties") != null },
        )
    }

    /**
     * The published schema without the rows this app cannot honour, plus the rule the documentation
     * states in words: with a first-frame image a video takes its shape from that image.
     */
    private fun formSchema(kind: String, schema: JsonObject): JsonObject {
        val properties = schema.obj("properties") ?: return schema
        return when (kind) {
            "image" -> {
                // `output` carries the published pair, so its two halves must not be offered again.
                val twice = if (properties.containsKey("output")) setOf("aspect_ratio", "resolution") else emptySet()
                JsonObject(schema + ("properties" to properties.without(twice + "n")))
            }
            "video" -> {
                val roles = properties.obj("images")?.obj("items")?.obj("properties")?.obj("role")?.strings("enum")
                if (schema.containsKey("allOf") || roles?.contains("first_frame") != true) schema
                else JsonObject(schema + ("allOf" to FOLLOWS_FIRST_FRAME))
            }
            else -> schema
        }
    }

    private val FOLLOWS_FIRST_FRAME = JsonArray(
        listOf(objectOf("then" to objectOf("properties" to objectOf("ratio" to objectOf("const" to JsonPrimitive("adaptive")))))),
    )

    /** What the forms read as `native.capabilities`, taken from the schemas the catalogue publishes. */
    private fun capabilities(kind: String, schema: JsonObject?, editSchema: JsonObject?): JsonObject {
        val properties = schema?.obj("properties")
        val images = if (kind == "image") editSchema?.obj("properties")?.obj("images") else properties?.obj("images")
        val result = LinkedHashMap<String, JsonElement>()
        if (kind == "image") result["edits"] = JsonPrimitive(editSchema != null)
        result["max_input_images"] = JsonPrimitive(
            if (images == null) 0 else (images.int("maxItems") ?: 1).coerceIn(0, MAX_REFERENCES),
        )
        properties?.obj("duration")?.let { duration ->
            result["durations"] = JsonObject(
                buildMap {
                    put("values", duration.array("enum") ?: JsonArray(emptyList()))
                    duration["default"]?.let { put("default", it) }
                },
            )
        }
        val pairs = editSchema?.obj("properties")?.obj("output")?.objects("oneOf").orEmpty().mapNotNull(::pairOf)
        if (pairs.isNotEmpty()) {
            result["profiles"] = objectOf("edits" to objectOf("profiles" to JsonArray(pairs)))
        }
        return JsonObject(result)
    }

    private fun pairOf(branch: JsonObject): JsonObject? {
        val properties = branch.obj("properties") ?: return null
        val ratio = properties.obj("aspect_ratio")?.string("const") ?: return null
        val resolution = properties.obj("resolution")?.string("const") ?: return null
        return objectOf("aspect_ratio" to JsonPrimitive(ratio), "resolution" to JsonPrimitive(resolution))
    }
}

internal fun objectOf(vararg pairs: Pair<String, JsonElement?>): JsonObject =
    JsonObject(pairs.mapNotNull { (key, value) -> value?.let { key to it } }.toMap())
