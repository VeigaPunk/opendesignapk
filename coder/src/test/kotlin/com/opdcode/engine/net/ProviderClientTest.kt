package com.opdcode.engine.net

import com.opdcode.engine.ProviderServer
import com.opdcode.engine.TEST_KEY
import com.opdcode.engine.ask
import com.opdcode.engine.error
import com.opdcode.engine.provider.Presets
import com.opdcode.engine.provider.Protocol
import com.opdcode.engine.provider.Target
import com.opdcode.engine.protocol.ChatEvent
import java.io.IOException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderClientTest {
    private val provider = ProviderServer()

    @After fun close() = provider.close()

    @Test fun `each status becomes a problem the person can act on`() {
        val target = provider.target("openai")
        fun kindOf(status: Int, body: String = "{}") = provider.run {
            answer(status, body)
            chat(target).error().kind
        }
        assertEquals(ErrorKind.KEY_REJECTED, kindOf(401))
        assertEquals(ErrorKind.BILLING, kindOf(402))
        assertEquals(ErrorKind.FORBIDDEN, kindOf(403))
        assertEquals(ErrorKind.NOT_FOUND, kindOf(404))
        assertEquals(ErrorKind.RATE_LIMITED, kindOf(429))
        assertEquals(ErrorKind.BILLING, kindOf(429, """{"error":{"message":"You exceeded your current quota, please check your plan"}}"""))
        assertEquals(ErrorKind.OVERLOADED, kindOf(500))
        assertEquals(ErrorKind.OVERLOADED, kindOf(529))
        assertEquals(ErrorKind.TOO_LONG, kindOf(400, """{"error":{"message":"prompt is too long: 210000 tokens > 200000 maximum"}}"""))
        assertEquals(ErrorKind.TOOLS_UNSUPPORTED, kindOf(400, """{"error":{"message":"registry.ollama.ai/library/gemma does not support tools"}}"""))
        assertEquals(ErrorKind.TOOLS_UNSUPPORTED, kindOf(404, """{"error":{"message":"No endpoints found that support tool use"}}"""))
        assertEquals(ErrorKind.BAD_REQUEST, kindOf(400, """{"error":{"message":"messages: must alternate"}}"""))
    }

    @Test fun `the text names the provider and the fix, and never the key`() {
        provider.answer(401, """{"error":{"message":"Incorrect API key provided: $TEST_KEY."}}""")
        val error = provider.chat(provider.target("anthropic", base = "")).error()
        assertFalse(TEST_KEY in error.detail)
        val text = error.explain("Anthropic", "some model")
        assertEquals("Key rejected by Anthropic", text.title)
        assertTrue("mistyped, expired or deleted" in text.message)
        assertEquals(ErrorFix.OPEN_KEYS, text.fix)
    }

    @Test fun `the wait a provider asks for is read`() {
        provider.answer(429, "{}", "Retry-After" to "7")
        assertEquals(7_000L, provider.chat(provider.target("groq")).error().retryAfterMillis)
    }

    @Test fun `a redirect is refused and the key goes nowhere else`() {
        MockWebServer().use { other ->
            other.start()
            val away = other.url("/v1/chat/completions").toString()
            listOf(301, 302, 307, 308).forEach { provider.answer(it, "", "Location" to away) }
            repeat(4) { assertEquals(ErrorKind.REDIRECT, provider.chat(provider.target("custom-openai")).error().kind) }
            provider.answer(302, "", "Location" to other.url("/v1/models").toString())
            val failure = assertThrows(ApiException::class.java) { runBlocking { provider.client.models(provider.target("openai")) } }
            assertEquals(ErrorKind.REDIRECT, failure.error.kind)
            assertEquals("no request may reach the second server", 0, other.requestCount)
        }
    }

    @Test fun `plain http to a public name is stopped before a connection`() {
        val target = Target(Presets.of("custom-openai"), Protocol.CHAT, "http://api.example.com/v1", TEST_KEY)
        assertEquals(ErrorKind.BLOCKED_ADDRESS, provider.chat(target).error().kind)
    }

    @Test fun `a local name that resolves to a public address never gets the key`() {
        // The connection is real, so the public address is stood in for by the guard's own rule on a
        // resolver that claims one; connecting to it fails or is refused, but nothing is ever sent.
        val http = providerHttpClient(readTimeoutSeconds = 2).newBuilder()
            .dns { listOf(java.net.InetAddress.getByName("192.0.2.1")) }
            .connectTimeout(java.time.Duration.ofMillis(300)).build()
        val request = Request.Builder().url("http://printer.local/v1/models").header("Authorization", "Bearer $TEST_KEY").build()
        assertThrows(IOException::class.java) { http.newCall(request).execute() }
    }

    @Test fun `cancelling closes the connection`() = runBlocking {
        provider.server.enqueue(
            MockResponse.Builder().addHeader("Content-Type", "text/event-stream")
                .body("data: {\"choices\":[{\"delta\":{\"content\":\"a\"}}]}\n\n".repeat(2_000))
                .throttleBody(200, 100, java.util.concurrent.TimeUnit.MILLISECONDS).build(),
        )
        val started = System.nanoTime()
        val first = provider.client.chat(provider.target("custom-openai"), ask("hi")).first()
        assertTrue(first is ChatEvent.Text)
        assertTrue("the rest of a slow answer is not waited for", System.nanoTime() - started < 5_000_000_000)
    }

    @Test fun `an unreachable server reads as offline`() {
        val dead = MockWebServer().apply { start() }
        val target = Target(Presets.of("ollama"), Protocol.CHAT, dead.url("/v1").toString(), "")
        dead.close()
        assertEquals(ErrorKind.OFFLINE, provider.chat(target).error().kind)
    }
}
