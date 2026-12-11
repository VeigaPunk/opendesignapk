package com.opdapk.core.designsystem.schema

import com.opdapk.core.model.bool
import com.opdapk.core.model.double
import com.opdapk.core.model.long
import com.opdapk.core.model.obj
import com.opdapk.core.model.string
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Writes field values back as a complete `JsonObject`. Encoding is exact: [setInteger] always
 * produces a `JsonPrimitive(Long)` and [setNumber] a `JsonPrimitive(Double)`, so an integer
 * parameter never silently turns into `42.0` on the wire.
 */
object SchemaValues {
    fun set(values: JsonObject, key: String, value: JsonElement): JsonObject =
        JsonObject(values + (key to value))

    fun remove(values: JsonObject, key: String): JsonObject = JsonObject(values - key)

    fun setString(values: JsonObject, key: String, value: String): JsonObject =
        set(values, key, JsonPrimitive(value))

    fun setBoolean(values: JsonObject, key: String, value: Boolean): JsonObject =
        set(values, key, JsonPrimitive(value))

    fun setInteger(values: JsonObject, key: String, value: Long): JsonObject =
        set(values, key, JsonPrimitive(value))

    fun setNumber(values: JsonObject, key: String, value: Double): JsonObject =
        set(values, key, JsonPrimitive(value))

    fun setArray(values: JsonObject, key: String, items: List<JsonPrimitive>): JsonObject =
        set(values, key, JsonArray(items))

    fun setObject(values: JsonObject, key: String, nested: JsonObject): JsonObject =
        set(values, key, nested)

    /** The single numeric encoder used by sliders and steppers. */
    fun numberPrimitive(value: Double, integer: Boolean): JsonPrimitive =
        if (integer) JsonPrimitive(value.toLong()) else JsonPrimitive(value)

    fun stringValue(values: JsonObject, key: String): String? = values.string(key)

    fun integerValue(values: JsonObject, key: String): Long? = values.long(key)

    fun numberValue(values: JsonObject, key: String): Double? = values.double(key)

    fun booleanValue(values: JsonObject, key: String): Boolean? = values.bool(key)

    fun objectValue(values: JsonObject, key: String): JsonObject? = values.obj(key)

    fun stringItems(values: JsonObject, key: String): List<String> =
        (values[key] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
            ?: emptyList()

    fun nested(values: JsonObject, key: String): JsonObject =
        values.obj(key) ?: JsonObject(emptyMap())
}
