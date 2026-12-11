package com.opdapk.core.network

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The Open Design run stream against a loopback server: the trimmed capture, the `end` terminal,
 * `Last-Event-ID` resume, oversized records and the reconnect limit.
 */
class OdRunEventsTest {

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
    fun capturedSliceStreamsInOrderAndCompletesOnEnd() = runBlocking {
        val fixture = loadFixture()
        val servedBody = AtomicReference<String>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                // Anything after `end` must never reach the collector: end itself closes the flow.
                val body = fixture.sseBody(extraAfterEnd = frame(999, "agent", """{"after":true}"""))
                servedBody.set(body)
                return eventStream(body)
            }
        }

        val received = withTimeout(10_000) { gateway().odRunEvents(RUN_ID).toList() }

        assertEquals("the terminal end must complete the flow", fixture.recordCount, received.size)
        assertEquals(fixture.expectedData, received)
        assertEquals(fixture.events.map { it.id }, fixture.events.map { it.id }.sorted())
        assertEquals(2, Regex("(?m)^: keepalive$").findAll(servedBody.get()).count())
        assertFalse("events after end must be dropped", received.any { it.contains("\"after\"") })

        val request = server.takeRequest()
        assertEquals("/v1/od/runs/$RUN_ID/events", request.target)
        assertEquals("text/event-stream", request.headers["Accept"])
        assertNull(request.headers["Last-Event-ID"])
        assertEquals("Bearer $TOKEN", request.headers["Authorization"])
        assertEquals(1, server.requestCount)
    }

    @Test
    fun reconnectResumesFromHighestIdWithoutGap() = runBlocking {
        val lastEventIds = CopyOnWriteArrayList<String?>()
        val accepts = CopyOnWriteArrayList<String?>()
        val connections = AtomicInteger()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                lastEventIds += request.headers["Last-Event-ID"]
                accepts += request.headers["Accept"]
                return when (connections.getAndIncrement()) {
                    0 -> eventStream(
                        buildString {
                            for (n in 1..10) append(frame(n.toLong(), "agent", """{"n":$n}"""))
                        },
                    )
                    else -> eventStream(
                        buildString {
                            for (n in 11..15) append(frame(n.toLong(), "agent", """{"n":$n}"""))
                            append(frame(16, "end", """{"n":16}"""))
                        },
                    )
                }
            }
        }

        val received = withTimeout(10_000) { gateway().odRunEvents(RUN_ID).toList() }

        assertEquals(
            (1..16).toList(),
            received.map { Json.parseToJsonElement(it).jsonObject.getValue("n").jsonPrimitive.int },
        )
        assertEquals(listOf(null, "10"), lastEventIds)
        assertEquals(listOf("text/event-stream", "text/event-stream"), accepts)
        assertEquals("one drop, one resume", 2, connections.get())
    }

    @Test
    fun oversizedDataIsSkippedAndTheStreamContinues() = runBlocking {
        val oversized = "x".repeat(256 * 1024)
        val body = buildString {
            append(frame(1, "agent", """{"delta":"$oversized"}"""))
            append(frame(2, "agent", """{"n":2}"""))
            append(frame(3, "end", """{"n":3}"""))
        }
        server.enqueue(eventStream(body))

        val received = withTimeout(10_000) { gateway().odRunEvents(RUN_ID).toList() }

        assertEquals(2, received.size)
        assertEquals("""{"n":2}""", received[0])
        assertEquals("""{"n":3}""", received[1])
        assertTrue(received.none { it.length > 256 * 1024 })
        assertEquals(1, server.requestCount)
    }

    @Test
    fun fiveFailedReconnectsEndWithStreamEnded() = runBlocking {
        val requests = AtomicInteger()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests.incrementAndGet()
                return MockResponse.Builder().code(503).build()
            }
        }

        val error = runCatching {
            withTimeout(10_000) { gateway().odRunEvents(RUN_ID).toList() }
        }.exceptionOrNull()

        val gatewayError = error as? GatewayException
            ?: throw AssertionError("expected GatewayException, got $error")
        assertEquals(GatewayException.STREAM_ENDED, gatewayError.code)
        assertEquals("the first attempt plus five reconnects", 6, requests.get())
    }

    @Test
    fun unauthorizedDropEndsWithStreamEnded() = runBlocking {
        server.enqueue(MockResponse.Builder().code(401).build())

        val error = runCatching {
            withTimeout(10_000) { gateway().odRunEvents(RUN_ID).toList() }
        }.exceptionOrNull()

        val gatewayError = error as? GatewayException
            ?: throw AssertionError("expected GatewayException, got $error")
        assertEquals(GatewayException.STREAM_ENDED, gatewayError.code)
        assertEquals(401, gatewayError.httpStatus)
        assertFalse(gatewayError.retryable)
        assertEquals("a rejected token must not reconnect", 1, server.requestCount)
    }

    // --- helpers ---------------------------------------------------------------------------------

    private fun gateway(): GatewayClient =
        track(
            GatewayClient(
                GatewayEndpoint(server.url("/").toString().trimEnd('/')),
                { TOKEN },
                reconnectDelayMs = { 0 },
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

    private fun frame(id: Long, event: String, data: String): String =
        "id: $id\nevent: $event\ndata: $data\n\n"

    private fun loadFixture(): Fixture {
        val resource = checkNotNull(javaClass.getResource("/od-run-events.json")) {
            "od-run-events.json is missing from the test resources"
        }
        val root = Json.parseToJsonElement(resource.readText()).jsonObject
        val keepalives = root.getValue("keepalivesAfterIds").jsonArray
            .map { it.jsonPrimitive.long }
            .toSet()
        val events = root.getValue("events").jsonArray.map { element ->
            val event = element.jsonObject
            Frame(
                id = event.getValue("id").jsonPrimitive.long,
                event = event.getValue("event").jsonPrimitive.content,
                data = event.getValue("data").toString(),
            )
        }
        return Fixture(
            recordCount = root.getValue("recordCount").jsonPrimitive.int,
            keepalivesAfterIds = keepalives,
            events = events,
        )
    }

    private class Fixture(
        val recordCount: Int,
        private val keepalivesAfterIds: Set<Long>,
        val events: List<Frame>,
    ) {
        val expectedData: List<String> = events.map { it.data }

        fun sseBody(extraAfterEnd: String = ""): String = buildString {
            for (event in events) {
                append("id: ").append(event.id).append('\n')
                append("event: ").append(event.event).append('\n')
                append("data: ").append(event.data).append('\n')
                append('\n')
                if (event.id in keepalivesAfterIds) append(": keepalive\n\n")
            }
            append(extraAfterEnd)
        }
    }

    private class Frame(val id: Long, val event: String, val data: String)

    private companion object {
        const val TOKEN = "test-token"
        const val RUN_ID = "run-1"
    }
}
