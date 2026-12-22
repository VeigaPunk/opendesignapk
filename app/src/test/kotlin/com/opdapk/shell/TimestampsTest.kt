package com.opdapk.shell

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TimestampsTest {
    private val now = Instant.parse("2026-12-22T12:00:00Z").toEpochMilli()

    @Test
    fun aRecentTimeIsRelative() {
        assertEquals("5 min ago", readableTimestamp("2026-12-22T11:55:00Z", now))
        assertEquals("Just now", readableTimestamp(" 2026-12-22T11:59:30Z ", now))
    }

    @Test
    fun aTimeAfterOtherWordsStartsInLowerCase() {
        assertEquals("just now", readableTimestampInline("2026-12-22T11:59:30Z", now))
        assertEquals("5 min ago", readableTimestampInline("2026-12-22T11:55:00Z", now))
    }

    @Test
    fun anythingThatIsNotATimeIsLeftOut() {
        listOf(null, "", "  ", "1766404800", "yesterday", "2026-13-40T00:00:00Z").forEach {
            assertNull(readableTimestamp(it, now))
        }
    }
}
