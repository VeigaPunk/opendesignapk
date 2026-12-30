package com.opdapk.core.network

import com.opdapk.core.model.AmrImageRequest
import com.opdapk.core.model.ErrorCodes
import com.opdapk.core.model.GatewayEvent
import java.net.InetAddress
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Contract behaviour of [GatewayClient] against a loopback [MockWebServer]. Nothing here needs a
 * real gateway, the internet, or a device.
 */
class GatewayClientTest {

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
    fun confirmationRequiredCarriesModelAndKind() {
        server.enqueue(
            jsonResponse(
                body = """
                    {"error":{"code":"confirmation_required","message":"Confirm the cost.",
                    "retryable":false,"detail":{"model":"flux-dev","kind":"amr.image",
                    "estimate":{"usd":0.04}}}}
                """.trimIndent(),
                code = 409,
            ),
        )
        val error = failureOf {
            gateway().amrImage(AmrImageRequest(model = "flux-dev", prompt = "a red door"))
        }
        assertTrue(error.isConfirmationRequired)
        assertEquals(ErrorCodes.CONFIRMATION_REQUIRED, error.code)
        assertEquals("flux-dev", error.confirmation?.model)
        assertEquals("amr.image", error.confirmation?.kind)
        assertNotNull(error.confirmation?.estimate)
    }

    @Test
    fun pinnedCertificateIsTheIdentity() {
        val heldCertificate = HeldCertificate.Builder()
            .addSubjectAlternativeName("localhost")
            .build()
        val serverCertificates = HandshakeCertificates.Builder()
            .heldCertificate(heldCertificate)
            .build()
        val tlsServer = MockWebServer()
        tlsServer.useHttps(serverCertificates.sslSocketFactory())
        tlsServer.start(InetAddress.getByName("127.0.0.1"), 0)
        try {
            val baseUrl = "https://127.0.0.1:${tlsServer.port}"
            val pin = heldCertificate.certificate.encoded.sha256Hex()

            tlsServer.enqueue(jsonResponse("""{"ok":true,"name":"opdgw","version":"1.0","tls":true}"""))
            val trusted = track(GatewayClient(GatewayEndpoint(baseUrl, pin), { TOKEN }))
            val health = runBlocking { trusted.health() }
            assertEquals("opdgw", health.name)
            assertNull("health must not send a bearer", tlsServer.takeRequest().headers["Authorization"])

            tlsServer.enqueue(jsonResponse("""{"ok":true}"""))
            val wrongPin = "0".repeat(64)
            val rejected = track(GatewayClient(GatewayEndpoint(baseUrl, wrongPin), { TOKEN }))
            val error = failureOf { rejected.health() }
            assertEquals(GatewayException.TLS_REJECTED, error.code)
            assertTrue(error.isTransport)
            assertTrue(error.message, error.message.contains("does not match the fingerprint from its pairing QR code"))
        } finally {
            tlsServer.close()
        }
    }

    @Test
    fun anUnpinnedSelfSignedGatewayIsReportedAsUntrustedNotAsAPinMismatch() {
        val heldCertificate = HeldCertificate.Builder()
            .addSubjectAlternativeName("127.0.0.1")
            .build()
        val tlsServer = MockWebServer()
        tlsServer.useHttps(HandshakeCertificates.Builder().heldCertificate(heldCertificate).build().sslSocketFactory())
        tlsServer.start(InetAddress.getByName("127.0.0.1"), 0)
        try {
            tlsServer.enqueue(jsonResponse("""{"ok":true}"""))
            val unpinned = track(GatewayClient(GatewayEndpoint("https://127.0.0.1:${tlsServer.port}"), { TOKEN }))
            val error = failureOf { unpinned.health() }
            assertEquals(GatewayException.TLS_REJECTED, error.code)
            assertTrue(error.message, error.message.contains("not trusted by this phone"))
            assertFalse("there is no fingerprint to mismatch", error.message.contains("fingerprint"))
        } finally {
            tlsServer.close()
        }
    }

