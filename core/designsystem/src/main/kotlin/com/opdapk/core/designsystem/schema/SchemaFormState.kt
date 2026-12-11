package com.opdapk.core.designsystem.schema

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** One row of the form, in schema order. An unsupported field keeps its place but is disabled. */
sealed interface FormRow {
    val field: SchemaField
    val path: String

    data class Editable(
        override val field: SchemaField,
        override val path: String,
    ) : FormRow

    /** The gateway refuses to forward [field]; [reason] is the message shown in the disabled row. */
    data class Unsupported(
        override val field: SchemaField,
        override val path: String,
        val reason: String,
    ) : FormRow
}

/**
 * Pure state rules shared by the form and its tests.
 *
 * The form is controlled by the caller's `values`; published defaults (and caller-supplied
 * `defaults`) are only *displayed* until the user edits a control. Nothing here writes into the
 * values, so an untouched optional key stays absent and is never invented on the wire.
 */
object SchemaFormState {
    fun rows(
        fields: List<SchemaField>,
        unsupported: Map<String, String> = emptyMap(),
        prefix: String = "",
    ): List<FormRow> = fields.map { field ->
        val path = if (prefix.isEmpty()) field.key else "$prefix.${field.key}"
        val reason = reasonFor(path, field.key, unsupported)
        if (reason != null) {
            FormRow.Unsupported(field, path, reason)
        } else {
            FormRow.Editable(field, path)
        }
    }

    /** Gateway `unsupported` entries are keyed by field name, or by dotted path inside a group. */
    fun reasonFor(path: String, key: String, unsupported: Map<String, String>): String? =
        unsupported[path] ?: unsupported[key]

    /** True when the caller actually supplied [key]; an absent key is what the gateway never sees. */
    fun isSet(values: JsonObject, key: String): Boolean {
        val value = values[key]
        return value != null && value !is JsonNull
    }

    /**
     * The value a control displays: the stored value first, then the schema's published `default`,
     * then a caller-supplied default (capabilities defaults that the schema itself omits).
     */
    fun effective(
        field: SchemaField,
        values: JsonObject,
        defaults: JsonObject = JsonObject(emptyMap()),
    ): JsonElement? {
        values[field.key]?.takeIf { it !is JsonNull }?.let { return it }
        publishedDefault(field)?.let { return it }
        return defaults[field.key]?.takeIf { it !is JsonNull }
    }

    private fun publishedDefault(field: SchemaField): JsonElement? = when (field) {
        is ReadOnlyField -> JsonPrimitive(field.value)
        is ChoiceField -> field.default?.value
        is NumberField -> field.default
        is SwitchField -> field.default?.let(::JsonPrimitive)
        is TextField -> field.default?.let(::JsonPrimitive)
        is MultiChoiceField, is GroupField, is OneOfField -> null
    }
}
