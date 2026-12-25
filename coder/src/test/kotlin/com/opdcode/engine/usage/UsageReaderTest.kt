package com.opdcode.engine.usage

import com.opdcode.engine.ProviderServer
import com.opdcode.engine.TEST_KEY
import com.opdcode.engine.net.ApiException
import com.opdcode.engine.net.ErrorKind
import java.time.Instant
import kotlinx.coroutines.runBlocking
import okhttp3.Headers.Companion.headersOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class UsageReaderTest {
    private val provider = ProviderServer()
    private val now = Instant.parse("2026-12-25T12:00:00Z").toEpochMilli()

    @After fun close() = provider.close()

    private fun read(preset: String, base: String = "v1") = runBlocking { UsageReader(provider.client) { now }.read(provider.target(preset, base)) }

    @Test fun `omp pass shows both windows`() {
        provider.answer(
            200,
            """{"plan":{"name":"Pro","status":"active"},"windows":{"rolling5h":{"usedFraction":0.42,"resetsAt":1798210800,"state":"ok"},"weekly7d":{"usedFraction":0.9,"resetsAt":1798560000}}}""",
        )
        val report = read("omp-pass")!!
        assertEquals("Pro", report.plan)
        assertEquals(listOf(UsageWindow("5 hours", 0.42, resetsAt = 1_798_210_800_000), UsageWindow("Week", 0.9, resetsAt = 1_798_560_000_000)), report.windows)
        val request = provider.next()
        assertEquals("/v1/usage", request.url.encodedPath)
        assertEquals("Bearer $TEST_KEY", request.headers["Authorization"])
    }

    @Test fun `Vercel shows Token Pass, credit and the month's spending`() {
        provider.answer(
            200,
            """{"balance":"-0.11","total_used":"9.15","token_pass":{"granted":"5","remaining":"0.84","resets_at":"2027-01-01T00:00:00Z",
               "window":{"limit":"1","used":"1.005","resets_at":"2026-12-25T14:00:00Z"}}}""",
        )
        provider.answer(200, """{"results":[{"model":"a","total_cost":1.5},{"model":"b","total_cost":"0.25"}]}""")
        val report = read("vercel")!!
        assertEquals("Token Pass", report.plan)
        assertEquals(listOf("$1.01 of $1.00", "$4.16 of $5.00"), report.windows.map { it.detail })
        assertEquals(1.005, report.windows[0].used!!, 1e-9)
        assertEquals(listOf("-$0.11", "$1.75", "$9.15"), report.facts.map { it.value })
        provider.next()
        assertEquals("2026-12-01", provider.next().url.queryParameter("start_date"))
    }

    @Test fun `Vercel still shows credit when reports are refused`() {
        provider.answer(200, """{"balance":"12.5","total_used":"0"}""")
        provider.answer(403, "{}")
        val report = read("vercel")!!
        assertNull(report.plan)
        assertEquals(listOf(UsageFact("Credit left", "$12.50"), UsageFact("Spent in total", "$0.00")), report.facts)
    }

    @Test fun `the other providers' answers are understood`() {
        provider.answer(200, """{"data":{"usage":7,"usage_daily":0.5,"usage_weekly":2,"usage_monthly":7,"limit":10,"limit_remaining":3,"limit_reset":"monthly"}}""")
        read("openrouter", "api/v1")!!.let {
            assertEquals(UsageWindow("Limit, monthly", 0.7, "$7.00 of $10.00"), it.windows.single())
            assertEquals(listOf("$0.50", "$2.00", "$7.00"), it.facts.map { fact -> fact.value })
        }
        assertEquals("/api/v1/key", provider.next().url.encodedPath)

        provider.answer(200, """{"is_available":true,"balance_infos":[{"currency":"CNY","total_balance":"110.00"}]}""")
        assertEquals("¥110.00", read("deepseek", "")!!.facts.single().value)

        provider.answer(200, """{"code":0,"data":{"available_balance":49.5,"voucher_balance":46.5,"cash_balance":3}}""")
        assertEquals("$49.50", read("moonshot")!!.facts.first().value)

        provider.answer(200, """{"api_budget":{"usage_percentage":25,"initial_budget":100,"currency":"EUR","reset_at":"2027-01-01T00:00:00Z"},"vibe_budget":null}""")
        read("mistral")!!.windows.single().let {
            assertEquals(0.25, it.used!!, 1e-9)
            assertEquals("of €100.00", it.detail)
        }

        provider.answer(200, """{"usage":{"rolling":{"status":"ok","percent":12.5,"resetsAt":"2026-12-25T14:00:00Z"},"weekly":{"percent":40},"monthly":{"percent":100}}}""")
        assertEquals(listOf(0.125, 0.4, 1.0), read("opencode-go")!!.windows.map { it.used })

        provider.answer(
            200,
            """{"base_resp":{"status_code":0},"model_remains":[{"model_name":"general","current_interval_remaining_percent":75,"end_time":1798210800000,
               "current_weekly_status":3}]}""",
        )
        assertEquals(listOf(UsageWindow("5 hours", 0.25, resetsAt = 1_798_210_800_000), UsageWindow("Week", detail = "No limit")), read("minimax", "anthropic")!!.windows)
    }

    @Test fun `Z_ai gets the bare key and its hidden refusal is noticed`() {
        provider.answer(200, """{"success":true,"data":{"level":"pro","limits":[{"type":"TOKENS_LIMIT","unit":3,"number":5,"percentage":9,"nextResetTime":1798210800000},{"type":"TIME_LIMIT","unit":5,"number":1,"percentage":2}]}}""")
        val report = read("zai-coding", "api/coding/paas/v4")!!
        assertEquals("Pro", report.plan)
        assertEquals(listOf("5 hours", "Month, search and web tools"), report.windows.map { it.name })
        assertEquals(TEST_KEY, provider.next().headers["Authorization"])
        provider.answer(200, """{"success":false,"msg":"token expired"}""")
        assertEquals(ErrorKind.KEY_REJECTED, assertThrows(ApiException::class.java) { read("zai-coding") }.error.kind)
    }

    @Test fun `a provider that says nothing is not asked, and nonsense is not a report`() {
        assertNull(read("open-design"))
        assertNull(read("anthropic"))
        assertEquals(0, provider.server.requestCount)
        provider.answer(200, "{}")
        assertThrows(ApiException::class.java) { read("omp-pass") }
    }

    @Test fun `limits are read from the headers of an answer`() {
        assertEquals(
            listOf(UsageWindow("5 hours", 0.31, resetsAt = 1_798_210_800_000)),
            LimitHeaders.read(headersOf("Stencil-Limit-5h-Used", "0.31", "Stencil-Limit-5h-Reset", "1798210800"), now),
        )
        val anthropic = LimitHeaders.read(
            headersOf("anthropic-ratelimit-requests-limit", "50", "anthropic-ratelimit-requests-remaining", "40", "anthropic-ratelimit-requests-reset", "2026-12-25T12:00:10Z"), now,
        ).single()
        assertEquals(0.2, anthropic.used!!, 1e-9)
        assertEquals(now + 10_000, anthropic.resetsAt)
        val groq = LimitHeaders.read(headersOf("x-ratelimit-limit-tokens", "6000", "x-ratelimit-remaining-tokens", "1500", "x-ratelimit-reset-tokens", "1m30.5s"), now).single()
        assertEquals("1500 of 6000 left", groq.detail)
        assertEquals(now + 90_500, groq.resetsAt)
        assertTrue(LimitHeaders.read(headersOf("x-ratelimit-limit-tokens", "0", "x-ratelimit-remaining-tokens", "x"), now).isEmpty())
    }
}
