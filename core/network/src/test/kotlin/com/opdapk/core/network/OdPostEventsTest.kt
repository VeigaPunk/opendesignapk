package com.opdapk.core.network

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * `POST /v1/od/plugins/install` against a loopback [MockWebServer]: the request shape, SSE framing
 * and the one-shot failure path. Nothing here needs the daemon or an install.
 */
class OdPostEventsTest {

    private lateinit var server: MockWebServer
    private val clients = mutableListOf<GatewayClient>()

    @Before
    fun startServer() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun stopServer() {
        clients.forEach { it.close() }
        clients.clear()
        server.close()
    }

    @Test
    fun twoFramesStreamInOrderAndTheRequestCarriesTheSource() = runBlocking {
        server.enqueue(
            eventStream(
                frame("progress", """{"kind":"progress","message":"Fetching the plugin"}""") +
                    frame(
                        "success",
                        """{"kind":"success","plugin":{"id":"acme/tidy"}}""",
                        id = 7,
                    ),
            ),
        )

        val events = withTimeout(10_000) { install().toList() }

        assertEquals(2, events.size)
        assertEquals("progress", events[0].event)
        assertEquals("""{"kind":"progress","message":"Fetching the plugin"}""", events[0].data)
        assertNull("the progress frame asked for no id", events[0].id)
        assertEquals("success", events[1].event)
        assertEquals("""{"kind":"success","plugin":{"id":"acme/tidy"}}""", events[1].data)
        assertEquals("7", events[1].id)

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/v1/od/plugins/install", request.target)
        assertEquals("""{"source":"x"}""", request.body?.utf8().orEmpty())
        assertEquals("Bearer $TOKEN", request.headers["Authorization"])
        assertEquals("text/event-stream", request.headers["Accept"])
        assertTrue(
            "the body must be declared as JSON",
            request.headers["Content-Type"]?.startsWith("application/json") == true,
        )
        assertEquals(1, server.requestCount)
    }

    @Test
    fun commentsAndKeepalivesAreIgnored() = runBlocking {
        server.enqueue(
            eventStream(
                ": keepalive\n\n" +
                    "event: ping\n\n" +
                    frame("progress", """{"kind":"progress","message":"Downloading"}""") +
                    ": another keepalive\n\n",
            ),
        )

        val events = withTimeout(10_000) { install().toList() }

        assertEquals(1, events.size)
        assertEquals("progress", events.single().event)
        assertEquals("""{"kind":"progress","message":"Downloading"}""", events.single().data)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun anErrorEnvelopeKeepsItsCodeAndIsNotRetried() = runBlocking {
        server.enqueue(
            MockResponse.Builder()
                .code(500)
                .addHeader("Content-Type", "application/json")
                .body(
                    """{"error":{"code":"upstream_error","message":"The design service failed.",
                    "retryable":true}}""",
                )
                .build(),
        )

        val error = runCatching {
            withTimeout(10_000) { install().toList() }
        }.exceptionOrNull()

        val gatewayError = error as? GatewayException
            ?: throw AssertionError("expected GatewayException, got $error")
        assertEquals("upstream_error", gatewayError.code)
        assertEquals(500, gatewayError.httpStatus)
        assertEquals("one POST, never a retry", 1, server.requestCount)
    }

    @Test
    fun aLastFrameWithoutABlankLineIsStillDelivered() = runBlocking {
        server.enqueue(
            eventStream(
                "event: success\ndata: {\"kind\":\"success\",\"plugin\":{\"id\":\"acme/tidy\"}}\n",
            ),
        )

        val events = withTimeout(10_000) { install().toList() }

        assertEquals(1, events.size)
        assertEquals("success", events.single().event)
        assertEquals("""{"kind":"success","plugin":{"id":"acme/tidy"}}""", events.single().data)
    }

    // --- helpers ---------------------------------------------------------------------------------

    private fun install() = gateway().odPostEvents(
        "/plugins/install",
        JsonObject(mapOf("source" to JsonPrimitive("x"))),
    )

    private fun gateway(): GatewayClient = track(
        GatewayClient(
            GatewayEndpoint(server.url("/").toString().trimEnd('/')),
            { TOKEN },
        ),
    )

    private fun track(client: GatewayClient): GatewayClient {
        clients += client
        return client
    }

    private fun eventStream(body: String): MockResponse =
        MockResponse.Builder()
            .code(200)
            .addHeader("Content-Type", "text/event-stream")
            .addHeader("Cache-Control", "no-cache")
            .body(body)
            .build()

    private fun frame(event: String, data: String, id: Long? = null): String = buildString {
        if (id != null) append("id: ").append(id).append('\n')
        append("event: ").append(event).append('\n')
        append("data: ").append(data).append('\n')
        append('\n')
    }

    private companion object {
        const val TOKEN = "test-token"
    }
}
