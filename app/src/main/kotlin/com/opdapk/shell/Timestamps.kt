package com.opdapk.shell

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

private val timestampFormat: DateTimeFormatter =
    DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm").withZone(ZoneId.systemDefault())

/**
 * A gateway UTC ISO-8601 timestamp as the device's local date and time (`11 Dec 2026, 21:05`).
 * Anything that is not a parsable instant — null, blank, a number, a malformed string — reads as
 * [fallback], so a row never shows an empty field or a raw server string.
 */
fun formatTimestamp(iso: String?, fallback: String = "—"): String {
    val text = iso?.trim().orEmpty()
    if (text.isEmpty()) return fallback
    return try {
        timestampFormat.format(Instant.parse(text))
    } catch (e: DateTimeParseException) {
        fallback
    }
}