    @Test
    fun redirectIsNeverFollowed() {
        server.enqueue(
            MockResponse.Builder()
                .code(302)
                .addHeader("Location", "http://example.invalid/elsewhere")
                .build(),
        )
        val error = failureOf { gateway().status() }
        assertEquals(302, error.httpStatus)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun eventsReconnectAndKeepFrameOrder() = runBlocking {
        val job = """{"id":"job-1","kind":"amr.image","status":"running"}"""
        val asset = """{"id":"asset-1","kind":"image","mime":"image/png","bytes":10,"sha256":"x","name":"a.png","origin":"upload","synthetic":false}"""
        val sseServer = MockWebServer()
        sseServer.dispatcher = object : Dispatcher() {
            private var connections = 0

            override fun dispatch(request: RecordedRequest): MockResponse {
                val index = connections++
                return when (index) {
                    0 -> eventStream("event: job\ndata: $job\n\n")
                    1 -> eventStream("event: asset\ndata: $asset\n\nevent: ping\ndata: {}\n\n")
                    else -> MockResponse.Builder().code(503).build()
                }
            }
        }
        sseServer.start()
        try {
            val baseUrl = sseServer.url("/").toString().trimEnd('/')
            val client = track(GatewayClient(GatewayEndpoint(baseUrl), { TOKEN }, reconnectDelayMs = { 0 }))
            val received = withTimeout(10_000) { client.events().take(6).toList() }

            assertEquals(6, received.size)
            assertEquals(GatewayEvent.Connected, received[0])
            val firstChange = received[1] as GatewayEvent.JobChanged
            assertEquals("job-1", firstChange.job.id)
            assertTrue(received[2] is GatewayEvent.Disconnected)
            assertEquals(GatewayEvent.Connected, received[3])
            val secondChange = received[4] as GatewayEvent.AssetChanged
            assertEquals("asset-1", secondChange.asset.id)
            assertEquals(GatewayEvent.Ping, received[5])
            assertEquals("/v1/events", sseServer.takeRequest().target)
        } finally {
            sseServer.close()
        }
    }

    @Test
    fun eventsRejectedTokenEndsWithUnauthorizedInsteadOfCompleting() = runBlocking {
        server.enqueue(MockResponse.Builder().code(401).build())

        val error = runCatching {
            withTimeout(10_000) { gateway().events().toList() }
        }.exceptionOrNull()

        val gatewayError = error as? GatewayException
            ?: throw AssertionError("expected GatewayException, got $error")
        assertEquals(GatewayException.STREAM_ENDED, gatewayError.code)
        assertTrue(gatewayError.isUnauthorized)
        assertEquals(401, gatewayError.httpStatus)
        assertFalse(gatewayError.retryable)
        assertEquals("a rejected token must not reconnect", 1, server.requestCount)
    }

    @Test
    fun assetContentAsksForARange() = runBlocking {
        server.enqueue(
            MockResponse.Builder()
                .code(206)
                .addHeader("Content-Type", "image/png")
                .addHeader("Content-Range", "bytes 10-19/100")
                .body("0123456789")
                .build(),
        )
        val content = gateway().assetContent("asset 1", start = 10, endInclusive = 19)

        assertEquals(10, content.bytes.size)
        assertEquals("0123456789", content.bytes.decodeToString())
        assertEquals("image/png", content.contentType)
        assertEquals(100L, content.totalBytes)
        assertTrue(content.partial)

        val request = server.takeRequest()
        assertEquals("/v1/assets/asset%201/content", request.target)
        assertEquals("bytes=10-19", request.headers["Range"])
        assertEquals("Bearer $TOKEN", request.headers["Authorization"])
    }

    @Test
    fun uploadStreamsProgressAndFilename() = runBlocking {
        server.enqueue(jsonResponse("""{"id":"asset-1","kind":"video","mime":"video/mp4"}"""))
        val payload = ByteArray(64 * 1024) { (it % 251).toByte() }
        val progress = CopyOnWriteArrayList<Pair<Long, Long>>()

        val asset = gateway().uploadAsset(
            source = BytesUploadSource(payload, fileName = "clip.bin", mimeType = "video/mp4"),
            name = "My clip",
            onProgress = { sent, total -> progress.add(sent to total) },
        )

        assertEquals("asset-1", asset.id)
        val sent = progress.map { it.first }
        assertTrue("progress must not be empty", sent.isNotEmpty())
        assertEquals("progress must be non-decreasing", sent.sorted(), sent)
        assertEquals(64L * 1024, sent.last())
        assertTrue("every report carries the known total", progress.all { it.second == 64L * 1024 })

        val request = server.takeRequest()
        assertEquals("/v1/assets", request.target)
        val body = request.body?.utf8().orEmpty()
        assertTrue(body.contains("name=\"file\"; filename=\"clip.bin\""))
        assertTrue(body.contains("Content-Type: video/mp4"))
        assertTrue(body.contains("name=\"name\""))
        assertTrue(body.contains("My clip"))
        assertEquals("Bearer $TOKEN", request.headers["Authorization"])
    }

    @Test
    fun unauthorizedResponseIsFlagged() {
        server.enqueue(
            jsonResponse(
                body = """{"error":{"code":"unauthorized","message":"Pair again.","retryable":false}}""",
                code = 401,
            ),
        )
        val error = failureOf { gateway().status() }
        assertTrue(error.isUnauthorized)
        assertEquals(ErrorCodes.UNAUTHORIZED, error.code)
        assertEquals(401, error.httpStatus)
        assertEquals("Bearer $TOKEN", server.takeRequest().headers["Authorization"])
    }

    // --- helpers ---------------------------------------------------------------------------------

    private fun gateway(
        pin: String? = null,
        token: () -> String? = { TOKEN },
        reconnectDelayMs: (Int) -> Long = { 0 },
    ): GatewayClient {
        val baseUrl = server.url("/").toString().trimEnd('/')
        return track(GatewayClient(GatewayEndpoint(baseUrl, pin), token, reconnectDelayMs))
    }

    private fun track(client: GatewayClient): GatewayClient {
        clients += client
        return client
    }

    private fun failureOf(block: suspend () -> Unit): GatewayException {
        val error = runCatching { runBlocking { block() } }.exceptionOrNull()
        if (error !is GatewayException) {
            throw AssertionError("expected GatewayException, got $error")
        }
        return error
    }

    private fun jsonResponse(body: String, code: Int = 200): MockResponse =
        MockResponse.Builder()
            .code(code)
            .addHeader("Content-Type", "application/json")
            .body(body)
            .build()

    private fun eventStream(body: String): MockResponse =
        MockResponse.Builder()
            .code(200)
            .addHeader("Content-Type", "text/event-stream")
            .addHeader("Cache-Control", "no-cache")
            .body(body)
            .build()

    private fun ByteArray.sha256Hex(): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(this)
        return digest.joinToString("") { byte -> "%02x".format(byte.toInt() and 0xFF) }
    }

    private companion object {
        const val TOKEN = "test-token"
    }
}
