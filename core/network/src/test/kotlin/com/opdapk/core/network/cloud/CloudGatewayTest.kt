package com.opdapk.core.network.cloud

import com.opdapk.core.model.ChatLine
import com.opdapk.core.model.ChatModel
import com.opdapk.core.model.AmrAudioRequest
import com.opdapk.core.model.AmrImageRequest
import com.opdapk.core.model.AmrVideoRequest
import com.opdapk.core.model.AssetKind
import com.opdapk.core.model.ErrorCodes
import com.opdapk.core.model.GatewayEvent
import com.opdapk.core.model.Job
import com.opdapk.core.model.JobStatus
import com.opdapk.core.model.OpdJson
import com.opdapk.core.model.array
import com.opdapk.core.model.bool
import com.opdapk.core.model.obj
import com.opdapk.core.model.objects
import com.opdapk.core.model.string
import com.opdapk.core.network.BytesUploadSource
import com.opdapk.core.network.GatewayException
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogRecord
import java.util.logging.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CloudGatewayTest {

    private val cloud = PretendCloud()
    private val folder = temporaryFolder()
    private val opened = ArrayList<CloudGateway>()
    private val rejected = AtomicInteger()
    private var key: String? = TEST_KEY

    @After
    fun tearDown() {
        opened.forEach { it.close() }
        cloud.close()
        folder.deleteRecursively()
    }

    private fun gateway(now: () -> Long = { System.currentTimeMillis() }): CloudGateway = CloudGateway(
        endpoints = cloud.endpoints(),
        store = CloudStore(folder),
        key = { key },
        onKeyRejected = { rejected.incrementAndGet() },
        now = now,
        pollDelayMs = { 5L },
    ).also { opened += it }

    private fun ok(body: String): (RecordedRequest) -> MockResponse = { json(200, body) }
    private fun accepted(task: String): (RecordedRequest) -> MockResponse = { json(202, """{"task_id":"$task","status":"queued"}""") }

    private val image = AmrImageRequest(model = "gpt-image-2", prompt = "A quiet harbour", confirm = true)

    private suspend fun CloudGateway.end(id: String): Job = withTimeout(10_000) {
        while (!job(id).isTerminal) kotlinx.coroutines.delay(5)
        job(id)
    }

    private suspend fun failure(block: suspend () -> Unit): GatewayException = try {
        block()
        throw AssertionError("Expected a GatewayException")
    } catch (e: GatewayException) {
        e
    }

    private fun imageTask(id: String = "t1") {
        cloud.on("POST /api/v1/media/images/generations", accepted(id))
        cloud.on(
            "GET /api/v1/media/images/tasks/$id",
            ok("""{"task_id":"$id","status":"queued"}"""),
            ok("""{"task_id":"$id","status":"running"}"""),
            ok("""{"task_id":"$id","status":"succeeded","assets":[{"url":"${cloud.url("/signed/$id")}"}]}"""),
        )
        cloud.on("GET /signed/$id", { bytes(PNG, "image/png") })
    }

    // --- the cost gate ---------------------------------------------------------------------------

    @Test
    fun `an unconfirmed request states its price and sends nothing`() = runBlocking {
        val api = gateway()
        val e = failure { api.amrImage(image.copy(confirm = false)) }
        assertEquals(ErrorCodes.CONFIRMATION_REQUIRED, e.code)
        assertEquals("$0.006–$0.211 per image", e.confirmation?.estimate?.label())
        assertEquals("gpt-image-2", e.confirmation?.model)
        failure { api.amrVideo(AmrVideoRequest("magi-2", "x")) }
        failure { api.amrAudio(AmrAudioRequest("elevenlabs-v3", voice = "x")) }
        assertTrue(cloud.requests.none { it.method != "GET" })
        assertTrue(api.jobs().items.isEmpty())
    }

    // --- generation ------------------------------------------------------------------------------

    @Test
    fun `an image is sent, watched, downloaded without the key and stored with its provenance`() = runBlocking {
        imageTask()
        val api = gateway()
        val job = api.end(api.amrImage(image.copy(params = JsonObject(mapOf("quality" to JsonPrimitive("low"))))).id)
        assertEquals(JobStatus.SUCCEEDED, job.status)
        assertEquals("t1", job.providerTaskId)

        val asset = api.asset(job.assetIds.single())
        val sha = MessageDigest.getInstance("SHA-256").digest(PNG).joinToString("") { "%02x".format(it) }
        assertEquals(sha, asset.sha256)
        assertEquals("image/png", asset.mime)
        assertTrue(asset.synthetic && asset.requiresDisclosure)
        assertArrayEquals(PNG, api.assetContent(asset.id).bytes)

        val manifest = asset.provenance!!
        assertEquals("gpt-image-2", manifest.string("model"))
        assertEquals("t1", manifest.string("provider_task_id"))
        assertEquals(true, manifest.bool("synthetic"))
        assertEquals("A quiet harbour", manifest.obj("request")!!.string("prompt"))
        assertEquals(sha, manifest.obj("output")!!.string("sha256"))

        val submit = cloud.sent("POST /api/v1/media/images/generations").single()
        assertEquals("Bearer $TEST_KEY", submit.headers["Authorization"])
        val body = OpdJson.parseToJsonElement(submit.body!!.utf8()) as JsonObject
        assertEquals("low", body.string("quality"))
        assertNull(cloud.sent("GET /signed/t1").single().headers["Authorization"])
        assertNull(cloud.sent("GET /api/v1/public/media/catalog").first().headers["Authorization"])
    }

    @Test
    fun `a video follows one redirect without the key`() = runBlocking {
        cloud.on("POST /api/v1/media/videos/tasks", accepted("v1"))
        cloud.on("GET /api/v1/media/videos/tasks/v1", ok("""{"task_id":"v1","status":"succeeded"}"""))
        cloud.on(
            "GET /api/v1/media/videos/tasks/v1/content",
            { json(409, """{"error":"video_content_not_ready"}""") },
            { json(302, "", "Location" to cloud.url("/signed/v1")) },
        )
        cloud.on("GET /signed/v1", { bytes(MP4, "application/octet-stream") })
        val api = gateway()
        val job = api.end(api.amrVideo(AmrVideoRequest("magi-2", "waves", durationSec = 5.0, confirm = true)).id)
        assertEquals(JobStatus.SUCCEEDED, job.status)
        assertEquals("video/mp4", api.asset(job.assetIds.single()).mime)
        assertNull(cloud.sent("GET /signed/v1").single().headers["Authorization"])
        assertNotNull(cloud.sent("GET /api/v1/media/videos/tasks/v1/content").last().headers["Authorization"])
    }

    @Test
    fun `speech goes to its own route with voice and parameters`() = runBlocking {
        cloud.on("POST /api/v1/media/audio/speech", accepted("a1"))
        cloud.on(
            "GET /api/v1/media/audio/tasks/a1",
            ok("""{"task_id":"a1","status":"succeeded","assets":[{"url":"${cloud.url("/signed/a1")}"}]}"""),
        )
        cloud.on("GET /signed/a1", { bytes(WAV, "audio/wav") })
        val api = gateway()
        val voice = "JBFqnCBsd6RMkjVDRZzb"
        val request = AmrAudioRequest("elevenlabs-v3", JsonObject(mapOf("text" to JsonPrimitive("Hello"))), voice, confirm = true)
        val job = api.end(api.amrAudio(request).id)
        assertEquals(JobStatus.SUCCEEDED, job.status)
        assertEquals(AssetKind.AUDIO, api.asset(job.assetIds.single()).kind)
        val body = OpdJson.parseToJsonElement(cloud.sent("POST /api/v1/media/audio/speech").single().body!!.utf8()) as JsonObject
        assertEquals(voice, body.string("voice"))
        assertEquals("Hello", body.obj("parameters")!!.string("text"))
    }

    @Test
    fun `reference images are uploaded and committed before the edit is sent`() = runBlocking {
        cloud.on("POST /api/v1/media/uploads", { json(201, """{"asset_id":"up1","upload_url":"${cloud.url("/put/up1")}","upload_expires_in_seconds":60}""") })
        cloud.on("PUT /put/up1", { json(200, "") })
        cloud.on("POST /api/v1/media/uploads/up1/commit", ok("{}"))
        cloud.on("POST /api/v1/media/images/edits", accepted("e1"))
        cloud.on("GET /api/v1/media/images/tasks/e1", ok("""{"status":"succeeded","assets":[{"url":"${cloud.url("/signed/e1")}"}]}"""))
        cloud.on("GET /signed/e1", { bytes(PNG, "image/png") })
        val api = gateway()
        val picked = api.uploadAsset(BytesUploadSource(PNG, "harbour.png", "image/png"))
        assertFalse(picked.synthetic)
        val job = api.end(api.amrImage(image.copy(refAssetIds = listOf(picked.id))).id)
        assertEquals(JobStatus.SUCCEEDED, job.status)
        val body = OpdJson.parseToJsonElement(cloud.sent("POST /api/v1/media/images/edits").single().body!!.utf8()) as JsonObject
        assertEquals("up1", (body.array("images")!!.single() as JsonPrimitive).content)
        val put = cloud.sent("PUT /put/up1").single()
        assertNull(put.headers["Authorization"])
        assertArrayEquals(PNG, put.body!!.toByteArray())
        val order = cloud.requests.map { it.url.encodedPath.substringAfterLast('/') }
        assertTrue(order.indexOf("commit") in (order.indexOf("up1") + 1) until order.indexOf("edits"))
        val reference = api.asset(job.assetIds.single()).provenance!!.obj("request")!!.objects("references").single()
        assertEquals(picked.sha256, reference.string("sha256"))
    }

    @Test
    fun `video references get the roles the model publishes`() {
        val merged = CloudCatalogue.merge(entitled(), catalogue).associateBy { it.model.id }
        val asset = com.opdapk.core.model.Asset(id = "a", kind = AssetKind.IMAGE, mime = "image/png", bytes = 10, name = "a.png")
        fun roles(model: String, count: Int) = CloudRequests.video(
            merged.getValue(model),
            AmrVideoRequest(model, "x", refAssetIds = List(count) { "a$it" }, params = JsonObject(mapOf("ratio" to JsonPrimitive("16:9"))), confirm = true),
            { asset.copy(id = it) }, "id", "2026-01-01T00:00:00Z",
        )
        assertEquals(listOf("first_frame"), roles("magi-2", 1).references.map { it.role })
        assertFalse("ratio" in roles("magi-2", 1).body)
        assertEquals(listOf("reference", "reference"), roles("magi-2", 2).references.map { it.role })
        assertTrue("ratio" in roles("magi-2", 2).body)
        assertEquals(listOf("first_frame", "last_frame"), roles("kling-4.5-preview", 2).references.map { it.role })
    }

    // --- failures --------------------------------------------------------------------------------

    @Test
    fun `a failed task for lack of balance keeps the provider's words`() = runBlocking {
        cloud.on("POST /api/v1/media/images/generations", accepted("t2"))
        cloud.on(
            "GET /api/v1/media/images/tasks/t2",
            ok("""{"status":"failed","error":{"code":"insufficient_balance","message":"Top up. Required credits: 400"}}"""),
        )
        val api = gateway()
        val error = api.end(api.amrImage(image).id).error!!
        assertEquals(ErrorCodes.QUOTA_EXCEEDED, error.code)
        assertEquals("insufficient_balance", error.detail!!.string("providerCode"))
        assertEquals("400.0", (error.detail!!["requiredCredits"] as JsonPrimitive).content)
    }

    @Test
    fun `refusals map to the codes the app has words for`() = runBlocking {
        val cases = listOf(
            Triple(402, """{"error":{"code":"payment_required","message":"x"}}""", ErrorCodes.QUOTA_EXCEEDED),
            Triple(403, """{"error":"signup_grant_restricted","details":{}}""", ErrorCodes.QUOTA_EXCEEDED),
            Triple(403, """{"error":"not_allowed"}""", ErrorCodes.FORBIDDEN),
            Triple(429, """{"error":"video_concurrency_limit_exceeded"}""", ErrorCodes.RATE_LIMITED),
            Triple(400, """{"error":{"code":"bad","message":"x"}}""", ErrorCodes.INVALID_REQUEST),
        )
        val api = gateway()
        for ((status, body, code) in cases) {
            cloud.on("POST /api/v1/media/images/generations", { json(status, body) })
            val before = cloud.sent("POST /api/v1/media/images/generations").size
            val job = api.end(api.amrImage(image).id)
            assertEquals(body, code, job.error!!.code)
            assertEquals("a clear refusal is not repeated", before + 1, cloud.sent("POST /api/v1/media/images/generations").size)
        }
    }

    @Test
    fun `another failure is a failed job and a provider cancel is a cancel`() = runBlocking {
        val api = gateway()
        cloud.on("POST /api/v1/media/images/generations", accepted("t3"))
        cloud.on("GET /api/v1/media/images/tasks/t3", ok("""{"status":"failed","error":{"code":"content_policy","message":"No"}}"""))
        assertEquals(ErrorCodes.JOB_FAILED, api.end(api.amrImage(image).id).error!!.code)
        cloud.on("GET /api/v1/media/images/tasks/t3", ok("""{"status":"cancelled"}"""))
        assertEquals(JobStatus.CANCELED, api.end(api.amrImage(image).id).status)
    }

    @Test
    fun `a lost answer is sent again under the same key and a new task gets a new one`() = runBlocking {
        imageTask()
        cloud.on(
            "POST /api/v1/media/images/generations",
            { MockResponse.Builder().onRequestBody(SocketEffect.CloseSocket()).build() },
            { json(503, "") },
            accepted("t1"),
        )
        val api = gateway()
        assertEquals(JobStatus.SUCCEEDED, api.end(api.amrImage(image).id).status)
        val first = cloud.sent("POST /api/v1/media/images/generations")
        assertEquals(3, first.size)
        assertEquals(1, first.map { it.headers["Idempotency-Key"] }.toSet().size)
        assertEquals(1, first.mapNotNull { it.body?.utf8()?.takeIf(String::isNotEmpty) }.toSet().size)
        api.end(api.amrImage(image).id)
        val last = cloud.sent("POST /api/v1/media/images/generations").last()
        assertNotEquals(first.first().headers["Idempotency-Key"], last.headers["Idempotency-Key"])
    }

    @Test
    fun `an unconfirmed submission ends with advice instead of a second charge`() = runBlocking {
        cloud.on("POST /api/v1/media/images/generations", { json(500, "") })
        val api = gateway()
        val job = api.end(api.amrImage(image).id)
        assertEquals(JobStatus.FAILED, job.status)
        assertTrue(job.error!!.message.contains("Check the usage"))
        assertFalse(job.error!!.retryable)
        assertEquals(1, cloud.sent("POST /api/v1/media/images/generations").map { it.headers["Idempotency-Key"] }.toSet().size)
    }

    @Test
    fun `an unusual file is refused rather than stored`() = runBlocking {
        imageTask()
        cloud.on("GET /signed/t1", { bytes("<html>".toByteArray(), "text/html") })
        val api = gateway()
        assertEquals(JobStatus.FAILED, api.end(api.amrImage(image).id).status)
        assertTrue(api.assets().items.isEmpty())
    }

    // --- cancel ----------------------------------------------------------------------------------

    @Test
    fun `a queued task is cancelled with the service`() = runBlocking {
        cloud.on("POST /api/v1/media/images/generations", accepted("t4"))
        cloud.on("GET /api/v1/media/images/tasks/t4", ok("""{"status":"queued"}"""))
        cloud.on("DELETE /api/v1/media/images/tasks/t4", ok("""{"task_id":"t4","status":"cancelled"}"""))
        val api = gateway()
        val id = api.amrImage(image).id
        withTimeout(5_000) { while (api.job(id).providerTaskId == null) kotlinx.coroutines.delay(5) }
        assertEquals(JobStatus.CANCELED, api.cancelJob(id).status)
        assertEquals(1, cloud.sent("DELETE /api/v1/media/images/tasks/t4").size)
    }

    @Test
    fun `a task that has started goes on and says so`() = runBlocking {
        cloud.on("POST /api/v1/media/images/generations", accepted("t5"))
        cloud.on("GET /api/v1/media/images/tasks/t5", ok("""{"status":"running"}"""))
        cloud.on("DELETE /api/v1/media/images/tasks/t5", { json(409, """{"error":"video_task_not_queued"}""") })
        val api = gateway()
        val id = api.amrImage(image).id
        withTimeout(5_000) { while (api.job(id).providerTaskId == null) kotlinx.coroutines.delay(5) }
        val e = failure { api.cancelJob(id) }
        assertEquals(ErrorCodes.CONFLICT, e.code)
        assertTrue(api.job(id).status.isActive)
    }

    // --- persistence -----------------------------------------------------------------------------

    @Test
    fun `a job survives the app being closed and is not sent twice`() = runBlocking {
        cloud.on("POST /api/v1/media/images/generations", accepted("t1"))
        cloud.on("GET /api/v1/media/images/tasks/t1", ok("""{"status":"running"}"""))
        val before = gateway()
        val id = before.amrImage(image).id
        withTimeout(5_000) { while (before.job(id).providerTaskId == null) kotlinx.coroutines.delay(5) }
        before.close()

        imageTask()
        val after = gateway()
        assertEquals(id, after.jobs().items.single().id)
        val events = CopyOnWriteArrayList<GatewayEvent>()
        val scope = CoroutineScope(Dispatchers.Default)
        scope.launch { after.events().collect { events += it } }
        val job = after.end(id)
        assertEquals(JobStatus.SUCCEEDED, job.status)
        assertEquals(1, cloud.sent("POST /api/v1/media/images/generations").size)
        withTimeout(5_000) {
            while (events.none { it is GatewayEvent.JobChanged && it.job.isTerminal }) kotlinx.coroutines.delay(5)
        }
        assertEquals(GatewayEvent.Connected, events.first())
        assertTrue(events.any { it is GatewayEvent.AssetChanged })
        scope.cancel()
        assertEquals(job.assetIds, CloudStore(folder).assets().map { it.id })
    }

    @Test
    fun `an unanswered submission is not repeated much later or under another key`() = runBlocking {
        cloud.on("POST /api/v1/media/images/generations", { MockResponse.Builder().onResponseStart(SocketEffect.Stall).build() })
        suspend fun interrupted(): String {
            val api = gateway()
            val before = cloud.sent("POST /api/v1/media/images/generations").size
            val id = api.amrImage(image).id
            // It has to have arrived, or it would be counted as sent again later.
            withTimeout(5_000) { while (cloud.sent("POST /api/v1/media/images/generations").size == before) kotlinx.coroutines.delay(5) }
            withTimeout(5_000) { while (CloudStore(folder).job(id)?.sentAt == null) kotlinx.coroutines.delay(5) }
            api.close()
            return id
        }
        suspend fun resumed(api: CloudGateway, id: String): Job {
            val scope = CoroutineScope(Dispatchers.Default)
            scope.launch { api.events().collect { } }
            return api.end(id).also { scope.cancel() }
        }
        val late = interrupted()
        val sent = cloud.sent("POST /api/v1/media/images/generations").size
        assertEquals(JobStatus.FAILED, resumed(gateway(now = { System.currentTimeMillis() + 3_600_000 }), late).status)

        val moved = interrupted()
        val sentAgain = cloud.sent("POST /api/v1/media/images/generations").size
        key = "another-key-entirely"
        assertEquals(JobStatus.FAILED, resumed(gateway(), moved).status)
        assertEquals(sent + 1, sentAgain)
        assertEquals(sentAgain, cloud.sent("POST /api/v1/media/images/generations").size)
    }

    // --- the key ---------------------------------------------------------------------------------

    @Test
    fun `a refused key is unauthorized and stops nothing that was accepted`() = runBlocking {
        cloud.on("POST /api/v1/media/images/generations", accepted("t6"))
        cloud.on("GET /api/v1/media/images/tasks/t6", { json(401, """{"error":{"code":"invalid_api_key","message":"x"}}""") })
        val api = gateway()
        val id = api.amrImage(image).id
        withTimeout(5_000) { while (rejected.get() == 0) kotlinx.coroutines.delay(5) }
        assertTrue(api.job(id).status.isActive)

        cloud.on("GET /api/v1/media/models", { json(403, """{"error":"forbidden"}""") })
        val e = failure { api.status() }
        assertTrue(e.isUnauthorized)
        assertEquals("That key was not accepted.", e.message)
    }

    @Test
    fun `the key stays out of logs, errors, text and storage`() = runBlocking {
        val logged = CopyOnWriteArrayList<String>()
        val root = Logger.getLogger("")
        val handler = object : Handler() {
            override fun publish(record: LogRecord) {
                logged += record.message + record.thrown?.stackTraceToString().orEmpty()
            }
            override fun flush() = Unit
            override fun close() = Unit
        }.apply { level = Level.ALL }
        root.addHandler(handler)
        val errors = ArrayList<GatewayException>()
        val api = gateway()
        try {
            // A service that echoes the key back in its own words.
            cloud.on("POST /api/v1/media/images/generations", { json(400, """{"error":{"code":"bad","message":"Key $TEST_KEY is odd"}}""") })
            val job = api.end(api.amrImage(image).id)
            assertEquals("bad: Key [key] is odd", job.error!!.message)
            for (body in listOf("""{"error":{"code":"x","message":"$TEST_KEY"}}""", "not json")) {
                cloud.on("GET /api/v1/media/models", { json(500, body) })
                errors += failure { api.status() }
            }
            cloud.close()
            errors += failure { api.status() }
            assertTrue(errors.last().isTransport)
        } finally {
            root.removeHandler(handler)
        }
        for (e in errors) {
            val text = StringWriter().also { e.printStackTrace(PrintWriter(it)) }.toString() + e.detail
            assertFalse(text, text.contains(TEST_KEY))
        }
        assertFalse(api.toString().contains(TEST_KEY))
        assertTrue(api.authHeaders().isEmpty())
        assertTrue(logged.none { it.contains(TEST_KEY) })
        assertTrue(cloud.requests.none { it.url.toString().contains(TEST_KEY) })
        assertTrue(folder.walk().filter(File::isFile).none { it.readBytes().decodeToString().contains(TEST_KEY) })
    }

    @Test
    fun `only the service and loopback in tests are ever addressed`() {
        val live = CloudEndpoints.Production
        assertEquals("https://amr-link.open-design.ai", live.endpoint.baseUrl)
        assertFalse(live.mayFetch(cloud.server.url("/x")))
        for (address in listOf("http://example.com", "https://example.com", "http://192.168.1.4:80")) {
            try {
                CloudEndpoints.loopback(address)
                fail(address)
            } catch (e: IllegalArgumentException) {
                // Only loopback may stand in for the service.
            }
        }
    }

    // --- files on the phone ----------------------------------------------------------------------

    @Test
    fun `files are served from the phone with ranges and nothing else is reachable`() = runBlocking {
        val api = gateway()
        val asset = api.uploadAsset(BytesUploadSource(PNG, "a.png", "image/png"))
        fun get(url: String, range: String? = null) = api.httpClient().newCall(
            Request.Builder().url(url).apply { range?.let { header("Range", it) } }.build(),
        ).execute()
        get(api.assetContentUrl(asset.id)).use { assertArrayEquals(PNG, it.body.bytes()) }
        get(api.thumbnailUrl(asset.id)).use { assertEquals(200, it.code) }
        get(api.assetContentUrl(asset.id), "bytes=4-9").use {
            assertEquals(206, it.code)
            assertEquals("bytes 4-9/${PNG.size}", it.header("Content-Range"))
            assertArrayEquals(PNG.copyOfRange(4, 10), it.body.bytes())
        }
        get(api.assetContentUrl(asset.id), "bytes=${PNG.size}-").use { assertEquals(416, it.code) }
        get(cloud.url("/anything")).use { assertEquals(501, it.code) }
        assertTrue(cloud.sent("GET /anything").isEmpty())
        api.deleteAsset(asset.id)
        get(api.assetContentUrl(asset.id)).use { assertEquals(404, it.code) }
        assertTrue(api.assets().items.isEmpty())
    }

    @Test
    fun `lists are paged and filtered`() = runBlocking {
        val clock = AtomicInteger()
        val api = gateway(now = { 1_700_000_000_000L + clock.incrementAndGet() * 1000L })
        val ids = List(5) { api.uploadAsset(BytesUploadSource(PNG, "$it.png", "image/png")).id }.reversed()
        val first = api.assets(limit = 2)
        val second = api.assets(limit = 2, cursor = first.nextCursor)
        val third = api.assets(limit = 2, cursor = second.nextCursor)
        assertEquals(ids, (first.items + second.items + third.items).map { it.id })
        assertNull(third.nextCursor)
        assertTrue(api.assets(kind = AssetKind.VIDEO).items.isEmpty())
        assertTrue(api.assets(synthetic = true).items.isEmpty())
    }

    // --- what needs a gateway --------------------------------------------------------------------

    @Test
    fun `everything only a computer can do has one honest answer`() = runBlocking {
        val api = gateway()
        val empty = JsonObject(emptyMap())
        val calls = listOf<suspend () -> Any?>(
            { api.pair("1", "x") }, { api.devices() }, { api.revokeDevice("x") }, { api.platforms() },
            { api.composeTemplates() }, { api.odStatus() }, { api.odGet("/projects") }, { api.odPost("/x", empty) },
            { api.odProjects() }, { api.odRuns() }, { api.odMediaModels() }, { api.odRunEvents("x").toList() },
            { api.odPostEvents("/x").first() }, { api.amrImage(image.copy(platform = "youtube")) },
        )
        for (call in calls) {
            val e = failure { call() }
            assertTrue(e.isNeedsGateway)
            assertFalse("a missing feature is not a lost connection", e.isTransport || e.isUnauthorized || e.retryable)
        }
    }

    // --- chat --------------------------------------------------------------------------------------

    private fun events(vararg data: String) = bytes(data.joinToString("") { "data: $it\n\n" }.toByteArray(), "text/event-stream")

    @Test
    fun aChatSendsTheWholeConversationOnceAndReadsTheAnswerAsItArrives() = runBlocking<Unit> {
        cloud.on("POST /v1/chat/completions", {
            events(
                """{"choices":[{"delta":{"role":"assistant","reasoning":"hm"}}]}""",
                """{"choices":[{"delta":{"content":"Rye is "}}]}""",
                """{"choices":[{"delta":{"content":"a grain."},"finish_reason":"stop"}]}""",
                "[DONE]",
            )
        })
        val said = listOf(ChatLine(true, "Hi"), ChatLine(false, "Hello"), ChatLine(true, "What is rye?"))
        assertEquals(listOf("Rye is ", "a grain."), gateway().chat("text-1", said).toList())

        val request = cloud.sent("POST /v1/chat/completions").single()
        assertEquals("Bearer $key", request.headers["Authorization"])
        val body = OpdJson.parseToJsonElement(request.body!!.utf8()) as JsonObject
        assertEquals("text-1", body.string("model"))
        assertEquals(listOf("system", "user", "assistant", "user"), body.objects("messages").map { it.string("role") })
        assertEquals("What is rye?", body.objects("messages").last().string("content"))
    }

    @Test
    fun aChatThatBreaksOffOrIsRefusedSaysSo() = runBlocking<Unit> {
        val line = listOf(ChatLine(true, "Hi"))
        cloud.on(
            "POST /v1/chat/completions",
            { events("""{"choices":[{"delta":{"content":"Rye"}}]}""") },
            { events("""{"error":{"code":"insufficient_balance","message":"No credits left"}}""") },
            { json(401, """{"error":{"code":"invalid_api_key","message":"no"}}""") },
        )
        val parts = mutableListOf<String>()
        fun failure() = runCatching { runBlocking { gateway().chat("text-1", line).collect { parts += it } } }.exceptionOrNull() as GatewayException
        assertEquals(GatewayException.STREAM_ENDED, failure().code)
        assertEquals(listOf("Rye"), parts)
        assertEquals(ErrorCodes.QUOTA_EXCEEDED, failure().code)
        assertEquals(0, rejected.get())
        assertTrue(failure().isUnauthorized)
        assertEquals(1, rejected.get())
    }

    @Test
    fun onlyTextModelsAreOfferedForAChat() = runBlocking<Unit> {
        cloud.on("GET /v1/models", {
            json(
                200,
                """{"object":"list","data":[{"id":"a","architecture":{"output_modalities":["text"]}},{"id":"paint","architecture":{"output_modalities":["image"]}},
                    {"id":"b","default":true,"architecture":{"output_modalities":["text"]}},{"id":"off","enabled":false}]}""",
            )
        })
        assertEquals(listOf(ChatModel("a"), ChatModel("b", standard = true)), gateway().chatModels())
    }
}
