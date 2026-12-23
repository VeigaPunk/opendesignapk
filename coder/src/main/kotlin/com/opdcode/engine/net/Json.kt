package com.opdcode.engine.net

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/** One codec for what goes over the wire and for the app's own files. */
val AppJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = true
}

/**
 * Parses [text], or null when a server sent something that is not a JSON object or list. The parser alone
 * would take a web page for one unquoted word.
 */
fun parseJson(text: String): JsonElement? =
    runCatching { AppJson.parseToJsonElement(text) }.getOrNull().takeIf { it is JsonObject || it is JsonArray }

val JsonElement?.obj: JsonObject? get() = this as? JsonObject
val JsonElement?.arr: JsonArray? get() = this as? JsonArray
val JsonElement?.text: String? get() = (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull

// Providers send counts as 8192, 8192.0 or "8192"; all of them mean the same number here.
val JsonElement?.long: Long? get() = number?.toLong()
val JsonElement?.number: Double?
    get() = (this as? JsonPrimitive)?.let { it.doubleOrNull ?: it.contentOrNull?.toDoubleOrNull() }
val JsonElement?.flag: Boolean? get() = (this as? JsonPrimitive)?.booleanOrNull

fun JsonElement?.at(vararg path: String): JsonElement? =
    path.fold(this) { node, key -> node.obj?.get(key) }
