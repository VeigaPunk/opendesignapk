package com.opdapk.core.network

import com.opdapk.core.model.ErrorCodes
import com.opdapk.core.model.OdMediaGenerateRequest
import com.opdapk.core.model.OdMediaSurfaces
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The four project-media routes against a loopback [MockWebServer]: paths, query keys, bodies and
 * the confirmation gate. Nothing here needs the daemon or a provider.
 */
class OdMediaApiTest {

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
    fun modelsAskForTheScopedAccountCatalogue() = runBlocking {
        server.enqueue(
            jsonResponse(
                """{"source":"account_workspace_catalogue",
                   "image":[{"id":"vela/nano-banana-2-lite","label":"nano-banana-2-lite","provider":"vela",
                             "caps":["t2i","i2i"],"unknown":1}],
                   "video":[]}""",
            ),
        )
        val list = gateway().odMediaModels(projectId = "p 1", cloud = true)

        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertTrue(request.target.startsWith("/v1/od/media/models?"))
        assertTrue(request.target.contains("cloud=true"))
        assertTrue(request.target.contains("projectId=p%201"))
        assertFalse(request.target.contains("includeDone"))
        assertEquals("Bearer $TOKEN", request.headers["Authorization"])
        assertTrue(list.isCloudCatalogue)
        assertEquals(listOf("vela/nano-banana-2-lite"), list.image.map { it.id })
    }

    @Test
    fun modelsWithoutCloudSendNoCloudFlag() = runBlocking {
        server.enqueue(jsonResponse("""{"image":[],"video":[],"audio":{},"aspects":["1:1"]}"""))
        val list = gateway().odMediaModels()
        val request = server.takeRequest()
        assertTrue(request.target.startsWith("/v1/od/media/models"))
        assertFalse(request.target.contains("cloud"))
        assertFalse(request.target.contains("projectId"))
        assertEquals(listOf("1:1"), list.aspects)
    }

    @Test
    fun tasksForwardTheProjectAndIncludeDone() = runBlocking {
        server.enqueue(
            jsonResponse(
                """{"tasks":[{"taskId":"t1","status":"done","surface":"image",
                   "file":{"name":"media/out.png","size":10}}]}""",
            ),
        )
        val tasks = gateway().odMediaTasks("proj-1", includeDone = true)

        val request = server.takeRequest()
        assertEquals("GET", request.method)
        val target = request.target
        assertTrue(target.startsWith("/v1/od/projects/proj-1/media/tasks?"))
        assertTrue(target.contains("includeDone=true"))
        assertEquals("media/out.png", tasks.tasks.single().file?.name)
    }

    @Test
    fun generateAccepts202AndSendsConfirmedBody() = runBlocking {
        server.enqueue(
            jsonResponse(
                body = """
                    {"job":{"id":"job-1","kind":"od.media","status":"queued","providerTaskId":"task-1",
                            "input":{"projectId":"proj-1"}},
                     "taskId":"task-1"}
                """.trimIndent(),
                code = 202,
            ),
        )
        val answer = gateway().odGenerateMedia(
            "proj-1",
            OdMediaGenerateRequest(
                surface = OdMediaSurfaces.IMAGE,
                model = "vela/nano-banana-2-lite",
                prompt = "a red door",
                aspect = "1:1",
                confirm = true,
            ),
        )

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/v1/od/projects/proj-1/media/generate", request.target)
        assertEquals("Bearer $TOKEN", request.headers["Authorization"])
        val body = request.body?.utf8().orEmpty()
        assertTrue(body.contains(""""confirm":true"""))
        assertTrue(body.contains(""""surface":"image""""))
        assertTrue(body.contains(""""aspect":"1:1""""))
        assertEquals("job-1", answer.job?.id)
        assertEquals("task-1", answer.taskId)
        assertEquals("od.media", answer.job?.kind)
    }

    @Test
    fun generateWithoutConfirmationKeepsTheGate() = runBlocking {
        server.enqueue(
            jsonResponse(
                body = """
                    {"error":{"code":"confirmation_required","message":"Confirm the provider cost.",
                     "retryable":false,
                     "detail":{"model":"vela/nano-banana-2-lite","kind":"image",
                               "estimate":{"kind":"unknown","currency":"USD",
                                           "basis":"The daemon catalogue carries no price."}}}}
                """.trimIndent(),
                code = 409,
            ),
        )
        val error = runCatching {
            gateway().odGenerateMedia(
                "proj-1",
                OdMediaGenerateRequest(
                    surface = OdMediaSurfaces.IMAGE,
                    model = "vela/nano-banana-2-lite",
                    prompt = "a red door",
                ),
            )
        }.exceptionOrNull()

        assertTrue(error is GatewayException)
        val gatewayError = error as GatewayException
        assertTrue(gatewayError.isConfirmationRequired)
        assertEquals(ErrorCodes.CONFIRMATION_REQUIRED, gatewayError.code)
        assertEquals("vela/nano-banana-2-lite", gatewayError.confirmation?.model)
        assertEquals("image", gatewayError.confirmation?.kind)
        assertEquals("unknown", gatewayError.confirmation?.estimate?.kind)
        assertEquals("USD", gatewayError.confirmation?.estimate?.currency)
        assertEquals("The daemon catalogue carries no price.", gatewayError.confirmation?.estimate?.basis)
        val body = server.takeRequest().body?.utf8().orEmpty()
        assertFalse("the first attempt must not carry confirm", body.contains("confirm"))
    }

    @Test
    fun waitSendsTheCursorAndReadsTheSnapshot() = runBlocking {
        server.enqueue(
            jsonResponse(
                """{"taskId":"task-1","status":"running","startedAt":1765000000000,"endedAt":null,
                   "progress":["rendering 1/2"],"nextSince":3}""",
            ),
        )
        val snapshot = gateway().odWaitMediaTask("task-1", since = 2, timeoutMs = 25_000)

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/v1/od/media/tasks/task-1/wait", request.target)
        val body = request.body?.utf8().orEmpty()
        assertTrue(body.contains(""""since":2"""))
        assertTrue(body.contains(""""timeoutMs":25000"""))
        assertEquals(listOf("rendering 1/2"), snapshot.progress)
        assertEquals(3L, snapshot.nextSince)
        assertTrue(snapshot.isActive)
        assertNull(snapshot.file)
    }

    @Test
    fun waitOmitsBothOptionalFields() = runBlocking {
        server.enqueue(jsonResponse("""{"taskId":"t","status":"done","nextSince":0,"file":{"name":"a.png"}}"""))
        val snapshot = gateway().odWaitMediaTask("t")
        val body = server.takeRequest().body?.utf8().orEmpty()
        assertEquals("{}", body)
        assertEquals("a.png", snapshot.file?.name)
        assertTrue(snapshot.isDone)
    }

    // --- helpers ---------------------------------------------------------------------------------

    private fun gateway(): GatewayClient {
        val baseUrl = server.url("/").toString().trimEnd('/')
        return GatewayClient(GatewayEndpoint(baseUrl), { TOKEN }).also { clients += it }
    }

    private fun jsonResponse(body: String, code: Int = 200): MockResponse =
        MockResponse.Builder()
            .code(code)
            .addHeader("Content-Type", "application/json")
            .body(body)
            .build()

    private companion object {
        const val TOKEN = "device-token"
    }
}
