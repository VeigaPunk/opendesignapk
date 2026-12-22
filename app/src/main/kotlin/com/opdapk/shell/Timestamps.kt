package com.opdapk.shell

import com.opdapk.core.designsystem.text.readableTime
import java.time.DateTimeException
import java.time.Instant

/**
 * A gateway UTC ISO-8601 timestamp as a short local time for a list (`12 min ago`, `Yesterday,
 * 14:05`). Null for anything that is not a parsable instant (null, blank, a number, a malformed
 * string), so a row leaves the line out instead of showing a raw server string.
 */
fun readableTimestamp(iso: String?, nowMillis: Long = System.currentTimeMillis()): String? = try {
    iso?.trim()?.takeIf { it.isNotEmpty() }?.let { readableTime(Instant.parse(it).toEpochMilli(), nowMillis) }
} catch (e: DateTimeException) {
    null
} catch (e: ArithmeticException) {
    null
}

/** The same time after other words: `Paired yesterday, 14:05`. Dates start with a digit and stay as they are. */
fun readableTimestampInline(iso: String?, nowMillis: Long = System.currentTimeMillis()): String? =
    readableTimestamp(iso, nowMillis)?.replaceFirstChar { it.lowercaseChar() }
