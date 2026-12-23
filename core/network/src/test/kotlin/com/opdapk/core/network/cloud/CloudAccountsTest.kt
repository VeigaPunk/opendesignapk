package com.opdapk.core.network.cloud

import com.opdapk.core.model.AmrImageRequest
import com.opdapk.core.model.ErrorCodes
import com.opdapk.core.model.GatewayEvent
import com.opdapk.core.model.Job
import com.opdapk.core.model.JobStatus
import com.opdapk.core.network.GatewayException
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.SocketEffect
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private const val OTHER_KEY = "another-key-entirely"
private const val POST = "POST /api/v1/media/images/generations"
private const val TASK = "/api/v1/media/images/tasks/t1"

/** Two keys over one store: every job is finished, cancelled and charged with the key it began with. */
class CloudAccountsTest {

    private val cloud = PretendCloud()
    private val folder = temporaryFolder()
    private val store = CloudStore(folder)
    private val opened = ArrayList<CloudGateway>()
    private val listening = CoroutineScope(Dispatchers.Default)
    private val first = keyFingerprint(TEST_KEY)
    private val other = keyFingerprint(OTHER_KEY)
    private val image = AmrImageRequest(model = "gpt-image-2", prompt = "A quiet harbour", confirm = true)

    @After
    fun tearDown() {
        listening.cancel()
        opened.forEach { it.close() }
        cloud.close()
        folder.deleteRecursively()
    }

    private fun client(key: String) = CloudGateway(
        endpoints = cloud.endpoints(),
        store = store,
        key = { key },
        pollDelayMs = { 5L },
    ).also { opened += it }

    private fun CloudGateway.listen(): List<GatewayEvent> {
        val events = CopyOnWriteArrayList<GatewayEvent>()
        listening.launch { events().collect { events += it } }
        return events
    }

    private suspend fun until(what: () -> Boolean) = withTimeout(10_000) { while (!what()) delay(5) }

    private suspend fun CloudGateway.end(id: String): Job = withTimeout(10_000) {
        while (!job(id).isTerminal) delay(5)
        job(id)
    }

    private fun accepts() = cloud.on(POST, { json(202, """{"task_id":"t1","status":"queued"}""") })
    private fun task(body: String) = cloud.on("GET $TASK", { json(200, body) })
    private fun finishes() {
        task("""{"status":"succeeded","assets":[{"url":"${cloud.url("/signed/t1")}"}]}""")
        cloud.on("GET /signed/t1", { bytes(PNG, "image/png") })
    }

    private fun keysOf(path: String) = cloud.requests.filter { it.url.encodedPath == path }.map { it.headers["Authorization"] }.toSet()

    @Test
    fun `a job ends under its own key while another is in use`() = runBlocking {
        accepts()
        task("""{"status":"running"}""")
        store.setAccounts(setOf(first), first)
        val api = client(TEST_KEY)
        val id = api.amrImage(image).id
        until { store.job(id)?.taskId != null }
        assertEquals(mapOf(first to 1), store.unfinished.value)

        // The switch: another client listens and is asked to pick work up, and must leave this job alone.
        store.setAccounts(setOf(first, other), other)
        val now = client(OTHER_KEY)
        val events = now.listen()
        until { events.isNotEmpty() }
        delay(50)
        finishes()

        val job = now.end(id)
        assertEquals(JobStatus.SUCCEEDED, job.status)
        assertEquals(first, job.account)
        assertEquals(first, now.asset(job.assetIds.single()).account)
        assertEquals(setOf("Bearer $TEST_KEY"), keysOf(TASK))
        assertEquals(1, cloud.sent(POST).size)
        // The screen that is open under the other key still hears about it.
        until { events.any { it is GatewayEvent.JobChanged && it.job.isTerminal } }
        assertTrue(store.unfinished.value.isEmpty())
    }

    @Test
    fun `a submission without an answer waits for its own key`() = runBlocking {
        cloud.on(POST, { MockResponse.Builder().onResponseStart(SocketEffect.Stall).build() })
        val before = client(TEST_KEY)
        val id = before.amrImage(image).id
        until { cloud.sent(POST).isNotEmpty() }
        before.close()
        val sent = cloud.sent(POST).size

        store.setAccounts(setOf(first, other), other)
        val events = client(OTHER_KEY).listen()
        until { events.isNotEmpty() }
        delay(100)
        assertEquals(sent, cloud.sent(POST).size)
        assertTrue(store.job(id)!!.job.status.isActive)

        accepts()
        finishes()
        val again = client(TEST_KEY)
        again.listen()
        assertEquals(JobStatus.SUCCEEDED, again.end(id).status)
        assertEquals(setOf("Bearer $TEST_KEY"), keysOf("/api/v1/media/images/generations"))
        assertEquals(1, cloud.sent(POST).map { it.headers["Idempotency-Key"] }.toSet().size)
    }

    @Test
    fun `a submission whose key was removed ends without being sent again`() = runBlocking {
        cloud.on(POST, { MockResponse.Builder().onResponseStart(SocketEffect.Stall).build() })
        val before = client(TEST_KEY)
        val id = before.amrImage(image).id
        until { cloud.sent(POST).isNotEmpty() }
        before.close()
        val sent = cloud.sent(POST).size

        store.setAccounts(setOf(other), other)
        val now = client(OTHER_KEY).apply { listen() }
        assertEquals(JobStatus.FAILED, now.end(id).status)
        assertEquals(sent, cloud.sent(POST).size)
    }

    @Test
    fun `cancelling from another account uses the key of the job`() = runBlocking {
        accepts()
        task("""{"status":"queued"}""")
        val api = client(TEST_KEY)
        val now = client(OTHER_KEY)
        val id = api.amrImage(image).id
        until { store.job(id)?.taskId != null }

        cloud.on("DELETE $TASK", { json(401, """{"error":"no"}""") })
        val e = try {
            now.cancelJob(id)
            throw AssertionError("Expected a GatewayException")
        } catch (e: GatewayException) {
            e
        }
        // Not "unauthorized": that would call the account in use refused.
        assertEquals(ErrorCodes.CONFLICT, e.code)

        cloud.on("DELETE $TASK", { json(200, """{"status":"cancelled"}""") })
        assertEquals(JobStatus.CANCELED, now.cancelJob(id).status)
        assertEquals(setOf("Bearer $TEST_KEY"), cloud.sent("DELETE $TASK").map { it.headers["Authorization"] }.toSet())
    }
}
