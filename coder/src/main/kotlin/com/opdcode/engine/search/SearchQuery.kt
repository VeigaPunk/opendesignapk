package com.opdcode.engine.search

import java.time.LocalDate
import java.time.ZoneOffset
import java.time.Instant

/** How new a page has to be. */
enum class Recency(val word: String, val days: Long) { DAY("day", 1), WEEK("week", 7), MONTH("month", 30), YEAR("year", 365) }

/**
 * What to look for. Models write Google's operators whether or not a service reads them, so the ones
 * about places and dates are taken out of the words and go to each service in its own way.
 */
data class SearchQuery(
    val words: String,
    /** Only pages from these sites, each a host that may be followed by a path. */
    val sites: List<String> = emptyList(),
    val without: List<String> = emptyList(),
    /** First and last day, as 2026-12-31. */
    val after: String? = null,
    val before: String? = null,
) {
    /** The query with the operators back in it, for a service that reads them there. */
    val withOperators: String
        get() = (listOf(words) + sites.map { "site:$it" } + without.map { "-site:$it" } + listOfNotNull(after?.let { "after:$it" }, before?.let { "before:$it" }))
            .filter { it.isNotEmpty() }.joinToString(" ")

    /** Services take hosts; a path in a `site:` is checked against the results here. A page without a date passes. */
    fun accepts(hit: SearchHit): Boolean {
        val page = hit.url.substringAfter("://").substringBefore('?').substringBefore('#').lowercase().removePrefix("www.")
        val day = hit.date?.take(10)?.takeIf(DAY::matches)
        return (sites.isEmpty() || sites.any { page.isIn(it) }) && without.none { page.isIn(it) } &&
            (day == null || ((after == null || day >= after) && (before == null || day <= before)))
    }

    private fun String.isIn(site: String): Boolean {
        val host = substringBefore('/').substringBefore(':')
        val wanted = site.substringBefore('/').removePrefix("www.").removePrefix(".")
        val path = site.substringAfter('/', "")
        val at = substringAfter('/', "")
        return (host == wanted || host.endsWith(".$wanted")) && (path.isEmpty() || at == path || at.startsWith("$path/"))
    }

    companion object {
        private val DAY = Regex("""\d{4}-\d{2}-\d{2}""")
        private val OPERATOR = Regex("""(?<!\S)(-?)(site|after|since|before|until):("[^"]*"|\S+)""", RegexOption.IGNORE_CASE)

        fun of(text: String, recency: Recency? = null, now: Long = System.currentTimeMillis()): SearchQuery {
            val sites = mutableListOf<String>()
            val without = mutableListOf<String>()
            var after: String? = null
            var before: String? = null
            val words = OPERATOR.replace(text) { match ->
                val (minus, name, raw) = match.destructured
                val value = raw.trim('"', ',')
                when (name.lowercase()) {
                    "site" -> siteOf(value)?.let { if (minus.isEmpty()) sites += it else without += it }
                    "after", "since" -> value.takeIf(::isDay)?.also { after = it }
                    else -> value.takeIf(::isDay)?.also { before = it }
                }?.let { "" } ?: match.value
            }
                // "site:a.com OR site:b.com" leaves its OR behind.
                .replace(Regex("""^(\s*OR\b)+|(\bOR\s*)+$|\bOR(?=\s+OR\b)"""), " ").replace(Regex("""\s+"""), " ").trim()
            val oldest = after ?: recency?.let { Instant.ofEpochMilli(now).atZone(ZoneOffset.UTC).toLocalDate().minusDays(it.days).toString() }
            return SearchQuery(words.ifEmpty { sites.joinToString(" ") }, sites.distinct(), without.distinct(), oldest, before)
        }

        private fun siteOf(value: String): String? =
            value.lowercase().substringAfter("://").removePrefix("*").removePrefix("www.").trimEnd('/', '*').takeIf { '.' in it.substringBefore('/') }

        /** True for a day that exists. */
        internal fun isDay(text: String): Boolean = DAY.matches(text) && runCatching { LocalDate.parse(text) }.isSuccess
    }
}

/** One page a search found. [text] is what the service quotes from it. */
data class SearchHit(val title: String, val url: String, val text: String = "", val date: String? = null)
