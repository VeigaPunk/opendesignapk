package com.opdapk.feature.library


import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private const val MAX_JSON_CHARS = 24_000
private val CAMEL_BOUNDARY = Regex("([a-z0-9])([A-Z])")

// Built per call: a formatter bound to the locale at class load never follows a locale change.
private fun timestampFormat(): DateTimeFormatter =
    DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale.getDefault())
        .withZone(ZoneId.systemDefault())

/**
 * A UTC ISO-8601 stamp as the phone's local date and time, or the raw text when it cannot be
 * parsed (a gateway that changes its format must never blank the field).
 */
internal fun formatTimestamp(iso: String?): String? {
    val text = iso?.takeIf { it.isNotBlank() } ?: return null
    return runCatching { timestampFormat().format(Instant.parse(text)) }.getOrDefault(text)
}

/** `1:05`, `1:02:03`, or null when the duration is unknown. */
internal fun formatDuration(seconds: Double?): String? {
    val total = seconds?.takeIf { it.isFinite() && it >= 0 }?.toLong() ?: return null
    val hours = total / 3600
    val minutes = (total % 3600) / 60
    val secs = total % 60
    return if (hours > 0) {
        "%d:%02d:%02d".format(hours, minutes, secs)
    } else {
        "%d:%02d".format(minutes, secs)
    }
}

/** `sha256` as eight-character groups so it can be read aloud and compared by eye. */
internal fun groupHex(value: String): String =
    value.lowercase().chunked(8).joinToString(" ")

/** `camelCase`, `snake_case` and `kebab-case` keys as a sentence. */
internal fun humanLabel(key: String): String {
    val spaced = key
        .replace(CAMEL_BOUNDARY, "$1 $2")
        .replace('_', ' ')
        .replace('-', ' ')
        .trim()
    if (spaced.isEmpty()) return key
    return spaced.replaceFirstChar { it.uppercase() }
}

/** A JSON value as one line of text: strings unquoted, everything else compact. */
internal fun scalarText(element: JsonElement?): String = when (element) {
    null, JsonNull -> ""
    is JsonPrimitive -> if (element.isString) element.content else element.content
    is JsonArray -> element.joinToString(", ") { scalarText(it) }
    is JsonObject -> element.entries.joinToString(", ") { (key, value) -> "${humanLabel(key)}: ${scalarText(value)}" }
}

/**
 * A failed request's `detail` as label/value rows, one per leaf, so a check list or an upstream
 * message is readable without a JSON viewer. Nested objects keep their parent's label as a prefix.
 */
internal fun errorDetailRows(detail: JsonObject?): List<ErrorDetailRow> {
    if (detail == null) return emptyList()
    val rows = ArrayList<ErrorDetailRow>()
    fun walk(prefix: String, value: JsonElement) {
        when (value) {
            is JsonObject -> value.entries.forEach { (key, child) ->
                walk(if (prefix.isEmpty()) humanLabel(key) else "$prefix · ${humanLabel(key)}", child)
            }
            is JsonArray -> if (value.isEmpty()) {
                rows.add(ErrorDetailRow(prefix, "none"))
            } else {
                value.forEachIndexed { index, child -> walk("$prefix ${index + 1}", child) }
            }
            else -> rows.add(ErrorDetailRow(prefix, scalarText(value)))
        }
    }
    detail.entries.forEach { (key, value) -> walk(humanLabel(key), value) }
    return rows.filter { it.value.isNotBlank() }
}

/**
 * A JSON body as indented text for the read-only viewers, capped so a large manifest cannot lock
 * the screen; the cap is reported instead of silently cutting.
 */
internal fun prettyJson(element: JsonElement?): String {
    if (element == null) return ""
    val text = runCatching {
        kotlinx.serialization.json.Json { prettyPrint = true }.encodeToString(JsonElement.serializer(), element)
    }.getOrElse { element.toString() }
    return if (text.length > MAX_JSON_CHARS) {
        text.take(MAX_JSON_CHARS) + "\n… (${text.length - MAX_JSON_CHARS} more characters)"
    } else {
        text
    }
}

/** `1.2 MB` with the same scale the asset rows use. */
internal fun formatBytes(bytes: Long): String = when {
    bytes >= 1_000_000_000 -> "%.2f GB".format(bytes / 1_000_000_000.0)
    bytes >= 1_000_000 -> "%.1f MB".format(bytes / 1_000_000.0)
    bytes >= 1_000 -> "%.0f KB".format(bytes / 1_000.0)
    else -> "$bytes B"
}

/** Transfer rate for an upload or download, or null while nothing can be said. */
internal fun formatRate(bytesPerSecond: Long): String? =
    if (bytesPerSecond <= 0) null else "${formatBytes(bytesPerSecond)}/s"
