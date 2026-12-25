package com.opdcode.data

import com.opdcode.engine.ProviderServer
import com.opdcode.engine.TEST_KEY
import com.opdcode.engine.net.ErrorKind
import com.opdcode.engine.protocol.TokenUsage
import com.opdcode.engine.usage.UsageFact
import com.opdcode.engine.usage.UsageWindow
import com.opdcode.ui.usage.countText
import com.opdcode.ui.usage.percent
import com.opdcode.ui.usage.resetText
import com.opdcode.ui.usage.usageSummary
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UsageTest {
    @get:Rule val temp = TemporaryFolder()
    private val provider = ProviderServer()
    private var day = LocalDate.of(2026, 12, 25)
    private var clock = 1_000_000_000L

    @After fun close() = provider.close()

    @Test fun `answers add up per key, day and model and survive a restart`() {
        val ledger = UsageLedger(temp.root) { day }
        ledger.add("a", "m", TokenUsage(100, 10, 50), 0.5)
        ledger.add("a", "m", TokenUsage(200, 20), null)
        ledger.add("b", "m", null, null)
        day = day.plusDays(1)
        ledger.add("a", "n", TokenUsage(1, 1), 0.25)
        val again = UsageLedger(temp.root) { day }
        assertEquals(UsageSum(1, 1, 1, 0, 0.25, 0), again.today("a").sum())
        assertEquals(UsageSum(3, 301, 31, 50, 0.75, 1), again.month("a").sum())
        day = day.plusDays(200)
        again.add("a", "m", null, 0.0)
        assertEquals("old days are dropped", 1, again.entries.value.size)
        again.forget("a")
        assertTrue(again.entries.value.isEmpty())
    }

    private val ring by lazy { KeyRing(temp.root, testCipher()) }
    private val board by lazy { UsageBoard(temp.root, ring, provider.client) { clock } }

    /** A key whose server is the test's own; presets with a fixed address accept another one of the person's. */
    private fun key(preset: String) = ring.save(
        KeyDraft(null, preset, "Mine", com.opdcode.engine.provider.Presets.of(preset).protocol, provider.server.url("/v1").toString(), TEST_KEY),
    )

    @Test fun `a report is kept, not asked for too often, and an error leaves the old one`() = runBlocking {
        val key = key("omp-pass")
        provider.answer(200, """{"plan":{"name":"Pro"},"windows":{"rolling5h":{"usedFraction":0.5}}}""")
        board.refresh(key.id)
        assertEquals(0.5, board.usage.value[key.id]?.tightest?.used!!, 1e-9)
        board.refresh(key.id)
        assertEquals("providers ask for a pause between requests", 1, provider.server.requestCount)
        clock += 20_000
        provider.answer(401, "{}")
        board.refresh(key.id)
        val state = board.usage.value.getValue(key.id)
        assertEquals(ErrorKind.KEY_REJECTED, state.error?.kind)
        assertEquals("Pro", state.usage.report?.plan)
        assertFalse(state.loading)
        assertEquals("Pro", UsageBoard(temp.root, ring, provider.client).usage.value[key.id]?.usage?.report?.plan)
        board.forget(key.id)
        assertNull(board.usage.value[key.id])
    }

    @Test fun `limits printed on an answer stand in for a report`() {
        val key = key("custom-openai")
        board.usage
        val target = (ring.open(key.id) as OpenedKey.Ready).target
        provider.answer(200, """{"choices":[{"message":{"content":"hi"},"finish_reason":"stop"}]}""", "x-ratelimit-limit-tokens" to "100", "x-ratelimit-remaining-tokens" to "25")
        provider.chat(target)
        assertEquals(0.75, board.usage.value[key.id]?.tightest?.used!!, 1e-9)
    }

    @Test fun `the same key is recognised when it is pasted again`() {
        val key = key("custom-openai")
        assertEquals(key.id, ring.find("custom-openai", TEST_KEY)?.id)
        assertNull(ring.find("custom-openai", TEST_KEY + "x"))
        assertNull(ring.find("vercel", TEST_KEY))
    }

    @Test fun `words for the meters`() {
        assertEquals(listOf("0%", "under 1%", "42%", "99%", "100%", "120%"), listOf(0.0, 0.004, 0.42, 0.998, 1.0, 1.2).map(::percent))
        val minute = 60_000L
        assertEquals(listOf("resets in 5 min", "resets in 2 h 10 min", "resets in 3 h", "resets in 3 d 4 h", null), listOf(5L, 130, 180, 4_560, -1).map { resetText(it * minute, 0) })
        assertEquals("2 answers · 1.5K in · 200 out · $0.31 plus 1 without a price", countText(UsageSum(2, 1_500, 200, 0, 0.31, 1)))
        assertEquals("1 answer", countText(UsageSum(1, 0, 0, 0, 0.0, 1)))
        val none = UsageSum(0, 0, 0, 0, 0.0, 0)
        assertNull(usageSummary(null, none))
        val windows = listOf(UsageWindow("5 hours", 0.2), UsageWindow("Week", 0.95, resetsAt = 60 * minute))
        val state = KeyUsageState(KeyUsage(com.opdcode.engine.usage.UsageReport(windows = windows)))
        assertEquals("Week: 95% used, resets in 1 h", usageSummary(state, none, now = 0))
        val credit = KeyUsageState(KeyUsage(com.opdcode.engine.usage.UsageReport(facts = listOf(UsageFact("Credit left", "$4.20")))))
        assertEquals("Credit left: $4.20", usageSummary(credit, none))
        assertEquals("Today: $0.50", usageSummary(null, UsageSum(1, 10, 10, 0, 0.5, 0)))
        assertEquals("Today: 1.2K tokens", usageSummary(null, UsageSum(1, 1_000, 200, 0, 0.0, 1)))
    }
}
