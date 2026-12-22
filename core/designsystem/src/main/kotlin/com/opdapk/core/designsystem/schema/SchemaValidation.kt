package com.opdapk.core.designsystem.schema

import com.opdapk.core.model.array
import com.opdapk.core.model.double
import com.opdapk.core.model.int
import com.opdapk.core.model.obj
import com.opdapk.core.model.strings
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/** Said under a field that must be filled in and is still empty. */
const val REQUIRED_MESSAGE = "Required"

/**
 * Per-field validation of one schema/values pair.
 *
 * Keys are dotted paths: a top-level field is reported as `prompt`, a field inside the `output`
 * group as `output.resolution`. [com.opdapk.core.designsystem.components.SchemaForm] looks each
 * field up by its own path and renders the message underneath it. Excluded keys are neither
 * rendered nor validated; keys the gateway cannot forward ([unsupported]) stay visible but are
 * never validated, because the user cannot fix the gateway's refusal.
 */
fun validate(
    schema: JsonObject,
    values: JsonObject,
    excludedKeys: Set<String> = emptySet(),
    unsupported: Map<String, String> = emptyMap(),
): Map<String, String> {
    val messages = LinkedHashMap<String, String>()
    validateObject(schema, values, prefix = "", excludedKeys, unsupported.keys, messages)
    return messages
}

private fun validateObject(
    schema: JsonObject,
    values: JsonObject,
    prefix: String,
    excludedKeys: Set<String>,
    unsupportedKeys: Set<String>,
    messages: MutableMap<String, String>,
) {
    val properties = schema.obj("properties") ?: return
    val required = schema.strings("required").toSet()
    for ((key, element) in properties) {
        if (key in excludedKeys) continue
        val spec = element as? JsonObject ?: continue
        val path = pathOf(prefix, key)
        if (isUnsupported(key, path, unsupportedKeys)) continue
        val value = values[key]
        if (value == null || value.isMissing()) {
            // `const` is supplied by the app on every request, so its absence is not user-fixable.
            if (key in required && spec["const"].primitiveOrNull() == null) messages[path] = REQUIRED_MESSAGE
            continue
        }
        validateValue(spec, value, path, excludedKeys, unsupportedKeys, messages)
    }
}

private fun validateValue(
    spec: JsonObject,
    value: JsonElement,
    path: String,
    excludedKeys: Set<String>,
    unsupportedKeys: Set<String>,
    messages: MutableMap<String, String>,
) {
    val types = schemaTypes(spec)

    spec["const"].primitiveOrNull()?.let { fixed ->
        if ((value as? JsonPrimitive)?.content != fixed.content) {
            messages[path] = "Must be ${fixed.content}."
        }
        return
    }

    spec.array("enum")?.let { enumValues ->
        val allowed = enumValues.mapNotNull { it.primitiveOrNull()?.content }.toSet()
        val content = (value as? JsonPrimitive)?.content
        if (content != null && content !in allowed) {
            messages[path] = "Choose one of the listed options."
        }
        return
    }

    if ("integer" in types || "number" in types) {
        val number = (value as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull
        if (number == null) {
            messages[path] = "Enter a number."
            return
        }
        val minimum = spec.double("minimum")
        val maximum = spec.double("maximum")
        if ((minimum != null && number < minimum) || (maximum != null && number > maximum)) {
            messages[path] = rangeMessage(minimum, maximum, integer = "integer" in types)
        }
        return
    }

    if ("string" in types) {
        val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return
        val minLength = spec.int("minLength")
        if (minLength != null && minLength > 0 && text.isNotEmpty() && text.length < minLength) {
            messages[path] = "Use at least $minLength characters."
        }
        return
    }

    if ("array" in types) {
        val array = value as? JsonArray ?: return
        val itemEnum = spec.obj("items")?.array("enum")
        if (itemEnum != null) {
            val allowed = itemEnum.mapNotNull { it.primitiveOrNull()?.content }.toSet()
            if (array.any { (it as? JsonPrimitive)?.content !in allowed }) {
                messages[path] = "Choose only listed values."
            }
        }
        val minItems = spec.int("minItems")
        if (minItems != null && array.size < minItems) {
            messages[path] = "Choose at least $minItems."
        }
        return
    }

    if ("object" in types) {
        val nested = value as? JsonObject ?: return
        validateObject(spec, nested, path, excludedKeys, unsupportedKeys, messages)
    }
}

private fun isUnsupported(key: String, path: String, unsupportedKeys: Set<String>): Boolean =
    key in unsupportedKeys || path in unsupportedKeys

private fun JsonElement?.isMissing(): Boolean = when (this) {
    null, JsonNull -> true
    is JsonPrimitive -> isString && content.isBlank()
    is JsonArray -> isEmpty()
    else -> false
}

private fun pathOf(prefix: String, key: String): String = if (prefix.isEmpty()) key else "$prefix.$key"

private fun rangeMessage(minimum: Double?, maximum: Double?, integer: Boolean): String {
    val noun = if (integer) "a whole number" else "a number"
    return when {
        minimum != null && maximum != null ->
            "Enter $noun between ${formatBound(minimum)} and ${formatBound(maximum)}."

        minimum != null -> "Enter $noun of at least ${formatBound(minimum)}."
        maximum != null -> "Enter $noun of at most ${formatBound(maximum)}."
        else -> "Enter $noun."
    }
}

private fun formatBound(value: Double): String =
    if (value == value.toLong().toDouble()) value.toLong().toString() else value.toString()
