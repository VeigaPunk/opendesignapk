package com.opdapk.core.designsystem.schema

import com.opdapk.core.model.array
import com.opdapk.core.model.double
import com.opdapk.core.model.int
import com.opdapk.core.model.obj
import com.opdapk.core.model.string
import com.opdapk.core.model.strings
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/** One value offered by an `enum`, kept as the original primitive so integer options stay integers. */
data class SchemaOption(val value: JsonPrimitive) {
    val label: String get() = value.content
}

/**
 * A renderable field of an `input_schema`. Each subtype carries exactly the constraints the form
 * needs, so rendering never re-reads raw JSON and never guesses a widget twice.
 */
sealed interface SchemaField {
    val key: String
    val title: String
    val description: String?
    val required: Boolean
}

/** `const`: the value is fixed by the catalogue and is shown, never edited. */
data class ReadOnlyField(
    override val key: String,
    override val title: String,
    override val description: String?,
    override val required: Boolean,
    val value: String,
) : SchemaField

/** `enum`: segmented buttons up to [SchemaFields.SEGMENTED_LIMIT] options, a dropdown beyond it. */
data class ChoiceField(
    override val key: String,
    override val title: String,
    override val description: String?,
    override val required: Boolean,
    val options: List<SchemaOption>,
    val segmented: Boolean,
) : SchemaField

/** `integer`/`number`, including `type: ["number", "null"]`. A bounded small span becomes a slider. */
data class NumberField(
    override val key: String,
    override val title: String,
    override val description: String?,
    override val required: Boolean,
    val integer: Boolean,
    val minimum: Double?,
    val maximum: Double?,
    val slider: Boolean,
    val default: JsonPrimitive?,
) : SchemaField

data class SwitchField(
    override val key: String,
    override val title: String,
    override val description: String?,
    override val required: Boolean,
    val default: Boolean,
) : SchemaField

data class TextField(
    override val key: String,
    override val title: String,
    override val description: String?,
    override val required: Boolean,
    val minLength: Int?,
    val uri: Boolean,
    val default: String?,
) : SchemaField

/** Array whose items are an enum of strings; rendered as multi-select filter chips. */
data class MultiChoiceField(
    override val key: String,
    override val title: String,
    override val description: String?,
    override val required: Boolean,
    val options: List<SchemaOption>,
    val minItems: Int?,
) : SchemaField

/** Nested `type: object` with `properties`; values live under this key as a child object. */
data class GroupField(
    override val key: String,
    override val title: String,
    override val description: String?,
    override val required: Boolean,
    val fields: List<SchemaField>,
) : SchemaField

/** One fixed combination from an object `oneOf`; selecting it writes the whole object value. */
data class OneOfOption(val values: JsonObject, val label: String)

/** Object with `oneOf` (the AMR image models use this for `output`). */
data class OneOfField(
    override val key: String,
    override val title: String,
    override val description: String?,
    override val required: Boolean,
    val options: List<OneOfOption>,
) : SchemaField

/**
 * Turns an `input_schema` into an ordered field list. Unsupported shapes (arrays of objects,
 * objects without properties) are skipped instead of guessed; reference pickers own those keys.
 */
object SchemaFields {
    const val SEGMENTED_LIMIT = 4
    const val SLIDER_MAX_SPAN = 100.0

    fun extract(schema: JsonObject, excludedKeys: Set<String> = emptySet()): List<SchemaField> {
        val properties = schema.obj("properties") ?: return emptyList()
        return fieldsOf(properties, schema.strings("required").toSet(), excludedKeys)
    }

    private fun fieldsOf(
        properties: JsonObject,
        required: Set<String>,
        excludedKeys: Set<String>,
    ): List<SchemaField> = properties.entries.mapNotNull { (key, element) ->
        if (key in excludedKeys) return@mapNotNull null
        (element as? JsonObject)?.let { spec -> fieldOf(key, spec, key in required, excludedKeys) }
    }

