package com.opdapk.core.network

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * `PUT` and `PATCH` over the Open Design proxy against a loopback [MockWebServer]: method, encoded
 * `/v1/od/...` target, JSON body, bearer auth and response parsing.
 */
class OdPutPatchTest {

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
    fun odPutSendsMethodPathBodyAndBearerAndParsesResponse() = runBlocking {
        server.enqueue(jsonResponse("""{"ok":true,"name":"Saved"}"""))
        val body = JsonObject(mapOf("title" to JsonPrimitive("New title"), "pinned" to JsonPrimitive(true)))

        val result = gateway().odPut("/projects/proj-1/design", body)

        assertEquals("true", (result as JsonObject)["ok"]?.jsonPrimitive?.content)
        assertEquals("Saved", result["name"]?.jsonPrimitive?.content)
        val request = server.takeRequest()
        assertEquals("PUT", request.method)
        assertEquals("/v1/od/projects/proj-1/design", request.target)
        assertEquals("""{"title":"New title","pinned":true}""", request.body?.utf8().orEmpty())
        assertEquals("Bearer $TOKEN", request.headers["Authorization"])
        assertTrue(
            "the body must be declared as JSON",
            request.headers["Content-Type"]?.startsWith("application/json") == true,
        )
    }

    @Test
    fun odPatchSendsMethodEncodedPathBodyAndBearerAndParsesResponse() = runBlocking {
        server.enqueue(jsonResponse("""[{"id":"a b"}]"""))
        val body = JsonObject(mapOf("note" to JsonPrimitive("updated")))

        val result = gateway().odPatch("/notes/a b", body)

        val items = result as JsonArray
        assertEquals("a b", (items.single() as JsonObject)["id"]?.jsonPrimitive?.content)
        val request = server.takeRequest()
        assertEquals("PATCH", request.method)
        assertEquals("/v1/od/notes/a%20b", request.target)
        assertEquals("""{"note":"updated"}""", request.body?.utf8().orEmpty())
        assertEquals("Bearer $TOKEN", request.headers["Authorization"])
        assertTrue(
            "the body must be declared as JSON",
            request.headers["Content-Type"]?.startsWith("application/json") == true,
        )
    }

    @Test
    fun odPatchWithNullBodySendsNoJsonBodyAndStillParsesResponse() = runBlocking {
        server.enqueue(jsonResponse("""{"ok":true}"""))

        val result = gateway().odPatch("/projects/proj-1/pin")

        assertEquals("true", (result as JsonObject)["ok"]?.jsonPrimitive?.content)
        val request = server.takeRequest()
        assertEquals("PATCH", request.method)
        assertEquals("/v1/od/projects/proj-1/pin", request.target)
        assertEquals("", request.body?.utf8().orEmpty())
        assertEquals("Bearer $TOKEN", request.headers["Authorization"])
    }

    // --- helpers ---------------------------------------------------------------------------------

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

    private fun jsonResponse(body: String, code: Int = 200): MockResponse =
        MockResponse.Builder()
            .code(code)
            .addHeader("Content-Type", "application/json")
            .body(body)
            .build()

    private companion object {
        const val TOKEN = "test-token"
    }
}
