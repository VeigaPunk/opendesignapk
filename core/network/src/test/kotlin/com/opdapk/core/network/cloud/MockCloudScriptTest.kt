package com.opdapk.core.network.cloud

import com.opdapk.core.model.AmrAudioRequest
import com.opdapk.core.model.AmrImageRequest
import com.opdapk.core.model.AmrVideoRequest
import com.opdapk.core.model.ErrorCodes
import com.opdapk.core.model.Job
import com.opdapk.core.model.JobStatus
import com.opdapk.core.network.GatewayException
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * The app's client against `tools/mock-cloud.py` itself, so the script people try the app with and
 * the app cannot drift apart. It needs `python3`, as the script does.
 */
class MockCloudScriptTest {

    private val folder = temporaryFolder()
    private lateinit var script: Process
    private lateinit var endpoints: CloudEndpoints

    @Before
    fun setUp() {
        val file = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "tools/mock-cloud.py") }.first { it.isFile }
        val port = ServerSocket(0).use { it.localPort }
        val started = runCatching {
            ProcessBuilder("python3", file.path, "--key", TEST_KEY, "--port", "$port")
                .redirectErrorStream(true).redirectOutput(File(folder, "mock.log")).start()
        }.getOrNull()
        assumeTrue("python3 is not installed", started != null)
        script = started!!
        val listening = (1..100).any {
            runCatching { Socket("127.0.0.1", port).close() }.isSuccess || run { Thread.sleep(50); false }
        }
        assertTrue(File(folder, "mock.log").readText(), listening)
        endpoints = CloudEndpoints.loopback("http://127.0.0.1:$port")
    }

    @After
    fun tearDown() {
        if (::script.isInitialized) script.destroy().also { script.waitFor(5, TimeUnit.SECONDS) }
        folder.deleteRecursively()
    }

    private fun gateway(key: String) =
        CloudGateway(endpoints, CloudStore(File(folder, "cloud")), { key }, pollDelayMs = { 100L })

    private suspend fun CloudGateway.end(job: Job): Job = withTimeout(30_000) {
        while (!job(job.id).status.isTerminal) delay(50)
        job(job.id)
    }

    @Test
    fun `an image, a video and speech arrive as files and an empty balance is said`() = runBlocking {
        val api = gateway(TEST_KEY)
        try {
            api.status()
            val models = api.amrModels().items
            assertTrue(setOf("image", "video", "audio").all { kind -> models.any { it.kind == kind } })

            val image = api.end(api.amrImage(AmrImageRequest(model = "gpt-image-2", prompt = "A quiet harbour", confirm = true)))
            val video = api.end(
                api.amrVideo(AmrVideoRequest(model = models.first { it.kind == "video" }.id, prompt = "Waves", confirm = true)),
            )
            val spoken = AmrAudioRequest(
                model = "elevenlabs-v3",
                params = objectOf("text" to JsonPrimitive("Hello")),
                voice = "JBFqnCBsd6RMkjVDRZzb",
                confirm = true,
            )
            val audio = api.end(api.amrAudio(spoken))
            listOf(image, video, audio).forEach { job ->
                assertEquals("${job.kind}: ${job.error}", JobStatus.SUCCEEDED, job.status)
                val asset = api.asset(job.assetIds.single())
                assertTrue(asset.synthetic)
                assertTrue(asset.bytes > 0)
                assertEquals(64, asset.sha256.length)
            }

            val broke = api.end(api.amrImage(AmrImageRequest(model = "gpt-image-2", prompt = "broke", confirm = true)))
            assertEquals(JobStatus.FAILED, broke.status)
            assertEquals(ErrorCodes.QUOTA_EXCEEDED, broke.error?.code)
        } finally {
            api.close()
        }
    }

    @Test
    fun `any other key is refused`() = runBlocking {
        val api = gateway("another-key-entirely")
        try {
            api.status()
            throw AssertionError("The key should have been refused")
        } catch (e: GatewayException) {
            assertTrue(e.isUnauthorized)
            assertEquals("That key was not accepted.", e.message)
        } finally {
            api.close()
        }
    }
}
