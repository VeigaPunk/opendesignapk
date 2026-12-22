package com.opdapk.core.designsystem.text

import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class ReadableTimeTest {
    private val now = millis("2026-12-22T14:00:00")

    private fun millis(text: String) = LocalDateTime.parse(text).toInstant(ZoneOffset.UTC).toEpochMilli()

    private fun show(text: String) = readableTime(millis(text), now, ZoneOffset.UTC, Locale.UK)

    @Test
    fun recentTimesAreRelative() {
        assertEquals("Just now", show("2026-12-22T13:59:30"))
        assertEquals("1 min ago", show("2026-12-22T13:59:00"))
        assertEquals("59 min ago", show("2026-12-22T13:00:01"))
        assertEquals("1 h ago", show("2026-12-22T13:00:00"))
        assertEquals("11 h ago", show("2026-12-22T02:00:01"))
    }

    @Test
    fun olderTimesNameTheDay() {
        assertEquals("Today, 01:30", show("2026-12-22T01:30:00"))
        assertEquals("Yesterday, 23:15", show("2026-12-21T23:15:00"))
        assertEquals("5 Dec, 15:22", show("2026-12-05T15:22:00"))
        assertEquals("5 Dec 2025, 15:22", show("2025-12-05T15:22:00"))
    }

    @Test
    fun aClockSlightlyBehindCountsAsNow() {
        assertEquals("Just now", show("2026-12-22T14:00:30"))
        assertEquals("Today, 16:00", show("2026-12-22T16:00:00"))
    }
}