    private fun fieldOf(
        key: String,
        spec: JsonObject,
        required: Boolean,
        excludedKeys: Set<String>,
    ): SchemaField? {
        val title = spec.string("title") ?: humanizeKey(key)
        val description = spec.string("description")?.trim()?.takeIf { it.isNotEmpty() }

        spec["const"].primitiveOrNull()?.let { fixed ->
            return ReadOnlyField(key, title, description, required, fixed.content)
        }

        spec.array("enum")?.let { enumValues ->
            val options = enumValues.mapNotNull { it.primitiveOrNull() }.map(::SchemaOption)
            if (options.isNotEmpty()) {
                return ChoiceField(
                    key = key,
                    title = title,
                    description = description,
                    required = required,
                    options = options,
                    segmented = options.size <= SEGMENTED_LIMIT,
                )
            }
        }

        val types = schemaTypes(spec)

        spec.array("oneOf")?.let { oneOf ->
            val options = oneOf.mapNotNull { (it as? JsonObject)?.let(::oneOfOption) }
            if (options.isNotEmpty()) {
                return OneOfField(key, title, description, required, options)
            }
        }

        if ("array" in types) {
            val items = spec.obj("items")
            val itemEnum = items?.array("enum")
            if (items != null && "string" in schemaTypes(items) && itemEnum != null) {
                val options = itemEnum.mapNotNull { it.primitiveOrNull() }
                    .filter { it.isString }
                    .map(::SchemaOption)
                if (options.isNotEmpty()) {
                    return MultiChoiceField(
                        key = key,
                        title = title,
                        description = description,
                        required = required,
                        options = options,
                        minItems = spec.int("minItems"),
                    )
                }
            }
            return null
        }

        if ("object" in types) {
            val properties = spec.obj("properties") ?: return null
            val fields = fieldsOf(properties, spec.strings("required").toSet(), excludedKeys)
            return if (fields.isEmpty()) {
                null
            } else {
                GroupField(key, title, description, required, fields)
            }
        }

        if ("boolean" in types) {
            return SwitchField(
                key = key,
                title = title,
                description = description,
                required = required,
                default = spec["default"].primitiveOrNull()?.booleanOrNull ?: false,
            )
        }

        if ("integer" in types || "number" in types) {
            val minimum = spec.double("minimum")
            val maximum = spec.double("maximum")
            val span = if (minimum != null && maximum != null) maximum - minimum else null
            return NumberField(
                key = key,
                title = title,
                description = description,
                required = required,
                integer = "integer" in types,
                minimum = minimum,
                maximum = maximum,
                slider = span != null && span > 0.0 && span <= SLIDER_MAX_SPAN,
                default = spec["default"].primitiveOrNull(),
            )
        }

        if ("string" in types) {
            return TextField(
                key = key,
                title = title,
                description = description,
                required = required,
                minLength = spec.int("minLength"),
                uri = spec.string("format") == "uri",
                default = spec["default"].primitiveOrNull()?.takeIf { it.isString }?.content,
            )
        }

        return null
    }

    private fun oneOfOption(element: JsonObject): OneOfOption? {
        val properties = element.obj("properties") ?: return null
        val values = LinkedHashMap<String, JsonElement>()
        for ((key, value) in properties) {
            val fixed = ((value as? JsonObject)?.get("const")).primitiveOrNull() ?: continue
            values[key] = fixed
        }
        if (values.isEmpty()) return null
        val label = values.values
            .filterIsInstance<JsonPrimitive>()
            .joinToString(" · ") { it.content }
        return OneOfOption(JsonObject(values), label)
    }

    /** `top_p` → `Top p`, keeping titles readable when the catalogue omits `title`. */
    fun humanizeKey(key: String): String = key
        .split('_', '-', ' ')
        .filter { it.isNotEmpty() }
        .joinToString(" ") { part -> part.replaceFirstChar { it.uppercase() } }
}

/** `"type"` may be a single string or an array that also allows `"null"`. */
internal fun schemaTypes(spec: JsonObject): Set<String> = when (val type = spec["type"]) {
    is JsonPrimitive -> type.contentOrNull?.let(::setOf) ?: emptySet()
    is JsonArray -> type.mapNotNull { it.primitiveOrNull()?.contentOrNull }.toSet()
    else -> emptySet()
}

/** JSON null is a `JsonPrimitive` subtype; every reader must exclude it. */
internal fun JsonElement?.primitiveOrNull(): JsonPrimitive? =
    (this as? JsonPrimitive)?.takeIf { it !is JsonNull }
