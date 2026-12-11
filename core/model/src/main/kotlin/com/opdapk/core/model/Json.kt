package com.opdapk.core.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/**
 * The one JSON codec for gateway bodies. Lenient on purpose: the gateway may add fields, and one
 * unknown enum value must not break a live event stream (`coerceInputValues` falls back to the
 * declared default, every enum property therefore has one).
 */
val OpdJson: Json = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
    explicitNulls = false
    encodeDefaults = false
    isLenient = false
    allowSpecialFloatingPointValues = false
}

/** Bodies whose shape is defined by an upstream (AMR native schema, OD daemon) are kept raw. */
fun parseObject(text: String): JsonObject = OpdJson.parseToJsonElement(text) as? JsonObject ?: JsonObject(emptyMap())

// --- JsonObject accessors. Absent, null and wrongly typed values all read as null, so a partial
// upstream payload never throws in UI code. ---

fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

fun JsonObject.strings(key: String): List<String> = (this[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content } ?: emptyList()

fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull

fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull

fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.longOrNull?.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong())?.toInt()

fun JsonObject.double(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull

fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

fun JsonObject.array(key: String): JsonArray? = this[key] as? JsonArray

fun JsonObject.objects(key: String): List<JsonObject> = array(key)?.mapNotNull { it as? JsonObject } ?: emptyList()

fun JsonObject.isNull(key: String): Boolean = this[key] == null || this[key] is JsonNull

fun JsonObject.withoutNulls(): JsonObject = JsonObject(entries.filter { it.value !is JsonNull }.associate { it.key to it.value })

fun JsonObject.without(keys: Set<String>): JsonObject = JsonObject(entries.filter { it.key !in keys }.associate { it.key to it.value })

fun JsonObject.without(key: String): JsonObject = JsonObject(this - key)

fun JsonElement.asObject(): JsonObject? = this as? JsonObject

fun JsonObject.stringMap(): Map<String, String> = entries.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.takeIf { it.isString }?.let { k to it.content } }.toMap()

/** A JsonObject with one string field replaced or removed (null removes). */
fun JsonObject.with(key: String, value: String?): JsonObject =
    if (value == null) without(key) else JsonObject(this + (key to JsonPrimitive(value)))

fun JsonObject.with(key: String, value: Long?): JsonObject =
    if (value == null) without(key) else JsonObject(this + (key to JsonPrimitive(value)))

fun JsonObject.with(key: String, value: Boolean?): JsonObject =
    if (value == null) without(key) else JsonObject(this + (key to JsonPrimitive(value)))

fun JsonObject.with(key: String, value: Double?): JsonObject =
    if (value == null) without(key) else JsonObject(this + (key to JsonPrimitive(value)))
