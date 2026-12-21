package com.opdapk.core.network

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * The Open Design workspace helpers against a loopback [MockWebServer]: exact paths and query keys,
 * JSON and multipart bodies, raw reads, error envelopes, NDJSON transcripts and the project event
 * stream. Nothing here needs the daemon or a gateway process.
 */
class OdWorkspaceApiTest {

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
    fun textPreviewSendsEncodedPathAndLimitQuery() = runBlocking {
        server.enqueue(
            jsonResponse(
                """{"text":"hello","truncated":false,"size":5,"limit":1024,"mime":"text/plain","kind":"text"}""",
            ),
        )

        val preview = gateway().odProjectFileTextPreview("p 1", "pages/my file.txt", limit = 1024)

        assertEquals("hello", preview["text"]?.jsonPrimitive?.content)
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals(
            "/v1/od/projects/p%201/text-preview/pages/my%20file.txt?limit=1024",
            request.target,
        )
        assertEquals("Bearer $TOKEN", request.headers["Authorization"])
    }

    @Test
    fun rawFileReadKeepsContentTypeAndRefusesOversizedBodies() = runBlocking {
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .addHeader("Content-Type", "text/plain; charset=utf-8")
                .body("12345678")
                .build(),
        )
        val content = gateway().odProjectFileRaw("p1", "notes.txt", maxBytes = 64)
        assertEquals("12345678", content.bytes.decodeToString())
        assertEquals("text/plain; charset=utf-8", content.contentType)
        assertEquals("/v1/od/projects/p1/files/notes.txt", server.takeRequest().target)

        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .body("12345678")
                .build(),
        )
        val tooLarge = runCatching { gateway().odProjectFileRaw("p1", "big.txt", maxBytes = 4) }.exceptionOrNull()
        val error = tooLarge as? GatewayException ?: throw AssertionError("expected GatewayException, got $tooLarge")
        assertEquals(GatewayException.PAYLOAD_TOO_LARGE, error.code)
    }

    @Test
    fun saveProjectFileSendsJsonAndOnlySendsOverwriteWhenFalse() = runBlocking {
        server.enqueue(jsonResponse("""{"file":{"name":"a.txt","size":2}}"""))
        server.enqueue(jsonResponse("""{"error":{"code":"FILE_EXISTS","message":"FILE_EXISTS","retryable":false}}""", code = 409))

        gateway().odSaveProjectFile("p1", "dir/a.txt", "hi", overwrite = true)
        val first = server.takeRequest()
        assertEquals("POST", first.method)
        assertEquals("/v1/od/projects/p1/files", first.target)
        val firstBody = Json.parseToJsonElement(first.bodyText()).jsonObject
        assertEquals("dir/a.txt", firstBody["name"]?.jsonPrimitive?.content)
        assertEquals("hi", firstBody["content"]?.jsonPrimitive?.content)
        assertNull("overwrite=true is the daemon's default and is not sent", firstBody["overwrite"])

        val failed = runCatching {
            gateway().odSaveProjectFile("p1", "dir/a.txt", "hi", overwrite = false, versionLabel = "Draft")
        }.exceptionOrNull()
        val error = failed as? GatewayException ?: throw AssertionError("expected GatewayException, got $failed")
        assertEquals("FILE_EXISTS", error.code)
        assertEquals(409, error.httpStatus)
        val second = server.takeRequest()
        val secondBody = reqJson(second)
        assertEquals("false", secondBody["overwrite"]?.jsonPrimitive?.content)
        assertEquals("Draft", secondBody["versionLabel"]?.jsonPrimitive?.content)
    }

    @Test
    fun uploadProjectFilesSendsDirBeforeFilesAndCapsTheBatch() = runBlocking {
        server.enqueue(jsonResponse("""{"files":[{"name":"a.txt","path":"a.txt","size":2}]}"""))

        val result = gateway().odUploadProjectFiles(
            projectId = "p1",
            sources = listOf(
                BytesUploadSource("aa".encodeToByteArray(), "a.txt", "text/plain"),
                BytesUploadSource("bb".encodeToByteArray(), "b.css", "text/css"),
            ),
            dir = "pages",
        )

        assertEquals("a.txt", result["files"]?.jsonArray?.single()?.jsonObject?.get("name")?.jsonPrimitive?.content)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/v1/od/projects/p1/upload", request.target)
        assertTrue(request.headers["Content-Type"].orEmpty().startsWith("multipart/form-data; boundary="))
        val body = request.bodyText()
        val dirAt = body.indexOf("name=\"dir\"")
        val firstFileAt = body.indexOf("name=\"files\"; filename=\"a.txt\"")
        val secondFileAt = body.indexOf("name=\"files\"; filename=\"b.css\"")
        assertTrue("dir field must exist", dirAt >= 0)
        assertTrue("dir must precede file parts", dirAt < firstFileAt)
        assertTrue("both files must be present in order", firstFileAt < secondFileAt)
        assertTrue(body.contains("pages"))
        assertTrue(body.contains("aa"))
        assertTrue(body.contains("bb"))

        val many = (1..13).map { BytesUploadSource(byteArrayOf(1), "f$it.txt") }
        val refused = runCatching { gateway().odUploadProjectFiles("p1", many) }.exceptionOrNull()
        assertTrue(refused is GatewayException)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun figmaImportSendsFileAndOptionalNotesAsMultipart() = runBlocking {
        server.enqueue(
            jsonResponse(
                """{"snapshotDir":"figma","files":["figma/tree.json"],"inventory":{"decoded":true,
                   "nodeCount":4,"pageCount":1,"frameCount":2,"componentCount":0,"assetCount":1,
                   "hasThumbnail":false,"warnings":["one"]},"label":"design.fig"}""",
            ),
        )

        val result = gateway().odImportFigma(
            projectId = "p1",
            source = BytesUploadSource("FIG".encodeToByteArray(), "design.fig", "application/octet-stream"),
            notes = "use the blue palette",
        )

        assertEquals("figma", result["snapshotDir"]?.jsonPrimitive?.content)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/v1/od/projects/p1/figma/import", request.target)
        val body = request.bodyText()
        assertTrue(body.contains("name=\"file\"; filename=\"design.fig\""))
        assertTrue(body.contains("FIG"))
        assertTrue(body.contains("name=\"notes\""))
        assertTrue(body.contains("use the blue palette"))
    }

    @Test
    fun archiveBatchPostsFilesAndReadsZipFilename() = runBlocking {
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .addHeader("Content-Type", "application/zip")
                .addHeader("Content-Disposition", "attachment; filename=\"project.zip\"; filename*=UTF-8''proj%20x.zip")
                .body("PK-fake")
                .build(),
        )

        val archive = gateway().odArchiveBatch("p1", listOf("a.html", "b.css"))

        assertEquals("PK-fake", archive.bytes.decodeToString())
        assertEquals("application/zip", archive.contentType)
        assertEquals("proj x.zip", archive.fileName)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/v1/od/projects/p1/archive/batch", request.target)
        assertEquals(
            listOf("a.html", "b.css"),
            reqJson(request)["files"]?.jsonArray?.map { it.jsonPrimitive.content },
        )
    }

    @Test
    fun versionsRenameDeleteAndTabsUseContractRoutes() = runBlocking {
        repeat(8) { server.enqueue(jsonResponse("""{"ok":true}""")) }
        val gateway = gateway()

        gateway.odProjectFileVersions("p1", "index.html")
        gateway.odProjectFileVersions("p1", "index.html", bootstrap = false)
        gateway.odProjectFileVersion("p1", "index.html", "v 1")
        gateway.odRestoreProjectFileVersion("p1", "index.html", "v1", prompt = "bring back")
        gateway.odRenameProjectFile("p1", "old.html", "new.html")
        gateway.odDeleteProjectFile("p1", "pages/a.html")
        gateway.odProjectTabs("p1")
        gateway.odSetProjectTabs("p1", Json.parseToJsonElement("""{"tabs":["a.html"],"active":"a.html"}""").jsonObject)

        val r = List(8) { server.takeRequest() }
        assertEquals("GET", r[0].method)
        assertEquals("/v1/od/projects/p1/files/index.html/versions", r[0].target)
        assertEquals("/v1/od/projects/p1/files/index.html/versions?bootstrap=0", r[1].target)
        assertEquals("GET", r[2].method)
        assertEquals("/v1/od/projects/p1/files/index.html/versions/v%201", r[2].target)
        assertEquals("POST", r[3].method)
        assertEquals("/v1/od/projects/p1/files/index.html/versions/v1/restore", r[3].target)
        assertEquals("bring back", reqJson(r[3])["prompt"]?.jsonPrimitive?.content)
        assertEquals("POST", r[4].method)
        assertEquals("/v1/od/projects/p1/files/rename", r[4].target)
        assertEquals("old.html", reqJson(r[4])["from"]?.jsonPrimitive?.content)
        assertEquals("new.html", reqJson(r[4])["to"]?.jsonPrimitive?.content)
        assertEquals("DELETE", r[5].method)
        assertEquals("/v1/od/projects/p1/files/pages/a.html", r[5].target)
        assertEquals("GET", r[6].method)
        assertEquals("/v1/od/projects/p1/tabs", r[6].target)
        assertEquals("PUT", r[7].method)
        assertEquals("/v1/od/projects/p1/tabs", r[7].target)
        assertEquals("a.html", reqJson(r[7])["active"]?.jsonPrimitive?.content)
    }

    @Test
    fun conversationsCrudAndMessagesAcceptJsonAndNdjson() = runBlocking {
        server.enqueue(jsonResponse("""{"conversation":{"id":"c1","title":"First"}}"""))
        server.enqueue(jsonResponse("""{"conversation":{"id":"c1","title":"Renamed"}}"""))
        server.enqueue(jsonResponse("""{"ok":true}"""))
        server.enqueue(
            jsonResponse("""{"messages":[{"id":"m1","role":"user","content":"hi"}]}"""),
        )
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .addHeader("Content-Type", "application/x-ndjson")
                .body(
                    """{"type":"message","message":{"id":"m1","role":"user","content":"hi"}}""" + "\n" +
                        """{"type":"message","message":{"id":"m2","role":"assistant","content":"yo"}}""" + "\n" +
                        """{"type":"end","count":2}""" + "\n",
                )
                .build(),
        )
        server.enqueue(jsonResponse("""{"message":{"id":"m2","role":"assistant","content":"edited"}}"""))

        val gateway = gateway()
        val created = gateway.odCreateConversation("p1", Json.parseToJsonElement("""{"title":"First","sessionMode":"design"}""").jsonObject)
        assertEquals("c1", created["conversation"]?.jsonObject?.get("id")?.jsonPrimitive?.content)
        gateway.odPatchConversation("p1", "c1", Json.parseToJsonElement("""{"title":"Renamed"}""").jsonObject)
        gateway.odDeleteConversation("p1", "c1")
        val jsonMessages = gateway.odConversationMessages("p1", "c1")
        assertEquals(1, jsonMessages["messages"]?.jsonArray?.size)
        val ndjsonMessages = gateway.odConversationMessages("p1", "c1")
        assertEquals(2, ndjsonMessages["messages"]?.jsonArray?.size)
        assertEquals(
            "assistant",
            ndjsonMessages["messages"]?.jsonArray?.get(1)?.jsonObject?.get("role")?.jsonPrimitive?.content,
        )
        gateway.odPutConversationMessage(
            "p1",
            "c1",
            "m2",
            Json.parseToJsonElement("""{"id":"m1","role":"assistant","content":"edited","runId":"r1"}""").jsonObject,
        )

        val r = List(6) { server.takeRequest() }
        assertEquals("POST", r[0].method)
        assertEquals("/v1/od/projects/p1/conversations", r[0].target)
        assertEquals("design", reqJson(r[0])["sessionMode"]?.jsonPrimitive?.content)
        assertEquals("PATCH", r[1].method)
        assertEquals("/v1/od/projects/p1/conversations/c1", r[1].target)
        assertEquals("Renamed", reqJson(r[1])["title"]?.jsonPrimitive?.content)
        assertEquals("DELETE", r[2].method)
        assertEquals("/v1/od/projects/p1/conversations/c1", r[2].target)
        assertEquals("GET", r[3].method)
        assertEquals("/v1/od/projects/p1/conversations/c1/messages", r[3].target)
        assertEquals("PUT", r[5].method)
        assertEquals("/v1/od/projects/p1/conversations/c1/messages/m2", r[5].target)
        val saved = reqJson(r[5])
        assertEquals("m2", saved["id"]?.jsonPrimitive?.content)
        assertEquals("edited", saved["content"]?.jsonPrimitive?.content)
        assertEquals("r1", saved["runId"]?.jsonPrimitive?.content)
    }

    @Test
    fun malformedTranscriptIsABadResponseNotEmpty() = runBlocking {
        server.enqueue(
            MockResponse.Builder().code(200).body("<html>not json</html>").build(),
        )
        val failed = runCatching { gateway().odConversationMessages("p1", "c1") }.exceptionOrNull()
        val error = failed as? GatewayException ?: throw AssertionError("expected GatewayException, got $failed")
        assertEquals(GatewayException.BAD_RESPONSE, error.code)
    }

    @Test
    fun feedbackSteerNoticesAndCritiqueInterruptHitTheirRoutes() = runBlocking {
        server.enqueue(jsonResponse("""{"status":"skipped_no_sink"}""", code = 202))
        server.enqueue(
            jsonResponse(
                """{"error":{"code":"RUN_STEERING_CLOSED","message":"The run has closed steering.",
                   "retryable":false,"detail":{"refusal":"run_terminal"}}}""",
                code = 409,
            ),
        )
        server.enqueue(
            jsonResponse(
                """{"epoch":"e1","latestSeq":12,"notices":[{"seq":11,"runId":"r1","projectId":"p1",
                   "projectName":"Proj","kind":"new_reply","at":1700000000000}]}""",
            ),
        )
        server.enqueue(jsonResponse("""{"runId":"r1","accepted":true,"prevStatus":"running"}""", code = 202))

        val gateway = gateway()
        val feedbackBody = Json.parseToJsonElement(
            """{"rating":"positive","reasonCodes":["matched_request"],"hasCustomReason":false}""",
        ).jsonObject
        val ack = gateway.odRunFeedback("r1", feedbackBody)
        assertEquals("skipped_no_sink", ack["status"]?.jsonPrimitive?.content)

        val steer = runCatching {
            gateway.odSteerRun("r1", Json.parseToJsonElement("""{"text":"focus on header"}""").jsonObject)
        }.exceptionOrNull()
        val error = steer as? GatewayException ?: throw AssertionError("expected GatewayException, got $steer")
        assertEquals("RUN_STEERING_CLOSED", error.code)
        assertEquals(409, error.httpStatus)
        assertNotNull(error.detail)

        val notices = gateway.odRunNotices(after = 7)
        assertEquals("e1", notices["epoch"]?.jsonPrimitive?.content)
        assertEquals(12L, notices["latestSeq"]?.jsonPrimitive?.content?.toLong())

        val interrupt = gateway.odInterruptCritique("p1", "r1")
        assertEquals("true", interrupt["accepted"]?.jsonPrimitive?.content)

        val r = List(4) { server.takeRequest() }
        assertEquals("POST", r[0].method)
        assertEquals("/v1/od/runs/r1/feedback", r[0].target)
        assertEquals("positive", reqJson(r[0])["rating"]?.jsonPrimitive?.content)
        assertFalse(reqJson(r[0]).containsKey("projectId"))
        assertEquals("POST", r[1].method)
        assertEquals("/v1/od/runs/r1/steer", r[1].target)
        assertEquals("focus on header", reqJson(r[1])["text"]?.jsonPrimitive?.content)
        assertEquals("GET", r[2].method)
        assertEquals("/v1/od/run-notices?after=7", r[2].target)
        assertEquals("POST", r[3].method)
        assertEquals("/v1/od/projects/p1/critique/r1/interrupt", r[3].target)
        assertEquals("", r[3].bodyText())
    }

    @Test
    fun projectEventsStreamFramesAndReconnect() = runBlocking {
        val requests = AtomicInteger()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (requests.getAndIncrement()) {
                    0 -> eventStream(
                        "event: ready\ndata: {\"projectId\":\"p1\"}\n\n" +
                            ": keepalive\n\n",
                    )
                    else -> eventStream(
                        "event: file-changed\ndata: {\"path\":\"a.html\",\"kind\":\"change\"}\n\n",
                    )
                }
            }
        }

        val events = withTimeout(10_000) {
            gateway().odProjectEvents(
                "p1",
                reconnectDelayMs = { if (requests.get() < 2) 0 else 60_000 },
            ).take(2).toList()
        }

        assertEquals(2, events.size)
        assertEquals("ready", events[0].event)
        assertEquals("""{"projectId":"p1"}""", events[0].data)
        assertEquals("file-changed", events[1].event)
        assertEquals("""{"path":"a.html","kind":"change"}""", events[1].data)
        assertEquals("one reconnect to deliver the second frame", 2, requests.get())
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/v1/od/projects/p1/events", request.target)
        assertEquals("text/event-stream", request.headers["Accept"])
        assertEquals("Bearer $TOKEN", request.headers["Authorization"])
    }

    @Test
    fun projectEventsEndOnUnauthorizedAndClientErrorsWithoutRetrying() = runBlocking {
        server.enqueue(MockResponse.Builder().code(401).build())
        val unauthorized = runCatching {
            withTimeout(10_000) { gateway().odProjectEvents("p1", reconnectDelayMs = { 0 }).first() }
        }.exceptionOrNull()
        val authError = unauthorized as? GatewayException
            ?: throw AssertionError("expected GatewayException, got $unauthorized")
        assertEquals(GatewayException.STREAM_ENDED, authError.code)
        assertEquals(401, authError.httpStatus)
        assertEquals("a rejected token is never retried", 1, server.requestCount)

        server.enqueue(
            jsonResponse(
                """{"error":{"code":"not_found","message":"no such route","retryable":false}}""",
                code = 404,
            ),
        )
        val refused = runCatching {
            withTimeout(10_000) { gateway().odProjectEvents("p1", reconnectDelayMs = { 0 }).first() }
        }.exceptionOrNull()
        val notFound = refused as? GatewayException
            ?: throw AssertionError("expected GatewayException, got $refused")
        assertEquals("not_found", notFound.code)
        assertEquals(404, notFound.httpStatus)
        assertEquals("a 404 route is not retried", 2, server.requestCount)
    }

    @Test
    fun projectEventsStopAfterTheReconnectBudget() = runBlocking {
        val requests = AtomicInteger()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests.incrementAndGet()
                return MockResponse.Builder().code(503).build()
            }
        }

        val failed = runCatching {
            withTimeout(10_000) {
                gateway().odProjectEvents("p1", maxFailedReconnects = 1, reconnectDelayMs = { 0 }).first()
            }
        }.exceptionOrNull()
        val error = failed as? GatewayException ?: throw AssertionError("expected GatewayException, got $failed")
        assertEquals(GatewayException.STREAM_ENDED, error.code)
        assertEquals("the first attempt plus one reconnect", 2, requests.get())
    }

    // --- helpers ---------------------------------------------------------------------------------

    private fun gateway(): GatewayClient = track(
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

    private fun RecordedRequest.bodyText(): String = body?.utf8().orEmpty()

    private fun reqJson(request: RecordedRequest): JsonObject =
        Json.parseToJsonElement(request.bodyText()).jsonObject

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
            .body(body)
            .build()

    private companion object {
        const val TOKEN = "test-token"
    }
}
