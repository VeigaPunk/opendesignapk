package com.opdapk.feature.design

import com.opdapk.core.network.GatewayClient
import com.opdapk.core.network.GatewayEndpoint
import com.opdapk.core.network.GatewayException
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * [odRunEventStream] against a loopback SSE endpoint.
 *
 * The module's unit-test classpath declares junit and kotlinx-coroutines-test only, so this drives
 * the same wire format through the JDK's [HttpServer] instead of MockWebServer.
 */
class OdRunStreamTest {

    private lateinit var server: HttpServer
    private lateinit var executor: ExecutorService
    private lateinit var baseUrl: String
    private var client: GatewayClient? = null
    private val requests = CopyOnWriteArrayList<Recorded>()
    private val responses = LinkedBlockingQueue<ResponseSpec>()

    @Before
    fun startServer() {
        executor = Executors.newCachedThreadPool()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = executor
        server.createContext("/v1/od/runs/$RUN_ID/events") { exchange ->
            requests += Recorded(
                lastEventId = exchange.requestHeaders.getFirst("Last-Event-ID"),
                accept = exchange.requestHeaders.getFirst("Accept"),
                authorization = exchange.requestHeaders.getFirst("Authorization"),
            )
            val response = responses.poll() ?: ResponseSpec(code = 500, body = "")
            exchange.responseHeaders.add("Content-Type", "text/event-stream")
            if (response.body.isEmpty()) {
                exchange.sendResponseHeaders(response.code, -1)
                exchange.close()
            } else {
                exchange.sendResponseHeaders(response.code, 0)
                exchange.responseBody.use { body ->
                    body.write(response.body.toByteArray())
                    body.flush()
                }
                exchange.close()
            }
        }
        server.start()
        baseUrl = "http://127.0.0.1:${server.address.port}"
    }

    @After
    fun stopServer() {
        client?.close()
        client = null
        server.stop(0)
        executor.shutdownNow()
    }

    @Test
    fun framesStreamInOrderAndCompleteOnEnd() = runBlocking {
        val body = buildString {
            append(frame(1, "agent", """{"type":"status","label":"model"}"""))
            append(frame(2, "agent", """{"type":"text_delta","delta":"hello"}"""))
            append(frame(3, "end", """{"status":"succeeded"}"""))
            // The terminal frame ends the flow; anything the server sends after it is dropped.
            append(frame(4, "agent", """{"type":"text_delta","delta":"after"}"""))
        }
        responses += ResponseSpec(code = 200, body = body)

        val received = withTimeout(10_000) { odRunEventStream(api(), RUN_ID).toList() }

        assertEquals(listOf(1L, 2L, 3L), received.map { it.id })
        assertEquals(listOf("agent", "agent", "end"), received.map { it.event })
        assertEquals("""{"type":"status","label":"model"}""", received[0].data)
        assertEquals("""{"status":"succeeded"}""", received[2].data)
        assertEquals(1, requests.size)
        assertEquals("text/event-stream", requests[0].accept)
        assertEquals("Bearer $TOKEN", requests[0].authorization)
        assertNull(requests[0].lastEventId)
    }

    @Test
    fun reconnectResumesFromHighestId() = runBlocking {
        responses += ResponseSpec(
            code = 200,
            body = buildString {
                append(frame(1, "agent", """{"type":"status","label":"model"}"""))
                append(frame(2, "agent", """{"type":"thinking_delta","delta":"a"}"""))
            },
        )
        responses += ResponseSpec(
            code = 200,
            body = buildString {
                append(frame(3, "agent", """{"type":"text_delta","delta":"done"}"""))
                append(frame(4, "end", """{"status":"succeeded"}"""))
            },
        )

        val received = withTimeout(15_000) { odRunEventStream(api(), RUN_ID).toList() }

        assertEquals(listOf(1L, 2L, 3L, 4L), received.map { it.id })
        assertEquals("one closed connection, one resume", 2, requests.size)
        assertNull(requests[0].lastEventId)
        assertEquals("2", requests[1].lastEventId)
    }

    @Test
    fun slowCollectorReceivesEveryFrame() = runBlocking {
        val count = 500L
        responses += ResponseSpec(
            code = 200,
            body = buildString {
                for (id in 1..count) append(frame(id, "agent", """{"type":"text_delta","delta":"$id"}"""))
                append(frame(count + 1, "end", """{"status":"succeeded"}"""))
            },
        )

        val received = mutableListOf<Long?>()
        withTimeout(10_000) {
            odRunEventStream(api(), RUN_ID).collect { frame ->
                // Long enough for the whole body to arrive while nothing is being collected.
                if (received.isEmpty()) delay(500)
                received += frame.id
            }
        }

        assertEquals((1L..count + 1).toList(), received)
    }

    @Test
    fun dropsThatDeliveredFramesDoNotUseUpTheReconnects() = runBlocking {
        for (id in 1L..3L) {
            responses += ResponseSpec(code = 200, body = frame(id, "agent", """{"type":"text_delta","delta":"a"}"""))
        }
        responses += ResponseSpec(code = 200, body = frame(4, "end", """{"status":"succeeded"}"""))

        val received = withTimeout(20_000) {
            odRunEventStream(api(), RUN_ID, maxFailedReconnects = 1).toList()
        }

        assertEquals(listOf(1L, 2L, 3L, 4L), received.map { it.id })
    }

    @Test
    fun unauthorizedEndsWithStreamEnded() = runBlocking {
        responses += ResponseSpec(code = 401, body = "")

        val error = runCatching {
            withTimeout(10_000) { odRunEventStream(api(), RUN_ID).toList() }
        }.exceptionOrNull()

        val gatewayError = error as? GatewayException
            ?: throw AssertionError("expected GatewayException, got $error")
        assertEquals(GatewayException.STREAM_ENDED, gatewayError.code)
        assertEquals(401, gatewayError.httpStatus)
        assertFalse(gatewayError.retryable)
        assertEquals("a rejected token must not reconnect", 1, requests.size)
    }

    private fun api(): GatewayClient =
        GatewayClient(GatewayEndpoint(baseUrl = baseUrl), { TOKEN }).also { client = it }

    private fun frame(id: Long, event: String, data: String): String =
        "id: $id\nevent: $event\ndata: $data\n\n"

    private data class Recorded(
        val lastEventId: String?,
        val accept: String?,
        val authorization: String?,
    )

    private data class ResponseSpec(val code: Int, val body: String)

    private companion object {
        const val RUN_ID = "run-1"
        const val TOKEN = "test-token"
    }
}
