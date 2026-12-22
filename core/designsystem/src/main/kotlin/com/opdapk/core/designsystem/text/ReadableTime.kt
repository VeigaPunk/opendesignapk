package com.opdapk.core.designsystem.text

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * A short, human time for lists: "Just now", "12 min ago", "3 h ago", "Yesterday, 14:05",
 * "5 Dec, 15:22", and with the year once it is not the current one. Times in the future (a phone
 * clock behind the gateway's) up to a minute count as now; later ones show the date.
 */
fun readableTime(
    epochMillis: Long,
    nowMillis: Long = System.currentTimeMillis(),
    zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): String {
    val elapsed = nowMillis - epochMillis
    if (elapsed in -MINUTE until MINUTE) return "Just now"
    val then = Instant.ofEpochMilli(epochMillis).atZone(zone)
    val now = Instant.ofEpochMilli(nowMillis).atZone(zone)
    val days = ChronoUnit.DAYS.between(then.toLocalDate(), now.toLocalDate())
    fun at(pattern: String) = DateTimeFormatter.ofPattern(pattern, locale).format(then)
    return when {
        elapsed in MINUTE until HOUR -> "${elapsed / MINUTE} min ago"
        elapsed in HOUR until 12 * HOUR -> "${elapsed / HOUR} h ago"
        days == 0L -> "Today, ${at("HH:mm")}"
        days == 1L -> "Yesterday, ${at("HH:mm")}"
        then.year == now.year -> at("d MMM, HH:mm")
        else -> at("d MMM yyyy, HH:mm")
    }
}

private const val MINUTE = 60_000L
private const val HOUR = 60 * MINUTE
