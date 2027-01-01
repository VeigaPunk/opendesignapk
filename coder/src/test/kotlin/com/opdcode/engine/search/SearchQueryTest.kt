package com.opdcode.engine.search

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchQueryTest {
    private val now = Instant.parse("2026-12-31T10:00:00Z").toEpochMilli()

    @Test fun `operators come out of the words`() {
        val query = SearchQuery.of("compose bom site:https://Developer.Android.com/jetpack/ -site:www.medium.com after:2026-01-31 before:2026-12-01", now = now)
        assertEquals(SearchQuery("compose bom", listOf("developer.android.com/jetpack"), listOf("medium.com"), "2026-01-31", "2026-12-01"), query)
        assertEquals("compose bom site:developer.android.com/jetpack -site:medium.com after:2026-01-31 before:2026-12-01", query.withOperators)
    }

    @Test fun `several sites leave no OR behind and a word with OR in it stays`() {
        assertEquals(SearchQuery("kotlin", listOf("a.com", "b.org")), SearchQuery.of("kotlin site:a.com OR site:b.org"))
        assertEquals("cats OR dogs", SearchQuery.of("cats OR dogs").words)
        assertEquals("ORM for Kotlin", SearchQuery.of("ORM for Kotlin").words)
    }

    @Test fun `what is no operator after all stays in the words`() {
        assertEquals(SearchQuery("error after:midnight site:localhost 2026-02-30"), SearchQuery.of("error after:midnight site:localhost 2026-02-30"))
        assertNull(SearchQuery.of("x after:2026-02-30").after)
    }

    @Test fun `only sites search for the sites`() = assertEquals("kotlinlang.org", SearchQuery.of("site:kotlinlang.org").words)

    @Test fun `recency counts back from today and an exact day wins`() {
        assertEquals("2026-12-24", SearchQuery.of("news", Recency.WEEK, now).after)
        assertEquals("2026-05-01", SearchQuery.of("news after:2026-05-01", Recency.WEEK, now).after)
    }

    @Test fun `results are held to sites, paths and days`() {
        val query = SearchQuery("x", listOf("github.com/square"), listOf("gist.github.com"), "2026-01-01", "2026-06-30")
        fun accepts(url: String, date: String? = null) = query.accepts(SearchHit("", url, date = date))
        assertTrue(accepts("https://www.github.com/square/okhttp?tab=readme"))
        assertTrue(accepts("https://github.com/square", "2026-06-30T23:00:00Z"))
        assertFalse(accepts("https://github.com/squareup"))
        assertFalse(accepts("https://notgithub.com/square"))
        assertFalse(accepts("https://gist.github.com/square"))
        assertFalse(accepts("https://github.com/square", "2025-12-31"))
        assertFalse(accepts("https://github.com/square", "2026-07-01"))
        assertTrue("a date nobody can read does not count against a page", accepts("https://github.com/square", "3 days ago"))
    }
}
