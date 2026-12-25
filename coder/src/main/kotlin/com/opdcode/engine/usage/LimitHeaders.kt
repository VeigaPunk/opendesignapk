package com.opdcode.engine.usage

import java.time.OffsetDateTime
import okhttp3.Headers

/**
 * The limits many providers print on every answer. For a provider without a usage address this is the
 * only thing it says about a key, and it costs no extra request.
 */
object LimitHeaders {
    private val DURATION = Regex("""(\d+(?:\.\d+)?)(ms|s|m|h|d)""")

    fun read(headers: Headers, now: Long = System.currentTimeMillis()): List<UsageWindow> =
        ompPass(headers).ifEmpty { anthropic(headers, now) }.ifEmpty { openAiStyle(headers, now) }

    private fun ompPass(headers: Headers) = listOf("5 hours" to "5h", "Week" to "7d").mapNotNull { (name, id) ->
        val used = headers["Stencil-Limit-$id-Used"]?.toDoubleOrNull() ?: return@mapNotNull null
        UsageWindow(name, used, resetsAt = headers["Stencil-Limit-$id-Reset"]?.toDoubleOrNull()?.takeIf { it > 0 }?.let { (it * 1000).toLong() })
    }

    private fun anthropic(headers: Headers, now: Long) =
        listOf("Requests" to "requests", "Input tokens" to "input-tokens", "Output tokens" to "output-tokens").mapNotNull { (name, id) ->
            val prefix = "anthropic-ratelimit-$id"
            window("$name per minute", headers["$prefix-limit"], headers["$prefix-remaining"], reset(headers["$prefix-reset"], now))
        }

    private fun openAiStyle(headers: Headers, now: Long) = listOf("Requests" to "requests", "Tokens" to "tokens").mapNotNull { (name, id) ->
        window("$name before a pause", headers["x-ratelimit-limit-$id"], headers["x-ratelimit-remaining-$id"], reset(headers["x-ratelimit-reset-$id"], now))
    }

    private fun window(name: String, limit: String?, left: String?, resetsAt: Long?): UsageWindow? {
        val most = limit?.toDoubleOrNull()?.takeIf { it > 0 } ?: return null
        val rest = left?.toDoubleOrNull() ?: return null
        return UsageWindow(name, 1 - rest / most, "${rest.toLong()} of ${most.toLong()} left", resetsAt)
    }

    /** `2026-01-01T00:00:00Z`, `6m0s`, `120ms` or plain seconds. */
    private fun reset(text: String?, now: Long): Long? {
        if (text.isNullOrBlank()) return null
        text.toDoubleOrNull()?.let { return now + (it * 1000).toLong() }
        runCatching { OffsetDateTime.parse(text).toInstant().toEpochMilli() }.getOrNull()?.let { return it }
        val parts = DURATION.findAll(text).toList()
        if (parts.isEmpty()) return null
        return now + parts.sumOf { part ->
            val (number, unit) = part.destructured
            (number.toDouble() * mapOf("ms" to 1.0, "s" to 1e3, "m" to 6e4, "h" to 3.6e6, "d" to 8.64e7).getValue(unit)).toLong()
        }
    }
}
